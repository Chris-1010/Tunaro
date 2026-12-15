package com.ca.tunaro.activites;

import android.content.Intent;
import androidx.annotation.NonNull;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.Log;
import android.view.View;
import android.widget.AdapterView;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.activity.EdgeToEdge;
import androidx.appcompat.widget.Toolbar;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.ca.tunaro.BaseActivity;
import com.ca.tunaro.database.DatabaseHelper;
import com.ca.tunaro.models.SongRankInfo;
import com.ca.tunaro.services.SpotifySession;
import com.ca.tunaro.utils.AppExecutors;
import com.ca.tunaro.models.PlaylistModel;
import com.ca.tunaro.utils.ColorExtractor;
import com.ca.tunaro.utils.GradientBackground;
import com.ca.tunaro.utils.PlaylistSetup;
import com.ca.tunaro.R;
import com.ca.tunaro.utils.SelectedPlaylistHolder;
import com.ca.tunaro.utils.SelectedSongHolder;
import com.ca.tunaro.utils.StateMessage;
import com.ca.tunaro.models.SongModel;
import com.ca.tunaro.adapters.QueueLineDecoration;
import com.ca.tunaro.adapters.Song_RecyclerViewAdapter;
import com.ca.tunaro.interfaces.Song_RecyclerViewInterface;
import com.google.android.material.appbar.AppBarLayout;
import com.google.android.material.appbar.CollapsingToolbarLayout;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import se.michaelthelin.spotify.SpotifyApi;

public class PlaylistView extends BaseActivity implements Song_RecyclerViewInterface {
    private static final String STATE_PLAYLIST_ID = "playlist_id";
    private static final String TAG = "PlaylistView";

    private PlaylistModel selectedPlaylist;
    private Song_RecyclerViewAdapter adapter;
    private RecyclerView recyclerView;
    private QueueLineDecoration queueLineDecoration;
    // URI of the song currently highlighted as "now playing", to avoid
    // refreshing rows on every play/pause when the song hasn't changed.
    private String highlightedUri;

    // Searching
    private EditText searchBar;
    private ImageView searchIcon;
    private boolean searchModeActive = false;
    private ArrayList<SongModel> allSongs = new ArrayList<>();

    // Sorting
    private ImageView sortDirectionIcon;
    private ImageView sortIcon;
    private Spinner sortSpinner;
    private boolean isAscending = false;
    private SharedPreferences prefs;
    private static final String SORT_PREF_KEY = "playlist_sort_option";
    private static final String SORT_DIRECTION_KEY = "playlist_sort_direction";
    // Index of the "Rank" option in the sort spinner (appended, so earlier
    // indices the prefs rely on don't shift).
    private static final int SORT_RANK = 8;
    // Bumped on every sort/filter request so a slow background sort can't
    // overwrite the result of a newer one.
    private int sortGeneration = 0;
    private boolean firstResume = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (checkForRecovery()) return;

