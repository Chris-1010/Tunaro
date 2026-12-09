package com.ca.tunaro.activites;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;

import androidx.activity.OnBackPressedCallback;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.bumptech.glide.Glide;
import com.ca.tunaro.BaseActivity;
import com.ca.tunaro.R;
import com.ca.tunaro.utils.SecurePrefs;
import com.google.android.material.chip.Chip;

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
    private View searchResults;
    private View playbackBar;
    private EditText searchInput;
    private Chip detailsChip;
    private Chip snippetChip;

    private boolean inSearch;
    private boolean barAnimating;
    private OnBackPressedCallback searchBackCallback;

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
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Search state is kept, but it comes back with the keyboard closed.
        if (inSearch) dropKeyboardAndFocus();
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
     * to sit just above the playback bar. Re-applied on every layout pass so a playback
     * bar that appears or changes height keeps the gap.
     */
    private void setupSearchBarPosition() {
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (!barAnimating) searchBar.setTranslationY(inSearch ? 0f : homeOffset());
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
    }

    /** Hook: search state left; the results list hides once its exit animation is done. */
    private void onSearchStateExited() {
        searchResults.postDelayed(() -> {
            if (!inSearch) searchResults.setVisibility(View.INVISIBLE);
        }, 600);
    }

    /** Query text or a chip changed. */
    private void onSearchInputChanged() {
    }

    /** The keyboard's Search key. */
    private void onImeSearch() {
        dropKeyboardAndFocus();
    }

    private String currentQuery() {
        return searchInput.getText().toString();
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
        if (!(searchResults instanceof ViewGroup)) return false;
        ViewGroup list = (ViewGroup) searchResults;
        for (int i = 0; i < list.getChildCount(); i++) {
            if (hits(list.getChildAt(i), x, y)) return true;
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
