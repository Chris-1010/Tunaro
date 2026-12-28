package com.ca.tunaro.activites;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.ca.tunaro.BaseActivity;
import com.ca.tunaro.R;
import com.ca.tunaro.adapters.SearchResultsAdapter;
import com.ca.tunaro.database.DatabaseHelper;
import com.ca.tunaro.managers.PlaybackManager;
import com.ca.tunaro.models.SongModel;
import com.ca.tunaro.search.KnownSongRecorder;
import com.ca.tunaro.search.SearchEntry;
import com.ca.tunaro.search.SearchIndex;
import com.ca.tunaro.search.SearchResult;
import com.ca.tunaro.search.SpotifySearchController;
import com.ca.tunaro.search.SpotifySection;
import com.ca.tunaro.search.SpotifyTrackSearcher;
import com.ca.tunaro.utils.AppExecutors;
import com.ca.tunaro.utils.SearchItemAnimator;
import com.ca.tunaro.utils.SecurePrefs;
import com.ca.tunaro.utils.SelectedSongHolder;
import com.google.android.material.chip.Chip;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Home: the two entry cards plus Search, which is an in-place state of this activity.
 *
 * <p>Home state: cards visible, search bar translated down above the playback bar.
 * Search state: cards faded out, bar at its laid-out position near the top, filter chips
 * and the results list visible below it. Focusing the field enters search; back (once the
 * keyboard is closed) or a tap on empty space with an empty query leaves it. The state
 * survives trips to other activities and the background; a cold start always opens Home.
 */
public class HomeActivity extends BaseActivity {
    private static final String TAG = "HomeActivity";

    private static final long BAR_ENTER_MS = 320;
    private static final long BAR_EXIT_MS = 280;
    private static final long CARDS_OUT_MS = 160;
    private static final long CARDS_IN_MS = 220;
    private static final long CHIPS_IN_MS = 200;
    private static final long CHIPS_OUT_MS = 120;
    private static final float CARDS_HIDDEN_SCALE = 0.94f;

    /** Material "standard" easing: quick start, gentle settle. */
    private static final Interpolator STANDARD = new PathInterpolator(0.2f, 0f, 0f, 1f);
    private static final Interpolator DECELERATE = new PathInterpolator(0f, 0f, 0.2f, 1f);
    private static final Interpolator ACCELERATE = new PathInterpolator(0.4f, 0f, 1f, 1f);

    private View root;
    private View homeCards;
    private View searchBar;
    private View searchChips;
    private RecyclerView searchResults;
    private View playbackBar;
    private EditText searchInput;
    private Chip detailsChip;
    private Chip snippetChip;

    private boolean inSearch;
    private boolean barAnimating;
    private OnBackPressedCallback searchBackCallback;

    private SearchResultsAdapter resultsAdapter;
    private SearchItemAnimator resultsAnimator;
    /** Built off the main thread on create; null until ready. */
    private SearchIndex searchIndex;
    /** Song last opened from a result, refreshed in the index on return. */
    private String lastOpenedUri;
    /** Local (tier 1/2) rows for the current query and chips. */
    private List<SearchResult> localResults = Collections.emptyList();
    /** Song catalogue version the current index was built from. */
    private int indexCatalogVersion = -1;
    private SpotifySearchController spotifySearch;
    private final SpotifySection spotifySection = new SpotifySection();
    /** True while runSearch hands the query to the controller; its callbacks skip rendering. */
    private boolean searchBatching;
    /** Song the result rows last highlighted as now playing. */
    private String highlightedUri;

