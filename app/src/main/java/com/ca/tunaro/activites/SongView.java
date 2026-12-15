package com.ca.tunaro.activites;

import android.annotation.SuppressLint;
import androidx.annotation.NonNull;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.viewpager2.widget.ViewPager2;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.ca.tunaro.BaseActivity;
import android.content.Intent;

import com.ca.tunaro.R;
import com.ca.tunaro.adapters.SongTabAdapter;
import com.ca.tunaro.database.DatabaseHelper;
import com.ca.tunaro.fragments.ManagePlaylistsSheet;
import com.ca.tunaro.models.PlaylistModel;
import com.ca.tunaro.models.SongModel;
import com.ca.tunaro.services.SpotifySession;
import com.ca.tunaro.utils.AppExecutors;
import com.ca.tunaro.utils.ColorExtractor;
import com.ca.tunaro.utils.SnippetTheme;
import com.ca.tunaro.utils.SelectedPlaylistHolder;

import se.michaelthelin.spotify.model_objects.specification.ArtistSimplified;
import se.michaelthelin.spotify.model_objects.specification.Image;
import se.michaelthelin.spotify.model_objects.specification.Track;
import com.ca.tunaro.utils.SelectedSongHolder;
import com.google.android.material.tabs.TabLayout;

import java.util.ArrayList;
import java.util.List;

public class SongView extends BaseActivity {
    private static final String STATE_SONG = "song";
    private static final String TAG = "SongView";

    private SongModel selectedSong;
    private List<String> allVariantUris = new ArrayList<>();
    private TabLayout tabLayout;
    private ViewPager2 viewPager;
    private SongTabAdapter tabAdapter;
    private boolean openedFromPlaybackBar;

    // Themed tab text colours, derived from the album art.
    private int tabSelectedTextColor = Color.BLACK;
    private int tabUnselectedTextColor = Color.WHITE;

    private boolean playlistPanelVisible = false;
    private static final int PANEL_WIDTH_DP = 56;
    private int playlistPanelGeneration = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (checkForRecovery()) return;