        EdgeToEdge.enable(this);
        setContentView(R.layout.activity_playlist_view);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
            return insets;
        });

        // Retrieve the selected playlist. When Android recreates this screen after destroying it
        // in the background, the holder may point at a different playlist by now: use the id
        // this instance saved.
        String savedPlaylistId = savedInstanceState != null
                ? savedInstanceState.getString(STATE_PLAYLIST_ID) : null;
        selectedPlaylist = savedPlaylistId != null
                ? SelectedPlaylistHolder.getInstance().getRecentPlaylist(savedPlaylistId)
                : SelectedPlaylistHolder.getInstance().getSelectedPlaylist();

        if (selectedPlaylist == null) {
            // Handle error - playlist not found
            showMessage("Couldn't open that playlist");
            finish();
            return;
        }

        // Set up initial UI with playlist details
        setupInitialUI();

        // Set up RecyclerView
        recyclerView = findViewById(R.id.song_recycler_view);
        recyclerView.setLayoutManager(new LinearLayoutManager(this));
        recyclerView.setHasFixedSize(true);
        recyclerView.setItemViewCacheSize(8);

        // Initialize adapter, empty for now
        adapter = new Song_RecyclerViewAdapter(this, this, new ArrayList<>());
        recyclerView.setAdapter(adapter);
        queueLineDecoration = new QueueLineDecoration(adapter);
        recyclerView.addItemDecoration(queueLineDecoration);

        // Swipe an album cover right to add/remove the song from the queue.
        adapter.setOnQueueChangeListener((position, added) -> {
            showMessage(added ? "Added to queue" : "Removed from queue");
            recyclerView.invalidateItemDecorations();
        });

        loadSongs();
    }

    /** Load the playlist's songs (cache first, then Spotify), streaming rows in as they arrive. */
    private void loadSongs() {
        StateMessage.hide(findViewById(R.id.empty_label));
        // Show loading state while fetching songs
        showShimmerLoading(true);

        // Get the shared SpotifyApi instance
        SpotifySession session = SpotifySession.get();
        SpotifyApi spotifyApi = session.getSpotifyApi();
        if (spotifyApi == null) {
            showLoadError();
            return;
        }

        // Load songs with progress updates
        PlaylistSetup.getPlaylistSongs(selectedPlaylist.getId(), spotifyApi,
                        (loadedSongs, currentCount, totalCount) -> runOnUiThread(() -> {
                            // Update adapter progressively as songs load
                            allSongs = new ArrayList<>(loadedSongs);
                            adapter.updateSongs(loadedSongs);

                            // Hide shimmer when songs start loading in
                            if (currentCount > 0) {
                                showShimmerLoading(false);
                            }

                            Log.d(TAG, "Loaded " + currentCount + " / " + totalCount + " songs");
                        }))
                .thenAccept(result -> {
                    if (result.songs == null) {
                        throw new CompletionException(new Exception("No songs retrieved"));
                    }
                    selectedPlaylist.setSongs(result.songs);
                    allSongs = new ArrayList<>(result.songs);

                    runOnUiThread(() -> {
                        showShimmerLoading(false);
                        adapter.updateSongs(result.songs);

                        // Setup search and sorting after songs are loaded
                        setupSearch();
                        setupSorting();

                        // Only cache if needed
                        if (result.needsCaching) {
                            CompletableFuture.runAsync(() -> {
                                PlaylistSetup.cacheSongsInBackground(selectedPlaylist.getId(), result.songs);
                            });
                        } else {
                            Log.d(TAG, "Skipping cache - all songs already cached");
                        }
                    });
                })
                .exceptionally(throwable -> {
                    runOnUiThread(() -> {
                        Log.e(TAG, "Failed to load playlist songs", throwable);
                        if (isDestroyed()) return;
                        if (allSongs == null || allSongs.isEmpty()) {
                            showLoadError();
                        } else {
                            // Some rows streamed in: keep them and offer a quiet retry.
                            showShimmerLoading(false);
                            showMessage("Couldn't load every song", R.string.retry,
                                    this::loadSongs);
                        }
                    });
                    return null;
                });
    }

    private void setupInitialUI() {
        String playlistName = selectedPlaylist.getPlaylistName();
        int songCount = selectedPlaylist.getSongCount();
        String playlistImage = selectedPlaylist.getImage();

        TextView nameView = findViewById(R.id.detailed_playlistName);
        TextView countView = findViewById(R.id.detailed_songCount);
        ImageView imageView = findViewById(R.id.detailed_playlistCover);

        // Enable marquee for long playlist names
        nameView.setSelected(true);
        nameView.setText(playlistName);
        countView.setText(getString(R.string.song_count, songCount));

        // Load main playlist image
        Glide.with(this)
                .load(playlistImage)
                .placeholder(R.drawable.playlist_placeholder)
                .error(R.drawable.playlist_placeholder)
                .transition(DrawableTransitionOptions.withCrossFade())
                .into(imageView);

        // Tap playlist cover to play from the first listed song
        imageView.setOnClickListener(v -> {
            ArrayList<SongModel> currentList = adapter.getSongs();
            if (currentList == null || currentList.isEmpty()) {
                showMessage("No songs loaded yet");
                return;
            }
            if (!playbackManager.isConnected()) {
                showMessage("Connecting to Spotify…");
                playbackManager.connectSpotify(this, () -> {
                    playbackManager.playQueue(currentList, 0);
                    onQueueCreated();
                });
            } else {
                playbackManager.playQueue(currentList, 0);
                onQueueCreated();
            }
        });

        // Set up Collapsible Header
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setDisplayShowHomeEnabled(true);
        }

        // Handle toolbar navigation click
        toolbar.setNavigationOnClickListener(v -> finish());

        // Get references to views
        ImageView collapsedImage = findViewById(R.id.collapsed_playlist_image);
        AppBarLayout appBarLayout = findViewById(R.id.app_bar);
        CollapsingToolbarLayout collapsingToolbar = findViewById(R.id.collapsing_toolbar);

        // Set playlist name as toolbar title
        collapsingToolbar.setTitle(selectedPlaylist.getPlaylistName());
        collapsingToolbar.setCollapsedTitleTextColor(getResources().getColor(android.R.color.white, getTheme()));
        collapsingToolbar.setExpandedTitleColor(getResources().getColor(android.R.color.transparent, getTheme()));

        // Load the same image into collapsed view
        Glide.with(this)
                .load(selectedPlaylist.getImage())
                .placeholder(R.drawable.playlist_placeholder)
                .error(R.drawable.playlist_placeholder)
                .transition(DrawableTransitionOptions.withCrossFade())
                .into(collapsedImage);

        // Add AppBarLayout offset listener to fade in/out the collapsed image. The card
        // wraps the image for rounded corners + border, so fade the card to keep them in sync.
        View collapsedImageCard = findViewById(R.id.collapsed_playlist_image_card);
        appBarLayout.addOnOffsetChangedListener((appBar, verticalOffset) -> {
            float percentage = Math.abs(verticalOffset) / (float) appBar.getTotalScrollRange();
            collapsedImageCard.setAlpha(percentage);
        });

        // Extract colors from the playlist image and apply dynamic background
        boolean animate = !ColorExtractor.isCached(playlistImage);
        ColorExtractor.extractColors(this, playlistImage, new ColorExtractor.ColorExtractionCallback() {
            @Override
            public void onColorExtracted(int dominantColor, int vibrantColor) {
                if (isDestroyed() || isFinishing()) return;
                applyGradientBackground(ColorExtractor.pickBackgroundColor(dominantColor, vibrantColor), animate);
            }

            @Override
            public void onError() {
                if (isDestroyed() || isFinishing()) return;
                applyGradientBackground(Color.parseColor("#424242"), animate);
            }
        });
    }

    private void applyGradientBackground(int dominantColor, boolean animate) {
        GradientBackground.apply(findViewById(R.id.main), dominantColor, animate);
    }

    private void setupSearch() {
        searchBar = findViewById(R.id.search_bar);
        searchIcon = findViewById(R.id.search_icon);

        searchBar.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                filterSongs(s.toString());
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });

        // The search icon (right of the sort-direction icon) toggles search mode: the sort widgets
        // are swapped inline for the search field, which is auto-focused with the keyboard shown.
        searchIcon.setOnClickListener(v -> setSearchMode(!searchModeActive));
    }

    // Swaps between the sort widgets and the inline search field. Entering focuses the field and
    // shows the keyboard; leaving clears the query, restores the sort, and hides the keyboard.
    private void setSearchMode(boolean active) {
        searchModeActive = active;
        int sortVis = active ? View.GONE : View.VISIBLE;
        sortIcon.setVisibility(sortVis);
        sortSpinner.setVisibility(sortVis);
        sortDirectionIcon.setVisibility(sortVis);
        searchBar.setVisibility(active ? View.VISIBLE : View.GONE);
        searchIcon.setImageResource(active ? R.drawable.ic_close : R.drawable.ic_search);

        android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (active) {
            // Collapse the header so more song rows are visible while searching.
            AppBarLayout appBarLayout = findViewById(R.id.app_bar);
            if (appBarLayout != null) appBarLayout.setExpanded(false, true);
            searchBar.requestFocus();
            if (imm != null) imm.showSoftInput(searchBar, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        } else {
            if (imm != null) imm.hideSoftInputFromWindow(searchBar.getWindowToken(), 0);
            showNoMatches(false);
            searchBar.setText(""); // Clearing re-applies the current sort via filterSongs.
        }
    }

    private void filterSongs(String query) {
        if (query == null || query.isEmpty()) {
            // Re-apply current sort when clearing search
            showNoMatches(false);
            sortSongs(currentSortOption());
            return;
        }

        ArrayList<SongModel> filteredList = new ArrayList<>();
        String lowercaseQuery = query.toLowerCase().trim();

        for (SongModel song : allSongs) {  // Use allSongs for filtering
            if (song.getName().toLowerCase().contains(lowercaseQuery) ||
                    song.getArtist().toLowerCase().contains(lowercaseQuery) ||
                    song.getAlbumName().toLowerCase().contains(lowercaseQuery)) {
                filteredList.add(song);
            }
        }

        // Apply current sort to filtered results
        displaySorted(filteredList, currentSortOption(), true);
    }

    // The spinner has no adapter until the async rank lookup finishes; fall back to the saved
    // sort (excluding Rank, which may not be offered) so search works in that window.
    private int currentSortOption() {
        if (sortSpinner != null && sortSpinner.getAdapter() != null) {
            return sortSpinner.getSelectedItemPosition();
        }
        int saved = prefs != null ? prefs.getInt(SORT_PREF_KEY, 0) : 0;
        return saved < 8 ? saved : 0;
    }

    private void showNoMatches(boolean show) {
        View emptyLabel = findViewById(R.id.empty_label);
        if (show) {
            StateMessage.showEmpty(emptyLabel, R.drawable.ic_search,
                    R.string.library_no_matches, R.string.library_no_matches_hint);
        } else {
            StateMessage.hide(emptyLabel);
        }
    }

    // Full-screen error in place of the list when nothing could be loaded.
    private void showLoadError() {
        showShimmerLoading(false);
        StateMessage.showError(findViewById(R.id.empty_label),
                R.string.playlist_error_title, R.string.connection_error_hint, this::loadSongs);
    }

    // Whether to offer "Rank" needs a DB lookup, so resolve it off the main
    // thread before building the sort controls.
    private void setupSorting() {
        // Bind the sort views and saved prefs synchronously: search listeners are already live
        // and read them before the rank lookup below returns.
        sortDirectionIcon = findViewById(R.id.sort_direction_icon);
        sortIcon = findViewById(R.id.sort_icon);
        sortSpinner = findViewById(R.id.sort_spinner);
        prefs = getSharedPreferences("PlaylistPrefs", MODE_PRIVATE);
        isAscending = prefs.getBoolean(SORT_DIRECTION_KEY, false);

        final List<String> ids = new ArrayList<>();
        for (SongModel song : allSongs) ids.add(song.getId());
        AppExecutors.io().execute(() -> {
            boolean ranked;
            try {
                ranked = hasAnyRankedSong(ids);
            } catch (RuntimeException e) {
                Log.e(TAG, "Rank lookup failed", e);
                ranked = false;
            }
            final boolean offerRank = ranked;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                setupSorting(offerRank);
            });
        });
    }

    private void setupSorting(boolean offerRank) {
        // Set up spinner adapter with custom view. "Title" (index 2) is intentionally kept in the
        // array so existing sort/pref indices don't shift, but it is hidden from the dropdown
        // (search covers title lookup); see getDropDownView.
        // "Rank" (index 8) is only offered once at least one song in the playlist has been ranked,
        // so a playlist the user has never ranked doesn't dangle a dead sort option.
        List<String> optionList = new ArrayList<>(Arrays.asList(
                "Date Added", "Last Listened", "Title", "Length", "Artist", "Popularity", "Listen Count", "Release Date"));
        if (offerRank) {
            optionList.add("Rank");
        }
        String[] sortOptions = optionList.toArray(new String[0]);
        final int hiddenTitleIndex = 2;
        ArrayAdapter<String> sortAdapter = new ArrayAdapter<String>(this, R.layout.spinner_dropdown_item, sortOptions) {
            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                // Create a completely custom TextView programmatically for selected item
                TextView textView = new TextView(getContext());
                textView.setText(getItem(position));
                textView.setTextColor(Color.WHITE);
                textView.setTextSize(16);
                textView.setPadding(0, 0, 0, 0);  // No padding - spinner already has padding
                textView.setGravity(android.view.Gravity.CENTER_VERTICAL);
                textView.setSingleLine(true);
                textView.setEllipsize(null);

                // Set layout parameters to ensure text isn't clipped
                android.view.ViewGroup.LayoutParams params = new android.view.ViewGroup.LayoutParams(
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                        android.view.ViewGroup.LayoutParams.MATCH_PARENT
                );
                textView.setLayoutParams(params);

                return textView;
            }

            @Override
            public View getDropDownView(int position, View convertView, android.view.ViewGroup parent) {
                // Fully hide the "Title" row so it can't be picked and leaves no visible gap,
                // without renumbering the option indices the sort logic and prefs rely on.
                // Returning a fresh zero-height, non-painting View collapses the popup row slot
                // entirely; mutating the recycled TextView leaves the row's background band behind.
                if (position == hiddenTitleIndex) {
                    View blank = new View(getContext());
                    blank.setLayoutParams(new AbsListView.LayoutParams(
                            AbsListView.LayoutParams.MATCH_PARENT, 0));
                    return blank;
                }
                return super.getDropDownView(position, null, parent);
            }
        };
        sortAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        sortSpinner.setAdapter(sortAdapter);

        // Load saved preferences
        int savedSortOption = prefs.getInt(SORT_PREF_KEY, 0); // Default to Date Added
        isAscending = prefs.getBoolean(SORT_DIRECTION_KEY, false); // Default to descending

        // A stored Rank selection (index 8) is out of range when Rank isn't offered
        // for this playlist; clamp it so setSelection can't crash.
        if (savedSortOption >= sortOptions.length) {
            savedSortOption = 0;
        }

        sortSpinner.setSelection(savedSortOption);

        updateSortDirectionIcon();

        // Set up click listener for sort direction
        sortDirectionIcon.setOnClickListener(v -> {
            isAscending = !isAscending;
            updateSortDirectionIcon();
            prefs.edit().putBoolean(SORT_DIRECTION_KEY, isAscending).apply();

            // If there's an active search, re-filter to maintain search results
            String currentQuery = searchBar.getText().toString();
            if (!currentQuery.isEmpty()) {
                filterSongs(currentQuery);
            } else {
                sortSongs(sortSpinner.getSelectedItemPosition());
            }
        });

        sortSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                prefs.edit().putInt(SORT_PREF_KEY, position).apply();

                // If there's an active search, re-filter to maintain search results
                String currentQuery = searchBar.getText().toString();
                if (!currentQuery.isEmpty()) {
                    filterSongs(currentQuery);
                } else {
                    sortSongs(position);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
    }

    // True if any of the given songs has an Elo rating. Blocking DB call.
    private boolean hasAnyRankedSong(List<String> ids) {
        if (ids.isEmpty()) return false;
        return !DatabaseHelper.getInstance(this).getRankInfoBatch(ids).isEmpty();
    }

    private void updateSortDirectionIcon() {
        sortDirectionIcon.setImageResource(isAscending ?
                R.drawable.ic_arrow_upward :
                R.drawable.ic_arrow_downward);
    }

    // DB-backed values a sort option orders by and the rows' contextual line shows.
    private static final class SortData {
        Map<String, String> lastListened;
        Map<String, Integer> popularity;
        Map<String, Integer> listenCounts;
        Map<String, SongRankInfo> rankInfo;
    }

    private static boolean sortNeedsDb(int sortOption) {
        return sortOption == 1 || sortOption == 5 || sortOption == 6 || sortOption == SORT_RANK;
    }

    // Blocking: run on the I/O executor whenever sortNeedsDb(sortOption).
    private SortData loadSortData(List<SongModel> songs, int sortOption) {
        SortData data = new SortData();
        if (!sortNeedsDb(sortOption)) return data;
        List<String> ids = new ArrayList<>();
        for (SongModel song : songs) ids.add(song.getId());
        DatabaseHelper db = DatabaseHelper.getInstance(this);
        if (sortOption == 1) data.lastListened = db.getVariantMostRecentListenTimestampsBatch(ids);
        else if (sortOption == 5) data.popularity = db.getVariantPopularityBatch(ids);
        else if (sortOption == 6) data.listenCounts = db.getVariantListenCountsBatch(ids);
        else data.rankInfo = computeLocalRankInfo(ids);
        return data;
    }

    /**
     * Sorts {@code songs} and shows them. Options backed by listen history,
     * popularity or rank load their data and sort on the I/O executor; the rest
     * sort in place immediately. Stale results from superseded requests are dropped.
     */
    private void displaySorted(ArrayList<SongModel> songs, int sortOption, boolean isSearchResult) {
        final int generation = ++sortGeneration;
        final boolean ascending = isAscending;
        if (!sortNeedsDb(sortOption)) {
            applySortToList(songs, sortOption, new SortData(), ascending);
            showSorted(songs, sortOption, new SortData(), isSearchResult);
            return;
        }
        AppExecutors.io().execute(() -> {
            SortData data;
            try {
                data = loadSortData(songs, sortOption);
            } catch (RuntimeException e) {
                Log.e(TAG, "Sort data load failed", e);
                data = new SortData();
            }
            applySortToList(songs, sortOption, data, ascending);
            final SortData loaded = data;
            runOnUiThread(() -> {
                if (generation != sortGeneration || isDestroyed()) return;
                showSorted(songs, sortOption, loaded, isSearchResult);
            });
        });
    }

    private void showSorted(ArrayList<SongModel> songs, int sortOption, SortData data, boolean isSearchResult) {
        // Maps first, so rows never flash an empty contextual line.
        if (data.lastListened != null) adapter.updateLastListenedMap(data.lastListened);
        if (data.popularity != null) adapter.updatePopularityMap(data.popularity);
        if (data.listenCounts != null) adapter.updateListenCounts(data.listenCounts);
        if (data.rankInfo != null) adapter.updateRankInfoMap(data.rankInfo);
        adapter.updateSortContext(sortOption);
        adapter.updateSongs(songs);
        // A new order or filter always starts at the top. updateSongs dispatches its diff
        // synchronously, so this lands after the new order is applied and overrides the
        // diff's default of keeping the previously visible row anchored.
        recyclerView.stopScroll();
        recyclerView.scrollToPosition(0);
        queueLineDecoration.setQueueMatchesDisplay(false);
        if (isSearchResult) showNoMatches(songs.isEmpty());
    }

    // Pure ordering over preloaded data; safe to call off the main thread.
    private void applySortToList(ArrayList<SongModel> songs, int sortOption, SortData data, boolean ascending) {
        // Rank sorts by Elo rating, but unranked songs must always trail the ranked
        // ones regardless of direction, so it can't use the generic reversal below.
        if (sortOption == SORT_RANK) {
            sortByRank(songs, data.rankInfo != null ? data.rankInfo : new java.util.HashMap<>(), ascending);
            return;
        }

        Comparator<SongModel> comparator = null;

        switch (sortOption) {
            case 0: // Date Added
                comparator = Comparator.comparing(SongModel::getDateAddedToPlaylist, Comparator.nullsLast(Comparator.naturalOrder()));
                break;
            case 1: // Last Listened
                Map<String, String> timestampMap = data.lastListened != null
                        ? data.lastListened : new java.util.HashMap<>();

                // Support both timestamp formats (milliseconds included for Tunaro records, not for Spotify)
                java.text.SimpleDateFormat formatWithMillis = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.getDefault());
                java.text.SimpleDateFormat formatWithoutMillis = new java.text.SimpleDateFormat(
                        "yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.getDefault());
                formatWithMillis.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
                formatWithoutMillis.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));

                comparator = (song1, song2) -> {
                    String timestamp1 = timestampMap.get(song1.getId());
                    String timestamp2 = timestampMap.get(song2.getId());

                    Date date1 = null;
                    Date date2 = null;

                    if (timestamp1 != null) {
                        try {
                            try {
                                date1 = formatWithMillis.parse(timestamp1);
                            } catch (java.text.ParseException e) {
                                date1 = formatWithoutMillis.parse(timestamp1);
                            }
                        } catch (java.text.ParseException e) {
                            // Leave as null
                        }
                    }
                    if (timestamp2 != null) {
                        try {
                            try {
                                date2 = formatWithMillis.parse(timestamp2);
                            } catch (java.text.ParseException e) {
                                date2 = formatWithoutMillis.parse(timestamp2);
                            }
                        } catch (java.text.ParseException e) {
                            // Leave as null
                        }
                    }

                    if (date1 != null && date2 != null) {
                        return date1.compareTo(date2);
                    } else if (date1 != null) {
                        return 1;
                    } else if (date2 != null) {
                        return -1;
                    } else {
                        return 0;
                    }
                };
                break;
            case 2: // Title
                comparator = Comparator.comparing(SongModel::getName, String.CASE_INSENSITIVE_ORDER);
                break;
            case 3: // Length
                comparator = Comparator.comparingInt(SongModel::getDuration);
                break;
            case 4: // Artist
                comparator = Comparator.comparing(SongModel::getArtist, String.CASE_INSENSITIVE_ORDER);
                break;
            case 5: // Popularity (variant-aware: uses max across ISRC siblings)
                Map<String, Integer> popularityMap = data.popularity != null
                        ? data.popularity : new java.util.HashMap<>();
                comparator = (song1, song2) -> Integer.compare(
                        popularityMap.getOrDefault(song1.getId(), song1.getPopularity()),
                        popularityMap.getOrDefault(song2.getId(), song2.getPopularity()));
                break;
            case 6: // Listen Count (variant-aware: sums across ISRC siblings)
                Map<String, Integer> listenCountMap = data.listenCounts != null
                        ? data.listenCounts : new java.util.HashMap<>();

                comparator = (song1, song2) -> {
                    int count1 = listenCountMap.getOrDefault(song1.getId(), 0);
                    int count2 = listenCountMap.getOrDefault(song2.getId(), 0);
                    return Integer.compare(count1, count2);
                };
                break;
            case 7: // Release Date
                comparator = (song1, song2) -> {
                    String date1 = song1.getReleaseDate();
                    String date2 = song2.getReleaseDate();

                    if (date1 != null && date2 != null) {
                        return date1.compareTo(date2);
                    } else if (date1 != null) {
                        return 1;
                    } else if (date2 != null) {
                        return -1;
                    } else {
                        return 0;
                    }
                };
                break;
        }

        if (comparator != null) {
            if (!ascending) {
                comparator = comparator.reversed();
            }
            songs.sort(comparator);
        }
    }

    // Sort by Elo rank: ranked songs first (highest rating first by default, or
    // lowest first when ascending), then all unranked songs in their existing order.
    private static void sortByRank(ArrayList<SongModel> songs, Map<String, SongRankInfo> rankInfo,
                                   boolean ascending) {
        songs.sort((s1, s2) -> {
            com.ca.tunaro.models.SongRankInfo i1 = rankInfo.get(s1.getId());
            com.ca.tunaro.models.SongRankInfo i2 = rankInfo.get(s2.getId());
            if (i1 != null && i2 != null) {
                int cmp = Double.compare(i1.rating, i2.rating);  // ascending by rating
                return ascending ? cmp : -cmp;
            }
            if (i1 != null) return -1;  // ranked always before unranked
            if (i2 != null) return 1;
            return 0;                    // both unranked: keep order (stable sort)
        });
    }

    private void sortSongs(int sortOption) {
        if (adapter == null || selectedPlaylist == null) return;

        displaySorted(new ArrayList<>(allSongs), sortOption, false);
    }

    // Rank shown next to a song is computed on the fly relative to THIS playlist's
    // rated songs, not the global standings: order by Elo rating descending, songs
    // with an equal rating share a rank, and ranks are contiguous (1, 2, 2, 3, …)
    // so a playlist missing some globally-higher songs still starts at #1. The raw
    // rating is carried through for display. Unrated songs are simply absent.
    private Map<String, com.ca.tunaro.models.SongRankInfo> computeLocalRankInfo(List<String> ids) {
        DatabaseHelper db = DatabaseHelper.getInstance(this);
        Map<String, com.ca.tunaro.models.SongRankInfo> global = db.getRankInfoBatch(ids);

        // Distinct ratings, highest first → dense rank number.
        java.util.TreeSet<Long> distinct = new java.util.TreeSet<>(java.util.Collections.reverseOrder());
        for (com.ca.tunaro.models.SongRankInfo info : global.values()) {
            distinct.add(ratingKey(info.rating));
        }
        Map<Long, Integer> rankForRating = new java.util.HashMap<>();
        int rank = 1;
        for (Long key : distinct) rankForRating.put(key, rank++);

        Map<String, com.ca.tunaro.models.SongRankInfo> local = new java.util.HashMap<>();
        for (Map.Entry<String, com.ca.tunaro.models.SongRankInfo> entry : global.entrySet()) {
            double rating = entry.getValue().rating;
            local.put(entry.getKey(),
                    new com.ca.tunaro.models.SongRankInfo(rankForRating.get(ratingKey(rating)), rating));
        }
        return local;
    }

    // Bucket ratings that are equal up to floating-point dust so tied Elos, which
    // arise naturally (all first-round winners land on the same value), share a rank.
    private static long ratingKey(double rating) {
        return Math.round(rating * 1000.0);
    }

    private void showShimmerLoading(boolean isLoading) {
        StateMessage.setShimmer(findViewById(R.id.shimmer_view_container), isLoading);
        RecyclerView recyclerView = findViewById(R.id.song_recycler_view);
        recyclerView.setVisibility(isLoading ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // A note or snippet may have changed in SongView; refresh the row icons.
        // The adapter already loaded them on creation, so skip the first resume.
        if (firstResume) firstResume = false;
        else if (adapter != null) adapter.refreshAnnotationFlags();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (selectedPlaylist != null) {
            outState.putString(STATE_PLAYLIST_ID, selectedPlaylist.getId());
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Clear the selection only when the user leaves. Android also destroys this screen in
        // the background under memory pressure and recreates it on back; it needs the
        // playlist again then.
        if (isFinishing()) {
            SelectedPlaylistHolder.getInstance().clearSelectedPlaylist();
        }
    }

    /**
     * Launch SongView activity when selected
     */
    @Override
    public void onItemClick(int position, View itemView) {
        SongModel clickedSong = adapter.getSongs().get(position);

        // Set the selected song in the singleton
        SelectedSongHolder.getInstance().setSelectedSong(clickedSong);

        // Start the SongView activity
        Intent intent = new Intent(this, SongView.class);
        intent.putExtra("playlist_name", selectedPlaylist.getPlaylistName());
        startActivity(intent);
    }

    // A queue was just created from this screen: queued rows need their lime
    // edge, so refresh the whole list once and reset the highlight tracker.
    private void onQueueCreated() {
        queueLineDecoration.setQueueMatchesDisplay(true);
        if (adapter != null) adapter.refreshPlaybackState();
        SongModel current = playbackManager.getCurrentSong();
        highlightedUri = current != null ? current.getUri() : null;
    }

    @Override
    public void onPlaybackStateChanged(boolean isPlaying, SongModel currentSong) {
        super.onPlaybackStateChanged(isPlaying, currentSong);
        if (adapter == null) return;
        // The row highlight only depends on which song is current, not on the
        // play/paused state. A pure play<->pause toggle needs no rebind; only
        // when the current song changes do the old and new rows update.
        String newUri = currentSong != null ? currentSong.getUri() : null;
        if (!java.util.Objects.equals(newUri, highlightedUri)) {
            // The now-playing highlight moved, but the queue membership of rows
            // shifts too: the song that just started playing is no longer
            // "upcoming", so its lime queued edge must clear. Rebind the whole
            // list's playback indicators so every row re-evaluates its queued
            // state, and refresh the connecting line decoration to match.
            adapter.refreshPlaybackState();
            recyclerView.invalidateItemDecorations();
            highlightedUri = newUri;
        }
    }

    // Grey the queued edges and connecting line while the queue is dormant.
    @Override
    public void onQueueDormancyChanged(boolean dormant, @Nullable String activeDeviceName) {
        super.onQueueDormancyChanged(dormant, activeDeviceName);
        if (adapter != null) adapter.setQueueDormant(dormant);
    }

    // Start queue from this position
    @Override
    public void onAlbumCoverClick(int position) {
        ArrayList<SongModel> currentList = adapter.getSongs();
        if (!playbackManager.isConnected()) {
            showMessage("Connecting to Spotify…");
            playbackManager.connectSpotify(this, () -> {
                playbackManager.playQueue(currentList, position);
                onQueueCreated();
            });
        } else {
            playbackManager.playQueue(currentList, position);
            onQueueCreated();
        }
    }

    // Play song individually (no queue)
    @Override
    public void onAlbumCoverLongClick(int position) {
        SongModel clickedSong = adapter.getSongs().get(position);

        if (!playbackManager.isConnected()) {
            showMessage("Connecting to Spotify…");
            playbackManager.connectSpotify(this, () -> {
                playbackManager.playSong(clickedSong);
            });
        } else {
            playbackManager.playSong(clickedSong);
        }
    }

}