    // Tap-on-empty-space detection (see dispatchTouchEvent).
    private float downX, downY;
    private long downTime;
    private int touchSlop;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_home);

        root = findViewById(R.id.home_root);
        homeCards = findViewById(R.id.home_cards);
        searchBar = findViewById(R.id.search_bar);
        searchChips = findViewById(R.id.search_chips);
        searchResults = findViewById(R.id.search_results);
        playbackBar = findViewById(R.id.playback_bar);
        searchInput = findViewById(R.id.search_input);
        detailsChip = findViewById(R.id.chip_details);
        snippetChip = findViewById(R.id.chip_snippet);
        touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();

        setupClickListeners();
        setupProfileImage();
        setupSearchBarPosition();
        setupSearch();
        setupResults();
        setupSpotifySearch();
        buildSearchIndex();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // A background song refresh may have filled in artists or albums since the build.
        if (searchIndex != null && indexCatalogVersion != DatabaseHelper.getSongCatalogVersion()) {
            buildSearchIndex();
        }
        if (inSearch) {
            onReturnedToSearch();
            resultsAdapter.refreshPlaybackState();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Search state is kept, but it comes back with the keyboard closed.
        if (inSearch) dropKeyboardAndFocus();
    }

    @Override
    protected void onDestroy() {
        if (spotifySearch != null) spotifySearch.cancel();
        super.onDestroy();
    }

    private void setupProfileImage() {
        ImageView profileImage = findViewById(R.id.user_profile_image);
        SharedPreferences prefs = SecurePrefs.get(getApplicationContext(), "SpotifyPrefs");
        String imageUrl = prefs.getString("spotify_profile_image_url", null);
        if (imageUrl != null && profileImage != null) {
            Glide.with(this)
                    .load(imageUrl)
                    .circleCrop()
                    .into(profileImage);
        }
    }

    private void setupClickListeners() {
        findViewById(R.id.settings_icon).setOnClickListener(view -> {
            startActivity(new Intent(HomeActivity.this, SettingsActivity.class));
            overridePendingTransition(R.anim.slide_up_in, R.anim.no_animation);
        });
        findViewById(R.id.developer_icon).setOnClickListener(view ->
                startActivity(new Intent(HomeActivity.this, DeveloperActivity.class)));
        findViewById(R.id.playlists_button).setOnClickListener(view ->
                startActivity(new Intent(HomeActivity.this, PlaylistsActivity.class)));
        findViewById(R.id.rankings_button).setOnClickListener(view ->
                startActivity(new Intent(HomeActivity.this, RankingsActivity.class)));
    }

    /**
     * The bar is laid out at its search position; in the home state it is translated down
     * to sit just above the playback bar. Re-applied after every layout pass so a playback
     * bar that appears or changes height keeps the gap.
     */
    private void setupSearchBarPosition() {
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            if (barAnimating) return;
            float target = inSearch ? 0f : homeOffset();
            if (searchBar.getTranslationY() != target) searchBar.setTranslationY(target);
        });
    }

    /** Translation that moves the bar from its search position to its home position. */
    private float homeOffset() {
        int anchorTop = playbackBar.getVisibility() == View.GONE ? root.getHeight() : playbackBar.getTop();
        int gap = getResources().getDimensionPixelSize(R.dimen.search_bar_bottom_margin);
        return Math.max(0, anchorTop - gap - searchBar.getHeight() - searchBar.getTop());
    }

    // ===== Search state =====

    private void setupSearch() {
        searchBackCallback = new OnBackPressedCallback(false) {
            @Override
            public void handleOnBackPressed() {
                if (isKeyboardVisible()) {
                    dropKeyboardAndFocus();
                } else {
                    exitSearch();
                }
            }
        };
        getOnBackPressedDispatcher().addCallback(this, searchBackCallback);

        searchInput.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus && !inSearch) enterSearch();
        });
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) { onSearchInputChanged(); }
        });
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                onImeSearch();
                return true;
            }
            return false;
        });
        // Tapping the magnifier focuses the field too.
        findViewById(R.id.search_icon).setOnClickListener(v -> focusSearchField());
        detailsChip.setOnCheckedChangeListener((c, checked) -> onSearchInputChanged());
        snippetChip.setOnCheckedChangeListener((c, checked) -> onSearchInputChanged());
    }

    private void focusSearchField() {
        searchInput.requestFocus();
        showKeyboard();
    }

    private void enterSearch() {
        if (inSearch) return;
        inSearch = true;
        searchBackCallback.setEnabled(true);
        // Keyboard first, so it rises while the bar is still moving.
        showKeyboard();

        homeCards.animate().cancel();
        homeCards.animate()
                .alpha(0f).scaleX(CARDS_HIDDEN_SCALE).scaleY(CARDS_HIDDEN_SCALE)
                .setDuration(CARDS_OUT_MS).setStartDelay(0).setInterpolator(ACCELERATE)
                .withEndAction(() -> { if (inSearch) homeCards.setVisibility(View.INVISIBLE); })
                .start();

        animateBarTo(0f, BAR_ENTER_MS);

        searchChips.animate().cancel();
        if (searchChips.getVisibility() != View.VISIBLE) {
            searchChips.setAlpha(0f);
            searchChips.setTranslationY(-dp(8));
            searchChips.setVisibility(View.VISIBLE);
        }
        searchChips.animate()
                .alpha(1f).translationY(0f)
                .setDuration(CHIPS_IN_MS).setStartDelay(BAR_ENTER_MS / 3).setInterpolator(DECELERATE)
                .withEndAction(null)
                .start();

        searchResults.setVisibility(View.VISIBLE);
        onSearchStateEntered();
    }

    private void exitSearch() {
        if (!inSearch) return;
        inSearch = false;
        searchBackCallback.setEnabled(false);
        dropKeyboardAndFocus();

        // Clearing the inputs empties the results, which play their own exit animation.
        searchInput.setText("");
        detailsChip.setChecked(false);
        snippetChip.setChecked(false);
        spotifySearch.cancel();
        spotifySearch.clearCache();
        spotifySection.reset();

        animateBarTo(homeOffset(), BAR_EXIT_MS);

        searchChips.animate().cancel();
        searchChips.animate()
                .alpha(0f).translationY(-dp(8))
                .setDuration(CHIPS_OUT_MS).setStartDelay(0).setInterpolator(ACCELERATE)
                .withEndAction(() -> { if (!inSearch) searchChips.setVisibility(View.INVISIBLE); })
                .start();

        homeCards.animate().cancel();
        homeCards.setVisibility(View.VISIBLE);
        homeCards.animate()
                .alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(CARDS_IN_MS).setStartDelay(BAR_EXIT_MS / 3).setInterpolator(DECELERATE)
                .withEndAction(null)
                .start();

        onSearchStateExited();
    }

    private void animateBarTo(float translationY, long duration) {
        barAnimating = true;
        searchBar.animate().cancel();
        searchBar.animate()
                .translationY(translationY)
                .setDuration(duration).setStartDelay(0).setInterpolator(STANDARD)
                .withEndAction(() -> {
                    barAnimating = false;
                    // Snap to the current target in case the layout moved mid-flight.
                    searchBar.setTranslationY(inSearch ? 0f : homeOffset());
                })
                .start();
    }

    /** Hook: search state entered (results list visible). */
    private void onSearchStateEntered() {
        runSearch();
    }

    /** Hook: search state left; the results list hides once its exit animation is done. */
    private void onSearchStateExited() {
        searchResults.postOnAnimation(this::hideResultsWhenIdle);
    }

    /** Hide the (now empty) results list once its exit stagger has played out. */
    private void hideResultsWhenIdle() {
        if (inSearch) return;
        if (searchResults.hasPendingAdapterUpdates() || searchResults.isLayoutRequested()) {
            // The exit animations are not registered until the next layout pass.
            searchResults.postOnAnimation(this::hideResultsWhenIdle);
            return;
        }
        RecyclerView.ItemAnimator animator = searchResults.getItemAnimator();
        if (animator != null && animator.isRunning()) {
            animator.isRunning(this::hideResultsWhenIdle);
        } else {
            searchResults.setVisibility(View.INVISIBLE);
        }
    }

    /** Query text or a chip changed. */
    private void onSearchInputChanged() {
        runSearch();
    }

    /** The keyboard's Search key: forces the Spotify search, then closes the keyboard. */
    private void onImeSearch() {
        forceSpotifySearch();
        dropKeyboardAndFocus();
    }

    /** Footer row or keyboard Search key: search Spotify now (no-op when a chip is on). */
    private void forceSpotifySearch() {
        if (!inSearch || spotifySearch == null || spotifySection.isLoading()) return;
        spotifySearch.forceSearch(currentQuery(), localResults, anyChipChecked());
    }

    private boolean anyChipChecked() {
        return detailsChip.isChecked() || snippetChip.isChecked();
    }

    private String currentQuery() {
        return searchInput.getText().toString();
    }

    // ===== Results =====

    private void setupResults() {
        resultsAdapter = new SearchResultsAdapter(new SearchResultsAdapter.Listener() {
            @Override public void onResultClick(SearchResult result, int position) { openResult(result); }
            @Override public void onResultCoverClick(SearchResult result) { playResult(result); }
            @Override public void onResultQueueToggled(SearchResult result, boolean added) {
                onResultQueued(result, added);
            }
            @Override public void onSpotifyFooterClick() { forceSpotifySearch(); }
        });
        resultsAnimator = new SearchItemAnimator(dp(24));
        searchResults.setLayoutManager(new LinearLayoutManager(this));
        searchResults.setItemAnimator(resultsAnimator);
        searchResults.setAdapter(resultsAdapter);
        searchResults.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) dropKeyboardAndFocus();
            }
        });
    }

    private void setupSpotifySearch() {
        final Handler handler = new Handler(Looper.getMainLooper());
        SpotifySearchController.Delayer delayer = (task, delayMs) -> {
            handler.postDelayed(task, delayMs);
            return () -> handler.removeCallbacks(task);
        };
        spotifySearch = new SpotifySearchController(new SpotifyTrackSearcher(), delayer, handler::post,
                new SpotifySearchController.Listener() {
                    @Override public void onSpotifyLoading(String query) {
                        spotifySection.onLoading(query);
                        renderResults();
                    }

                    @Override public void onSpotifyResults(String query, List<SearchResult> results) {
                        spotifySection.onResults(query, results);
                        renderResults();
                    }

                    @Override public void onSpotifyCleared(String query) {
                        spotifySection.onCleared(query);
                        renderResults();
                    }

                    @Override public void onSpotifyFailed(String query, Throwable error) {
                        Log.w(TAG, "Spotify search failed", error);
                        spotifySection.onFailed(query);
                        renderResults();
                        if (inSearch) showMessage(getString(R.string.search_spotify_failed));
                    }
                });
    }

    private void buildSearchIndex() {
        DatabaseHelper db = DatabaseHelper.getInstance(getApplicationContext());
        indexCatalogVersion = DatabaseHelper.getSongCatalogVersion();
        AppExecutors.io().execute(() -> {
            SearchIndex index = new SearchIndex(db.loadSearchEntries());
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                searchIndex = index;
                if (inSearch) runSearch();
            });
        });
    }

    /**
     * Local search for the current query and chips. Runs on every keystroke and chip
     * toggle; the index is in memory, so no debounce.
     */
    private void runSearch() {
        if (searchIndex == null) return; // re-run once the index lands
        String query = currentQuery();
        boolean anyChip = anyChipChecked();
        localResults = inSearch
                ? searchIndex.search(query, detailsChip.isChecked(), snippetChip.isChecked())
                : Collections.<SearchResult>emptyList();
        if (inSearch) {
            spotifySection.onQueryChanged(query, anyChip);
            // The controller answers synchronously (cleared or cached rows) and may schedule
            // the debounced automatic search; render once after it.
            searchBatching = true;
            try {
                spotifySearch.onQueryChanged(query, localResults, anyChip);
            } finally {
                searchBatching = false;
            }
        } else {
            spotifySearch.cancel();
            spotifySection.reset();
        }
        renderResults();
    }

    /** Pushes the local rows and the Spotify section to the list. */
    private void renderResults() {
        if (searchBatching) return;
        List<SearchResult> spotifyRows = spotifySection.getRows();
        String footerQuery = spotifySection.showFooter() ? spotifySection.getQuery() : null;
        boolean wasEmpty = resultsAdapter.getItemCount() == 0;
        boolean nowEmpty = localResults.isEmpty() && spotifyRows.isEmpty() && footerQuery == null;
        if (wasEmpty && nowEmpty) return;
        if (wasEmpty || (!resultsAdapter.hasSpotifyRows() && !spotifyRows.isEmpty())) {
            // First rows, or Spotify rows arriving: staggered slide-up (kept rows stay put).
            resultsAnimator.setMode(SearchItemAnimator.Mode.ENTER);
            if (wasEmpty) searchResults.scrollToPosition(0);
        } else if (nowEmpty) {
            resultsAnimator.setMode(SearchItemAnimator.Mode.EXIT);
        } else {
            resultsAnimator.setMode(SearchItemAnimator.Mode.UPDATE);
        }
        resultsAdapter.submit(localResults, spotifyRows, footerQuery, spotifySection.isLoading());
    }

    private void openResult(SearchResult result) {
        // A tier 3 song becomes known on open. SongView fetches and stores the full track
        // itself when the row is not in the database yet, so the write can run alongside.
        recordInteraction(result);
        lastOpenedUri = result.getUri();
        SelectedSongHolder.getInstance().setSelectedSong(result.getSong());
        Intent intent = new Intent(this, SongView.class);
        intent.putExtra("source", "search");
        startActivity(intent);
    }

    /** Makes a tier 3 result a known song (no-op for local rows). */
    private void recordInteraction(SearchResult result) {
        KnownSongRecorder.forApp(this).recordInteraction(result, searchIndex);
    }

    /** Album cover tap: play only this song, with nothing queued after it. */
    private void playResult(SearchResult result) {
        recordInteraction(result);
        lastOpenedUri = result.getUri();
        SongModel song = result.getSong();
        PlaybackManager pm = PlaybackManager.getInstance();
        if (!pm.isConnected()) {
            showMessage("Connecting to Spotify…");
            pm.connectSpotify(this, () -> pm.playSong(song));
        } else {
            pm.playSong(song);
        }
    }

    /** A queue swipe on a result row added or removed the song. */
    private void onResultQueued(SearchResult result, boolean added) {
        if (added) recordInteraction(result);
        showMessage(added ? "Added to queue" : "Removed from queue");
    }

    @Override
    public void onPlaybackStateChanged(boolean isPlaying, SongModel currentSong) {
        super.onPlaybackStateChanged(isPlaying, currentSong);
        final String uri = currentSong != null ? currentSong.getUri() : null;
        runOnUiThread(() -> {
            if (resultsAdapter == null || Objects.equals(uri, highlightedUri)) return;
            highlightedUri = uri;
            resultsAdapter.refreshPlaybackState();
        });
    }

    /**
     * Back in the search state from another activity or the background: refresh the
     * song last opened (its notes, snippets or listens may have changed) and re-run the
     * search. Unchanged rows stay put, so the refresh is quiet.
     */
    private void onReturnedToSearch() {
        final String uri = lastOpenedUri;
        lastOpenedUri = null;
        if (uri == null || searchIndex == null) {
            runSearch();
            return;
        }
        final SearchIndex index = searchIndex;
        DatabaseHelper db = DatabaseHelper.getInstance(getApplicationContext());
        AppExecutors.io().execute(() -> {
            SearchEntry entry = db.loadSearchEntry(uri);
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (entry != null) index.put(entry);
                if (inSearch) runSearch();
            });
        });
    }

    // ===== Keyboard =====

    private void showKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.showSoftInput(searchInput, InputMethodManager.SHOW_IMPLICIT);
    }

    /** Close the keyboard and move focus off the field (without leaving search). */
    private void dropKeyboardAndFocus() {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        if (searchInput.hasFocus()) root.requestFocus();
    }

    private boolean isKeyboardVisible() {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(root);
        return insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
    }

    // ===== Taps on empty space =====

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (inSearch) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    downTime = ev.getEventTime();
                    break;
                case MotionEvent.ACTION_UP:
                    if (Math.abs(ev.getRawX() - downX) < touchSlop
                            && Math.abs(ev.getRawY() - downY) < touchSlop
                            && ev.getEventTime() - downTime < ViewConfiguration.getLongPressTimeout()
                            && isEmptySpace(ev.getRawX(), ev.getRawY())) {
                        onEmptySpaceTapped();
                    }
                    break;
                default:
                    break;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void onEmptySpaceTapped() {
        if (currentQuery().trim().isEmpty() && !detailsChip.isChecked() && !snippetChip.isChecked()) {
            exitSearch();
        } else {
            dropKeyboardAndFocus();
        }
    }

    /** True when (x, y) hits no control: not the bar, chips, a result row, top-bar icons or the playback bar. */
    private boolean isEmptySpace(float x, float y) {
        if (hits(searchBar, x, y) || hits(searchChips, x, y) || hits(playbackBar, x, y)
                || hits(findViewById(R.id.settings_icon), x, y)
                || hits(findViewById(R.id.developer_icon), x, y)
                || hits(findViewById(R.id.user_profile_image), x, y)) {
            return false;
        }
        return !hitsResultRow(x, y);
    }

    /** Whether (x, y) lands on a child row of the results list. */
    private boolean hitsResultRow(float x, float y) {
        for (int i = 0; i < searchResults.getChildCount(); i++) {
            if (hits(searchResults.getChildAt(i), x, y)) return true;
        }
        return false;
    }

    private static boolean hits(View view, float rawX, float rawY) {
        if (view == null || view.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        return rawX >= loc[0] && rawX < loc[0] + view.getWidth()
                && rawY >= loc[1] && rawY < loc[1] + view.getHeight();
    }

    private float dp(int value) {
        return value * getResources().getDisplayMetrics().density;
    }
}