        openedFromPlaybackBar = getIntent().getBooleanExtra("from_playback_bar", false);
        setContentView(R.layout.activity_song_view);

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
            Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());

            View headerContent = findViewById(R.id.header_content);
            if (headerContent != null) {
                headerContent.setPadding(
                        headerContent.getPaddingLeft(),
                        systemBars.top + 16,
                        headerContent.getPaddingRight(),
                        headerContent.getPaddingBottom()
                );
            }

            View playbackBar = findViewById(R.id.playback_bar);
            if (playbackBar != null) {
                ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) playbackBar.getLayoutParams();
                params.bottomMargin = systemBars.bottom;
                playbackBar.setLayoutParams(params);
            }

            return WindowInsetsCompat.CONSUMED;
        });

        // Prefer the song this instance saved: when Android recreates this screen after destroying
        // it in the background, the holder may hold another song or none.
        SongModel savedSong = savedInstanceState != null
                ? (SongModel) savedInstanceState.getSerializable(STATE_SONG) : null;
        selectedSong = savedSong != null ? savedSong : SelectedSongHolder.getInstance().getSelectedSong();
        if (selectedSong == null) {
            finish();
            return;
        }

        allVariantUris.add(selectedSong.getId());

        // Render the lean song from the holder straight away; the full model, ISRC
        // variants and counts load off the main thread and bind the tabs and panel.
        setupBackButton();
        setupBasicSongInfo();
        setupAlbumCover();
        setupPlaylistPanel();
        setupTabs();
        // After setupTabs: cached colours arrive synchronously and theme the tabs.
        setupDynamicBackground();
        loadSongDetails(selectedSong.getId());
    }

    /**
     * Upgrades the lean song to the full DB model so the Details tab has complete metadata.
     * Rows can be partial stubs: PlaybackManager writes name/duration only on track change,
     * and older writers stored album_id without the album row or artist links. Any of those
     * counts as missing and forces a refetch from the API.
     */
    private void loadSongDetails(String songId) {
        DatabaseHelper db = DatabaseHelper.getInstance(getApplicationContext());
        AppExecutors.io().execute(() -> {
            SongModel fullSong = db.getFullSong(songId);
            boolean loadingFromApi = fullSong == null
                    || fullSong.getAlbumId() == null
                    || fullSong.getAlbumName() == null
                    || fullSong.getArtist().isEmpty();
            List<String> variants = new ArrayList<>();
            variants.add(songId);
            if (!loadingFromApi) variants.addAll(db.getIsrcLinkedUris(songId));
            int noteCount = db.countNotesForUris(variants);
            int snippetCount = db.countSnippetsForUris(variants);

            postIfAlive(() -> {
                allVariantUris = variants;
                if (!loadingFromApi) {
                    applyLoadedSong(fullSong);
                } else {
                    startHeaderShimmer();
                    showNewSongPill();
                    fetchAndPopulateFromApi(songId);
                }
                updateTabBadge(1, noteCount);
                updateTabBadge(2, snippetCount);
                bindTabAdapter(loadingFromApi);
                populatePlaylistPanel();
            });
        });
    }

    /** Swaps in the full model, refreshing the header only where it differs from the lean one. */
    private void applyLoadedSong(SongModel fullSong) {
        String oldCover = selectedSong.getAlbumCoverUrl();
        selectedSong = fullSong;
        if (oldCover == null ? fullSong.getAlbumCoverUrl() != null
                : !oldCover.equals(fullSong.getAlbumCoverUrl())) {
            setupBasicSongInfo();
            setupDynamicBackground();
        } else {
            TextView nameView = findViewById(R.id.SongView_SongName);
            TextView artistView = findViewById(R.id.SongView_ArtistName);
            nameView.setText(fullSong.getName());
            artistView.setText(fullSong.getArtist());
        }
    }

    /** Runs {@code action} on the main thread unless the activity has gone away meanwhile. */
    private void postIfAlive(Runnable action) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            action.run();
        });
    }

    private void startHeaderShimmer() {
        TextView nameView = findViewById(R.id.SongView_SongName);
        if (nameView == null) return;
        android.view.ViewGroup parent = (android.view.ViewGroup) nameView.getParent();
        if (parent instanceof com.facebook.shimmer.ShimmerFrameLayout) return; // already wrapped

        int nameIndex = parent.indexOfChild(nameView);
        TextView artistView = findViewById(R.id.SongView_ArtistName);
        View artistChips = findViewById(R.id.SongView_ArtistChips);

        com.facebook.shimmer.ShimmerFrameLayout shimmer = new com.facebook.shimmer.ShimmerFrameLayout(this);
        shimmer.setId(R.id.song_info_shimmer);
        android.widget.LinearLayout.LayoutParams lp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        shimmer.setLayoutParams(lp);

        android.widget.LinearLayout inner = new android.widget.LinearLayout(this);
        inner.setOrientation(android.widget.LinearLayout.VERTICAL);
        inner.setGravity(android.view.Gravity.CENTER);
        android.widget.LinearLayout.LayoutParams innerLp = new android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        inner.setLayoutParams(innerLp);

        parent.removeView(nameView);
        if (artistView != null) parent.removeView(artistView);
        if (artistChips != null) parent.removeView(artistChips);
        inner.addView(nameView);
        if (artistView != null) inner.addView(artistView);
        if (artistChips != null) inner.addView(artistChips);
        shimmer.addView(inner);
        parent.addView(shimmer, nameIndex);

        shimmer.startShimmer();
    }

    private void stopHeaderShimmer() {
        View shimmerView = findViewById(R.id.song_info_shimmer);
        if (!(shimmerView instanceof com.facebook.shimmer.ShimmerFrameLayout)) return;
        com.facebook.shimmer.ShimmerFrameLayout shimmer = (com.facebook.shimmer.ShimmerFrameLayout) shimmerView;
        shimmer.stopShimmer();

        android.widget.LinearLayout inner = (android.widget.LinearLayout) shimmer.getChildAt(0);
        android.view.ViewGroup parent = (android.view.ViewGroup) shimmer.getParent();
        int shimmerIndex = parent.indexOfChild(shimmer);

        TextView nameView = inner.findViewById(R.id.SongView_SongName);
        TextView artistView = inner.findViewById(R.id.SongView_ArtistName);
        View artistChips = inner.findViewById(R.id.SongView_ArtistChips);
        inner.removeAllViews();
        shimmer.removeAllViews();
        parent.removeView(shimmer);

        if (nameView != null) parent.addView(nameView, shimmerIndex);
        if (artistView != null) parent.addView(artistView, shimmerIndex + 1);
        if (artistChips != null) parent.addView(artistChips, shimmerIndex + 2);
    }

    private void fetchAndPopulateFromApi(String spotifyUri) {
        SpotifySession session = SpotifySession.get();
        if (session.getSpotifyApi() == null) {
            stopHeaderShimmer();
            return;
        }

        String trackId = spotifyUri.substring(spotifyUri.lastIndexOf(":") + 1);
        Log.d(TAG, "API: getTrack trackId=" + trackId + " (song not yet in DB)");

        session.executeWithTokenRefresh(() -> session.getSpotifyApi().getTrack(trackId).build())
                .thenAccept(track -> {
                    if (track == null) {
                        postIfAlive(this::stopHeaderShimmer);
                        return;
                    }

                    se.michaelthelin.spotify.model_objects.specification.AlbumSimplified trackAlbum = track.getAlbum();
                    Image[] images = trackAlbum != null ? trackAlbum.getImages() : null;
                    String imageUrl = images != null && images.length > 0 ? images[0].getUrl() : null;

                    SongModel.Album album = trackAlbum != null ? new SongModel.Album(
                            trackAlbum.getId(),
                            trackAlbum.getName(),
                            trackAlbum.getAlbumType() != null ? trackAlbum.getAlbumType().getType() : null,
                            trackAlbum.getReleaseDate(),
                            imageUrl
                    ) : null;

                    String isrc = null;
                    if (track.getExternalIds() != null && track.getExternalIds().getExternalIds() != null) {
                        isrc = track.getExternalIds().getExternalIds().getOrDefault("isrc", null);
                    }

                    Boolean playable = track.getIsPlayable();
                    ArtistSimplified[] artists = track.getArtists();
                    SongModel fullSong = new SongModel(
                            spotifyUri,
                            track.getName(),
                            artists,
                            track.getDurationMs(),
                            spotifyUri,
                            track.getPopularity(),
                            album,
                            isrc,
                            null,
                            playable == null || playable
                    );

                    DatabaseHelper dbHelper = DatabaseHelper.getInstance(getApplicationContext());
                    dbHelper.upsertFullTrack(track, fullSong);
                    List<String> variants = new ArrayList<>();
                    variants.add(fullSong.getId());
                    variants.addAll(dbHelper.getIsrcLinkedUris(fullSong.getId()));

                    postIfAlive(() -> {
                        selectedSong = fullSong;
                        stopHeaderShimmer();
                        TextView nameView = findViewById(R.id.SongView_SongName);
                        View artistChips = findViewById(R.id.SongView_ArtistChips);
                        if (nameView != null) nameView.setAlpha(0f);
                        if (artistChips != null) artistChips.setAlpha(0f);
                        setupBasicSongInfo();
                        if (nameView != null) nameView.animate().alpha(1f).setDuration(300).start();
                        if (artistChips != null) artistChips.animate().alpha(1f).setDuration(300).start();
                        setupDynamicBackground();
                        // Recreate the adapter so the Details tab picks up the full metadata
                        allVariantUris = variants;
                        bindTabAdapter(false);
                        populatePlaylistPanel();
                    });
                })
                .exceptionally(throwable -> {
                    Log.e(TAG, "Failed to fetch track metadata", throwable);
                    postIfAlive(this::stopHeaderShimmer);
                    return null;
                });
    }

    private void setupBackButton() {
        LinearLayout backButton = findViewById(R.id.back_button);
        TextView backButtonText = findViewById(R.id.back_button_text);

        String source = getIntent().getStringExtra("source");
        String playlistName = getIntent().getStringExtra("playlist_name");

        if (playlistName != null && !playlistName.isEmpty()) {
            backButtonText.setText("Back to " + playlistName);
        } else if ("search".equals(source)) {
            backButtonText.setText("Back to Search");
        } else {
            backButtonText.setText("Back");
        }

        backButton.setOnClickListener(v -> finish());
    }

    private void setupBasicSongInfo() {
        TextView nameView = findViewById(R.id.SongView_SongName);
        TextView artistView = findViewById(R.id.SongView_ArtistName);
        ImageView albumCoverImageView = findViewById(R.id.SongView_AlbumCover);

        nameView.setText(selectedSong.getName());
        nameView.setSelected(true);
        // Kept in sync for the hidden shimmer/fade placeholder; the visible names are chips.
        artistView.setText(selectedSong.getArtist());
        setupArtistChips();

        Glide.with(this)
                .load(selectedSong.getAlbumCoverUrl())
                .placeholder(R.drawable.song_placeholder)
                .error(R.drawable.song_placeholder)
                .transition(DrawableTransitionOptions.withCrossFade())
                .into(albumCoverImageView);
    }

    // Renders the artist subtitle as one tappable chip per artist, each opening ArtistView for
    // that artist. Artist ids live in the local DB (SongModel carries only names), so they are
    // resolved off the UI thread. Mirrors the per-artist pills in the Details tab, relocated here.
    private void setupArtistChips() {
        if (selectedSong == null) return;
        final String songId = selectedSong.getId();
        DatabaseHelper db = DatabaseHelper.getInstance(getApplicationContext());
        AppExecutors.io().execute(() -> {
            List<com.ca.tunaro.models.Artist> artists = db.getSongArtists(songId);
            postIfAlive(() -> renderArtistChips(artists));
        });
    }

    private void renderArtistChips(List<com.ca.tunaro.models.Artist> artists) {
        final LinearLayout container = findViewById(R.id.SongView_ArtistChips);
        if (container == null) return;
        container.removeAllViews();
        if (artists == null || artists.isEmpty()) return;

        // Build every chip up front so their measured widths are known before packing.
        final List<TextView> chips = new ArrayList<>();
        for (com.ca.tunaro.models.Artist artist : artists) chips.add(buildArtistChip(artist));

        // Packing needs the container's laid-out width, which isn't known until a layout pass, so
        // defer it. Re-pack on width changes (e.g. rotation) too.
        if (container.getWidth() > 0) {
            packChipsIntoRows(container, chips);
        } else {
            container.getViewTreeObserver().addOnGlobalLayoutListener(
                    new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
                        @Override
                        public void onGlobalLayout() {
                            if (container.getWidth() <= 0) return;
                            container.getViewTreeObserver().removeOnGlobalLayoutListener(this);
                            packChipsIntoRows(container, chips);
                        }
                    });
        }
    }

    private TextView buildArtistChip(com.ca.tunaro.models.Artist artist) {
        float density = getResources().getDisplayMetrics().density;
        int padH = Math.round(12 * density);
        int padV = Math.round(5 * density);

        TextView chip = new TextView(this);
        chip.setText(artist.getName());
        chip.setTextColor(Color.WHITE);
        chip.setTextSize(14f);
        chip.setTypeface(chip.getTypeface(), android.graphics.Typeface.BOLD);
        chip.setPadding(padH, padV, padH, padV);
        chip.setBackgroundResource(R.drawable.rounded_md);
        chip.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF00116A));

        if (artist.getArtistId() != null) {
            chip.setOnClickListener(v -> {
                Intent intent = new Intent(SongView.this, ArtistView.class);
                intent.putExtra("artist_id", artist.getArtistId());
                intent.putExtra("artist_name", artist.getName());
                startActivity(intent);
            });
        }
        return chip;
    }

    // Greedily packs chips into rows that fit the container width, then distributes each row's
    // chips with even gaps (including the outer edges — "space-evenly") using weighted spacers.
    private void packChipsIntoRows(LinearLayout container, List<TextView> chips) {
        container.removeAllViews();
        int available = container.getWidth() - container.getPaddingLeft() - container.getPaddingRight();
        if (available <= 0) available = getResources().getDisplayMetrics().widthPixels;

        float density = getResources().getDisplayMetrics().density;
        int minGap = Math.round(8 * density); // Minimum breathing room reserved per gap when packing.
        int rowMarginV = Math.round(4 * density);

        int widthSpec = View.MeasureSpec.makeMeasureSpec(available, View.MeasureSpec.AT_MOST);
        int heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);

        List<TextView> row = new ArrayList<>();
        int rowChipsWidth = 0;
        for (TextView chip : chips) {
            chip.measure(widthSpec, heightSpec);
            int w = chip.getMeasuredWidth();
            // Reserve a minimum gap on both sides of each chip when testing the fit.
            int needed = rowChipsWidth + w + (row.size() + 1) * minGap;
            if (!row.isEmpty() && needed > available) {
                container.addView(buildChipRow(row, rowMarginV));
                row = new ArrayList<>();
                rowChipsWidth = 0;
            }
            row.add(chip);
            rowChipsWidth += w;
        }
        if (!row.isEmpty()) container.addView(buildChipRow(row, rowMarginV));
    }

    // A full-width horizontal row: weighted spacers before, between, and after the chips give the
    // even ("space-evenly") distribution; the chips themselves stay their natural size.
    private LinearLayout buildChipRow(List<TextView> chips, int rowMarginV) {
        LinearLayout rowLayout = new LinearLayout(this);
        rowLayout.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = rowMarginV;
        rowLp.bottomMargin = rowMarginV;
        rowLayout.setLayoutParams(rowLp);

        rowLayout.addView(makeSpacer());
        for (TextView chip : chips) {
            chip.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            rowLayout.addView(chip);
            rowLayout.addView(makeSpacer());
        }
        return rowLayout;
    }

    private View makeSpacer() {
        View spacer = new View(this);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return spacer;
    }

    private void setupAlbumCover() {
        ImageView albumCoverImageView = findViewById(R.id.SongView_AlbumCover);

        // Tap: toggle playlist panel with a slight scale-down feedback
        albumCoverImageView.setOnClickListener(v -> {
            v.animate().scaleX(0.98f).scaleY(0.98f).setDuration(80)
                    .withEndAction(() -> {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(80).start();
                        togglePlaylistPanel();
                    }).start();
        });

        // Long-press: play song
        albumCoverImageView.setOnLongClickListener(v -> {
            playSong();
            return true;
        });
    }

    private void setupPlaylistPanel() {
        ImageView manageButton = findViewById(R.id.playlist_panel_manage);
        manageButton.setOnClickListener(v -> openManagePlaylistsSheet());
    }

    private void openManagePlaylistsSheet() {
        ManagePlaylistsSheet sheet = ManagePlaylistsSheet.newInstance(selectedSong.getId(), allVariantUris);
        sheet.setOnChangesSavedListener(this::populatePlaylistPanel);
        sheet.show(getSupportFragmentManager(), "manage_playlists");
    }

    private void populatePlaylistPanel() {
        final int generation = ++playlistPanelGeneration;
        final List<String> uris = new ArrayList<>(allVariantUris);
        final String songId = selectedSong.getId();
        DatabaseHelper dbHelper = DatabaseHelper.getInstance(getApplicationContext());
        AppExecutors.io().execute(() -> {
            List<DatabaseHelper.PlaylistLink> playlists = uris.size() > 1
                    ? dbHelper.getPlaylistsForUris(uris)
                    : dbHelper.getPlaylistsForSong(songId);
            postIfAlive(() -> {
                // A newer refresh superseded this one; drop the stale result.
                if (generation != playlistPanelGeneration) return;
                renderPlaylistPanel(playlists);
            });
        });
    }

    private void renderPlaylistPanel(List<DatabaseHelper.PlaylistLink> playlists) {
        LinearLayout iconsContainer = findViewById(R.id.playlist_panel_icons);
        TextView emptyLabel = findViewById(R.id.playlist_panel_empty);
        View scrollView = findViewById(R.id.playlist_panel_scroll);

        iconsContainer.removeAllViews();

        if (playlists.isEmpty()) {
            emptyLabel.setVisibility(View.VISIBLE);
            scrollView.setVisibility(View.GONE);
        } else {
            emptyLabel.setVisibility(View.GONE);
            scrollView.setVisibility(View.VISIBLE);

            int iconSize = dpToPx(40);
            int iconMargin = dpToPx(4);

            for (DatabaseHelper.PlaylistLink link : playlists) {
                ImageView icon = new ImageView(this);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(iconSize, iconSize);
                params.setMargins(iconMargin, iconMargin, iconMargin, iconMargin);
                icon.setLayoutParams(params);
                icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
                icon.setClipToOutline(true);
                icon.setBackgroundResource(R.drawable.rounded_md);

                float alpha = link.isActive() ? 1.0f : 0.4f;
                icon.setAlpha(alpha);

                Glide.with(this)
                        .load(link.imageUrl)
                        .placeholder(R.drawable.playlist_placeholder)
                        .error(R.drawable.playlist_placeholder)
                        .transition(DrawableTransitionOptions.withCrossFade())
                        .into(icon);

                icon.setOnClickListener(v -> openPlaylist(link.playlistId));

                // Hold → show tooltip with playlist name (and removal date if removed)
                icon.setOnLongClickListener(v -> {
                    String tooltip = link.name;
                    if (!link.isActive() && link.removedAt != null) {
                        tooltip += "\nRemoved " + formatRemovedAt(link.removedAt);
                    }
                    showMessage(tooltip);
                    return true;
                });

                iconsContainer.addView(icon);
            }
        }
    }

    private void openPlaylist(String playlistId) {
        DatabaseHelper db = DatabaseHelper.getInstance(getApplicationContext());
        AppExecutors.io().execute(() -> {
            PlaylistModel playlist = db.getPlaylistById(playlistId);
            if (playlist == null) return;
            postIfAlive(() -> {
                SelectedPlaylistHolder.getInstance()
                        .setSelectedPlaylist(playlist);
                startActivity(new android.content.Intent(this, PlaylistView.class));
            });
        });
    }

    private void togglePlaylistPanel() {
        LinearLayout panel = findViewById(R.id.playlist_panel);
        View albumCoverImg = findViewById(R.id.SongView_AlbumCover);
        View albumCard = (View) albumCoverImg.getParent(); // CardView wrapping the ImageView
        int panelWidthPx = dpToPx(PANEL_WIDTH_DP);

        Runnable doToggle = () -> {
            // shownX: panel's right edge flush with cover's left edge within the FrameLayout
            int shownX = albumCard.getLeft() - panelWidthPx;

            if (playlistPanelVisible) {
                panel.animate()
                        .translationX(-panelWidthPx)
                        .alpha(0f)
                        .setDuration(220)
                        .withEndAction(() -> panel.setVisibility(View.INVISIBLE))
                        .start();
                playlistPanelVisible = false;
            } else {
                panel.setVisibility(View.VISIBLE);
                panel.setAlpha(0f);
                panel.setTranslationX(-panelWidthPx);
                panel.animate()
                        .translationX(shownX)
                        .alpha(1f)
                        .setDuration(220)
                        .start();
                playlistPanelVisible = true;
            }
        };

        if (albumCard.getWidth() == 0) {
            albumCard.post(doToggle);
        } else {
            doToggle.run();
        }
    }

    private void showNewSongPill() {
        View pillShimmer = findViewById(R.id.new_song_pill_shimmer);
        if (pillShimmer == null) return;
        pillShimmer.setVisibility(View.VISIBLE);
        pillShimmer.setScaleX(0f);
        pillShimmer.setScaleY(0f);
        pillShimmer.animate().scaleX(1f).scaleY(1f)
                .setDuration(350)
                .setInterpolator(new android.view.animation.OvershootInterpolator())
                .start();
    }

    private void styleNewSongPill(int startColor, int endColor) {
        TextView pill = findViewById(R.id.new_song_pill);
        View pillShimmer = findViewById(R.id.new_song_pill_shimmer);
        if (pill == null || pillShimmer == null || pillShimmer.getVisibility() != View.VISIBLE) return;

        // Inverted album colours so the pill pops against the cover it sits on
        int invertedStart = invertColor(startColor);
        int invertedEnd = invertColor(endColor);

        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{invertedStart, invertedEnd});
        bg.setCornerRadius(dpToPx(50));
        bg.setStroke(dpToPx(1), Color.argb(80, 255, 255, 255));
        pill.setBackground(bg);

        int midColor = androidx.core.graphics.ColorUtils.blendARGB(invertedStart, invertedEnd, 0.5f);
        pill.setTextColor(SnippetTheme.contrastColor(midColor));
    }

    private static int invertColor(int color) {
        return Color.rgb(255 - Color.red(color), 255 - Color.green(color), 255 - Color.blue(color));
    }

    private void setupDynamicBackground() {
        ColorExtractor.extractColors(this, selectedSong.getAlbumCoverUrl(), new ColorExtractor.ColorExtractionCallback() {
            @Override
            public void onColorExtracted(int dominantColor, int vibrantColor) {
                if (isDestroyed() || isFinishing()) return;
                styleNewSongPill(vibrantColor, dominantColor);
                applyGradientBackground(ColorExtractor.pickBackgroundColor(dominantColor, vibrantColor));
                applyTabTheme(SnippetTheme.from(vibrantColor, dominantColor));
            }

            @Override
            public void onError() {
                if (isDestroyed() || isFinishing()) return;
                applyGradientBackground(Color.parseColor("#424242"));
                applyTabTheme(SnippetTheme.fallback());
            }
        });
    }

    private void applyGradientBackground(int dominantColor) {
        View mainLayout = findViewById(R.id.main);
        if (mainLayout != null) {
            GradientDrawable gradient = new GradientDrawable(
                    GradientDrawable.Orientation.TR_BL,
                    new int[]{dominantColor, Color.BLACK}
            );
            mainLayout.setBackground(gradient);
        }
    }

    /**
     * Tint the Details/Notes/Snippets tab pills to match the album theme:
     * the selected tab uses the vibrant accent, the rest a translucent dark
     * fill, with text colours chosen for contrast against each.
     */
    private void applyTabTheme(SnippetTheme theme) {
        if (tabLayout == null) return;

        int selectedFill = theme.playButton;
        int unselectedFill = theme.rowBackground;

        tabSelectedTextColor = SnippetTheme.contrastColor(selectedFill);
        tabUnselectedTextColor = theme.primaryText;

        for (int i = 0; i < tabLayout.getTabCount(); i++) {
            TabLayout.Tab tab = tabLayout.getTabAt(i);
            if (tab == null || tab.getCustomView() == null) continue;
            View custom = tab.getCustomView();

            android.graphics.drawable.StateListDrawable bg = new android.graphics.drawable.StateListDrawable();
            bg.addState(new int[]{android.R.attr.state_selected}, pill(selectedFill));
            bg.addState(new int[]{}, pill(unselectedFill));
            custom.setBackground(bg);

            TextView title = custom.findViewById(R.id.tab_title);
            title.setTextColor(tab.isSelected() ? tabSelectedTextColor : tabUnselectedTextColor);
        }
    }

    private GradientDrawable pill(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dpToPx(8));
        return d;
    }

    private void setupTabs() {
        tabLayout = findViewById(R.id.tab_layout);
        viewPager = findViewById(R.id.view_pager);

        ViewCompat.setNestedScrollingEnabled(viewPager, true);

        tabLayout.setBackgroundColor(Color.TRANSPARENT);
        tabLayout.setTabRippleColor(null);
        tabLayout.setPadding(16, 8, 16, 8);

        String[] tabTitles = {"Details", "Notes", "Snippets"};
        for (int i = 0; i < tabTitles.length; i++) {
            TabLayout.Tab tab = tabLayout.newTab();
            @SuppressLint("InflateParams") View customView = LayoutInflater.from(this).inflate(R.layout.custom_tab, null, false);

            TextView tabTitleView = customView.findViewById(R.id.tab_title);
            TextView tabBadgeView = customView.findViewById(R.id.tab_badge);

            tabTitleView.setText(tabTitles[i]);
            tabTitleView.setTextColor(i == 0 ? Color.BLACK : Color.WHITE);

            // "Details" has no count badge, so trim its horizontal padding a little
            // to keep its pill width visually in line with the badged tabs.
            if (i == 0) {
                int padH = (int) (8 * getResources().getDisplayMetrics().density);
                customView.setPadding(padH, customView.getPaddingTop(),
                        padH, customView.getPaddingBottom());
            }

            // Counts arrive with the background song load.
            tabBadgeView.setVisibility(View.GONE);

            tab.setCustomView(customView);
            tabLayout.addTab(tab);

            // tabMode="auto": each tab cell sizes to its own content (text + badge)
            // so "Snippets" shows at full size and never clips. The cells are laid
            // out left-to-right and centred as a group (tabGravity="center").
            View tabView = (View) customView.getParent();
            if (tabView != null && tabView.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) tabView.getLayoutParams();
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                lp.weight = 0f;
                tabView.setLayoutParams(lp);
            }
        }

        tabLayout.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                viewPager.setCurrentItem(tab.getPosition());
                View customView = tab.getCustomView();
                if (customView != null) {
                    customView.findViewById(R.id.tab_title).performClick();
                    ((TextView) customView.findViewById(R.id.tab_title)).setTextColor(tabSelectedTextColor);
                }
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
                View customView = tab.getCustomView();
                if (customView != null) {
                    ((TextView) customView.findViewById(R.id.tab_title)).setTextColor(tabUnselectedTextColor);
                }
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {}
        });

        viewPager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                tabLayout.selectTab(tabLayout.getTabAt(position));
            }
        });

    }

    /** (Re)attaches the tab pages for the current song and variants, keeping the selected tab. */
    private void bindTabAdapter(boolean isLoading) {
        int currentTab = tabAdapter != null ? viewPager.getCurrentItem() : 0;
        tabAdapter = new SongTabAdapter(this, selectedSong, isLoading, allVariantUris);
        viewPager.setAdapter(tabAdapter);
        viewPager.setCurrentItem(currentTab, false);
    }

    public void updateTabBadge(int tabIndex, int count) {
        if (tabLayout == null) return;
        TabLayout.Tab tab = tabLayout.getTabAt(tabIndex);
        if (tab == null || tab.getCustomView() == null) return;

        TextView badgeView = tab.getCustomView().findViewById(R.id.tab_badge);
        if (count > 0) {
            badgeView.setVisibility(View.VISIBLE);
            badgeView.setText(String.valueOf(count));
        } else {
            badgeView.setVisibility(View.GONE);
        }
    }

    private void playSong() {
        if (!playbackManager.isConnected()) {
            showMessage("Connecting to Spotify…");
            playbackManager.connectSpotify(this, () -> {
                if (selectedSong != null) {
                    playbackManager.playSong(selectedSong);
                }
            });
        } else if (selectedSong != null) {
            playbackManager.playSong(selectedSong);
        }
    }

    private int dpToPx(int dp) {
        return Math.round(dp * getResources().getDisplayMetrics().density);
    }

    private String formatRemovedAt(String utcTimestamp) {
        try {
            java.text.SimpleDateFormat inFmt = new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
            inFmt.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            java.util.Date date = inFmt.parse(utcTimestamp);
            java.text.SimpleDateFormat outFmt = new java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.US);
            return outFmt.format(date);
        } catch (Exception e) {
            return utcTimestamp;
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (selectedSong != null) {
            outState.putSerializable(STATE_SONG, selectedSong);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // Only when the user leaves: a background destroy is followed by a recreate that
        // restores the song from saved state.
        if (isFinishing()) {
            SelectedSongHolder.getInstance().clearSelectedSong();
        }
    }

    @Override
    public void finish() {
        super.finish();
        // Opened as a sheet from the playback bar: slide back down instead of the shared back slide.
        if (openedFromPlaybackBar) {
            overridePendingTransition(R.anim.no_animation, R.anim.slide_down_out);
        }
    }

}
