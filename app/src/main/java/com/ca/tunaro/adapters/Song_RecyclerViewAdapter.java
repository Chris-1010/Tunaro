package com.ca.tunaro.adapters;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.cardview.widget.CardView;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.ca.tunaro.database.DatabaseHelper;
import com.ca.tunaro.R;
import com.ca.tunaro.managers.PlaybackManager;
import com.ca.tunaro.models.SongModel;
import com.ca.tunaro.models.SongRankInfo;
import com.ca.tunaro.interfaces.Song_RecyclerViewInterface;
import com.ca.tunaro.utils.AppExecutors;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.ca.tunaro.utils.ImageLoads;

public class Song_RecyclerViewAdapter extends RecyclerView.Adapter<Song_RecyclerViewAdapter.ViewHolder> {
    private static final String TAG = "SongAdapter";

    // Partial-rebind payloads: each refreshes one aspect of a row without
    // touching the rest (notably without reloading the album cover).
    private static final Object PAYLOAD_CONTEXT = new Object();
    private static final Object PAYLOAD_FLAGS = new Object();
    private static final Object PAYLOAD_PLAYBACK = new Object();

    private final Context context;
    // Row fills: the now-playing row gets the active surface, others the standard surface.
    private final int rowColor;
    private final int activeRowColor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Song_RecyclerViewInterface recyclerViewInterface;
    private ArrayList<SongModel> songModels;
    private final DatabaseHelper dbHelper;

    private int currentSortOption = -1;
    private boolean shouldShowContextualInfo = false;
    // Whether the artist-name row is shown. Hidden on the ArtistView Songs tab
    // (the page already belongs to that artist), so the layout collapses.
    private boolean showArtist = true;
    // When set (ArtistView Songs tab), rows whose URI is in this set show a green "added" tick.
    private java.util.Set<String> addedUris = null;
    private Map<String, Integer> listenCountMap = null;
    private Map<String, Integer> popularityMap = null;
    private Map<String, String> lastListenedMap = null;
    private Map<String, SongRankInfo> rankInfoMap = null;
    // Album page only: track number per song URI, shown by CONTEXT_ALBUM_TRACK.
    private Map<String, Integer> trackNumberMap = null;

    /** Contextual-line mode for the album page: "track · duration · listens". */
    public static final int CONTEXT_ALBUM_TRACK = 9;
    // Song IDs that have notes / snippets, preloaded off the main thread so
    // binding a row never queries the database.
    private Set<String> noteIds = Collections.emptySet();
    private Set<String> snippetIds = Collections.emptySet();
    private int flagsGeneration = 0;

    // Queued-edge colour: green while the queue is live, grey while it is dormant (a
    // non-selected device is playing). Shared with QueueLineDecoration.
    private static final long QUEUE_COLOR_FADE_MS = 300;
    private final int queueActiveColor;
    private final int queueDormantColor;
    private boolean queueDormant;
    private int queueEdgeColor;
    private ValueAnimator queueColorAnimator;
    private RecyclerView attachedRecyclerView;

    public Song_RecyclerViewAdapter(Context context, Song_RecyclerViewInterface recyclerViewInterface, ArrayList<SongModel> songModels) {
        this.context = context;
        this.rowColor = ContextCompat.getColor(context, R.color.surface);
        this.activeRowColor = ContextCompat.getColor(context, R.color.active_surface);
        this.queueActiveColor = ContextCompat.getColor(context, R.color.active);
        this.queueDormantColor = ContextCompat.getColor(context, R.color.queue_dormant);
        this.queueDormant = PlaybackManager.getInstance().isQueueDormant();
        this.queueEdgeColor = queueDormant ? queueDormantColor : queueActiveColor;
        this.recyclerViewInterface = recyclerViewInterface;
        // Own a copy: callers mutate and re-submit their list, which would
        // otherwise leave nothing for updateSongs to diff against.
        this.songModels = new ArrayList<>(songModels);
        this.dbHelper = DatabaseHelper.getInstance(context);
        refreshAnnotationFlags();
    }

    /**
     * Reloads which songs have notes/snippets on the I/O executor, then refreshes
     * the indicator icons of bound rows if anything changed. Call when returning
     * to the list, since a note may have been added or removed meanwhile.
     */
    public void refreshAnnotationFlags() {
        final int generation = ++flagsGeneration;
        AppExecutors.io().execute(() -> {
            Set<String> notes;
            Set<String> snippets;
            try {
                notes = new HashSet<>(dbHelper.getSongIdsWithNotes());
                snippets = new HashSet<>(dbHelper.getSongIdsWithSnippets());
            } catch (RuntimeException e) {
                Log.e(TAG, "Failed to load note/snippet flags", e);
                return;
            }
            mainHandler.post(() -> {
                if (generation != flagsGeneration) return; // A newer load superseded this one.
                boolean changed = !notes.equals(noteIds) || !snippets.equals(snippetIds);
                noteIds = notes;
                snippetIds = snippets;
                if (changed) notifyAllRows(PAYLOAD_FLAGS);
            });
        });
    }

    private void notifyAllRows(Object payload) {
        if (!songModels.isEmpty()) notifyItemRangeChanged(0, songModels.size(), payload);
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(context).inflate(R.layout.song_recycler_view_row, parent, false);
        return new ViewHolder(view, recyclerViewInterface, this);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        SongModel model = songModels.get(position);
        holder.songNameView.setSelected(true); // Enable marquee
        holder.songNameView.setText(model.getName());
        if (showArtist) {
            holder.artistView.setVisibility(View.VISIBLE);
            holder.artistView.setSelected(true); // Enable marquee
            holder.artistView.setText(model.getArtist());
        } else {
            holder.artistView.setVisibility(View.GONE);
        }

        bindPlaybackState(holder, model);

        // Reset any in-progress swipe visuals when the row is (re)bound.
        holder.swipe.clearVisuals();

        // Load image using Glide
        Glide.with(context)
                .load(model.getAlbumCoverUrl())
                .apply(ImageLoads.thumbnail(context, 60))
                .placeholder(R.drawable.song_placeholder)
                .error(R.drawable.song_placeholder)
                .transition(DrawableTransitionOptions.withCrossFade())
                .into(holder.imageCoverView);

        bindFlags(holder, model);
        bindContextualInfo(holder, model);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position);
            return;
        }
        SongModel model = songModels.get(position);
        for (Object payload : payloads) {
            if (payload == PAYLOAD_PLAYBACK) bindPlaybackState(holder, model);
            else if (payload == PAYLOAD_FLAGS) bindFlags(holder, model);
            else if (payload == PAYLOAD_CONTEXT) bindContextualInfo(holder, model);
            else {
                onBindViewHolder(holder, position);
                return;
            }
        }
    }

    // Now-playing highlight and the lime queued edge on the album cover.
    private void bindPlaybackState(ViewHolder holder, SongModel model) {
        PlaybackManager pm = PlaybackManager.getInstance();
        SongModel currentSong = pm.getCurrentSong();
        boolean isPlaying = currentSong != null && currentSong.getUri().equals(model.getUri());
        holder.cardView.setForeground(isPlaying
                ? context.getDrawable(R.drawable.song_active_border)
                : null);
        holder.cardView.setCardBackgroundColor(isPlaying ? activeRowColor : rowColor);
        holder.showQueuedEdge(pm.isInQueue(model));
        holder.setQueuedEdgeColor(queueEdgeColor);
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);
        attachedRecyclerView = recyclerView;
    }

    @Override
    public void onDetachedFromRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onDetachedFromRecyclerView(recyclerView);
        if (queueColorAnimator != null) queueColorAnimator.cancel();
        // A fade cut short would otherwise leave a mid-fade colour until the next flip.
        queueEdgeColor = queueDormant ? queueDormantColor : queueActiveColor;
        if (attachedRecyclerView == recyclerView) attachedRecyclerView = null;
    }

    /** Current queued-edge colour (mid-fade while the dormancy flips). */
    public int getQueueEdgeColor() {
        return queueEdgeColor;
    }

    /**
     * Switches the queued edges and connecting line between green (live queue) and
     * grey (dormant queue) with a short cross-fade. Rows bound later take whatever
     * colour is current. Safe to call from any thread.
     */
    public void setQueueDormant(boolean dormant) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> setQueueDormant(dormant));
            return;
        }
        if (dormant == queueDormant) return;
        queueDormant = dormant;
        int target = dormant ? queueDormantColor : queueActiveColor;
        if (queueColorAnimator != null) queueColorAnimator.cancel();
        if (attachedRecyclerView == null || !attachedRecyclerView.isAttachedToWindow()) {
            queueEdgeColor = target;
            return;
        }
        queueColorAnimator = ValueAnimator.ofArgb(queueEdgeColor, target);
        queueColorAnimator.setDuration(QUEUE_COLOR_FADE_MS);
        queueColorAnimator.addUpdateListener(a -> {
            queueEdgeColor = (int) a.getAnimatedValue();
            applyQueueEdgeColorToVisibleRows();
        });
        queueColorAnimator.start();
    }

    private void applyQueueEdgeColorToVisibleRows() {
        RecyclerView rv = attachedRecyclerView;
        if (rv == null) return;
        for (int i = 0; i < rv.getChildCount(); i++) {
            RecyclerView.ViewHolder vh = rv.getChildViewHolder(rv.getChildAt(i));
            if (vh instanceof ViewHolder) ((ViewHolder) vh).setQueuedEdgeColor(queueEdgeColor);
        }
        // The connecting line reads the same colour on its next draw.
        rv.invalidate();
    }

    // "Added" tick plus the has-notes / has-snippets icons, all from preloaded sets.
    private void bindFlags(ViewHolder holder, SongModel model) {
        boolean added = addedUris != null && addedUris.contains(model.getId());
        holder.addedIcon.setVisibility(added ? View.VISIBLE : View.GONE);
        holder.hasNotesIcon.setVisibility(noteIds.contains(model.getId()) ? View.VISIBLE : View.GONE);
        holder.hasSnippetsIcon.setVisibility(snippetIds.contains(model.getId()) ? View.VISIBLE : View.GONE);
    }

    private void bindContextualInfo(ViewHolder holder, SongModel model) {
        // Handle contextual information display
        if (shouldShowContextualInfo) {
            holder.contextualInfoView.setVisibility(View.VISIBLE);

            switch (currentSortOption) {
                case 0: // Date Added
                    if (model.getDateAddedToPlaylist() != null) {
                        String dateAdded = formatDateForDisplay(model.getDateAddedToPlaylist());
                        holder.contextualInfoView.setText("Added: " + dateAdded);
                    } else {
                        holder.contextualInfoView.setText("Added: Unknown");
                    }
                    break;

                case 1: // Last Listened
                    if (lastListenedMap == null) {
                        // Timestamps are still loading; leave the line blank meanwhile.
                        holder.contextualInfoView.setText("");
                        break;
                    }
                    String lastListened = lastListenedMap.get(model.getId());
                    if (lastListened != null) {
                        String formattedTime = DatabaseHelper.getRelativeTimeDescription(lastListened);
                        holder.contextualInfoView.setText("Last listened: " + formattedTime);
                    } else {
                        holder.contextualInfoView.setText("Never listened");
                    }
                    break;

                case 3: // Length/Duration
                    holder.contextualInfoView.setText("Duration: " + model.getDurationString());
                    break;

                case 5: // Popularity
                    int popularity = popularityMap != null
                            ? popularityMap.getOrDefault(model.getId(), model.getPopularity())
                            : model.getPopularity();
                    holder.contextualInfoView.setText("Popularity: " + popularity + "/100");
                    break;

                case 6: // Listen Count
                    int listenCount = 0;
                    if (listenCountMap != null) {
                        listenCount = listenCountMap.getOrDefault(model.getId(), 0);
                    }
                    String listenText = listenCount == 1 ? "1 listen" : listenCount + " listens";
                    holder.contextualInfoView.setText(listenText);
                    break;

                case 7: // Release Date
                    String releaseDate = model.getReleaseDate();
                    String formattedReleaseDate = formatReleaseDateForDisplay(releaseDate);
                    holder.contextualInfoView.setText("Released: " + formattedReleaseDate);
                    break;

                case CONTEXT_ALBUM_TRACK: {
                    Integer trackNumber = trackNumberMap != null ? trackNumberMap.get(model.getId()) : null;
                    int listens = listenCountMap != null ? listenCountMap.getOrDefault(model.getId(), 0) : 0;
                    holder.contextualInfoView.setText(com.ca.tunaro.utils.AlbumFormat.trackLine(
                            trackNumber != null ? trackNumber : 0,
                            com.ca.tunaro.utils.AlbumFormat.clockDuration(model.getDuration()), listens));
                    break;
                }

                case 8: // Rank (Elo)
                    SongRankInfo rankInfo = rankInfoMap != null ? rankInfoMap.get(model.getId()) : null;
                    if (rankInfo != null) {
                        // Rating shown as a signed offset from the 1500 seed.
                        long offset = Math.round(rankInfo.rating) - 1500;
                        String sign = offset >= 0 ? "+" : "";
                        holder.contextualInfoView.setText(
                                "#" + rankInfo.rank + " (" + sign + offset + ")");
                    } else {
                        holder.contextualInfoView.setText("Unranked");
                    }
                    break;
            }
        } else {
            holder.contextualInfoView.setVisibility(View.GONE);
        }
    }

    @Override
    public int getItemCount() {
        return getSongModels().size();
    }

    public static class ViewHolder extends RecyclerView.ViewHolder {
        CardView cardView;
        ImageView imageCoverView;
        View coverClip;
        View queuedEdge;
        View queueSwipeOverlay;
        ImageView queueSwipeIcon;
        ImageView addedIcon;
        ImageView hasNotesIcon;
        ImageView hasSnippetsIcon;
        TextView songNameView, artistView;
        TextView contextualInfoView;
        final Song_RecyclerViewAdapter adapter;
        // Queue swipe; its click guard swallows the click that trails a swipe.
        final QueueSwipeGesture swipe;

        public ViewHolder(@NonNull View itemView, Song_RecyclerViewInterface recyclerViewInterface,
                          Song_RecyclerViewAdapter adapter) {
            super(itemView);
            this.adapter = adapter;
            cardView = itemView.findViewById(R.id.cardView);
            songNameView = itemView.findViewById(R.id.songNameView);
            artistView = itemView.findViewById(R.id.artistView);
            imageCoverView = itemView.findViewById(R.id.albumCoverView);
            coverClip = itemView.findViewById(R.id.coverClip);
            queuedEdge = itemView.findViewById(R.id.queuedEdge);
            queueSwipeOverlay = itemView.findViewById(R.id.queueSwipeOverlay);
            queueSwipeIcon = itemView.findViewById(R.id.queueSwipeIcon);
            addedIcon = itemView.findViewById(R.id.addedIcon);
            hasNotesIcon = itemView.findViewById(R.id.hasNotesIcon);
            hasSnippetsIcon = itemView.findViewById(R.id.hasSnippetsIcon);
            contextualInfoView = itemView.findViewById(R.id.contextualInfoView);

            // Clip overlays (lime edge, swipe overlay) to the cover's rounded
            // corners so nothing can draw outside the album art's bounds.
            final float radius = 8 * coverClip.getResources().getDisplayMetrics().density;
            coverClip.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
                }
            });
            coverClip.setClipToOutline(true);

            swipe = QueueSwipeGesture.attach(itemView, imageCoverView, queueSwipeOverlay, queueSwipeIcon,
                    new QueueSwipeGesture.Host() {
                        @Override public SongModel songAt() { return ViewHolder.this.songAt(); }
                        @Override public void onQueueToggled(SongModel song, boolean added) { notifyQueueChange(added); }
                        @Override public void onSwipeSettled() {
                            SongModel song = songAt();
                            showQueuedEdge(song != null && PlaybackManager.getInstance().isInQueue(song));
                        }
                    });

            // Open SongView on click
            itemView.setOnClickListener(view -> {
                if (swipe.consumeClick()) return;
                if (recyclerViewInterface != null) {
                    int position = getAdapterPosition();

                    if (position != RecyclerView.NO_POSITION) {
                        recyclerViewInterface.onItemClick(position, itemView);
                    }
                }
            });

            // Tap on album cover — start queue from this position
            imageCoverView.setOnClickListener(view -> {
                if (swipe.consumeClick()) return;
                if (recyclerViewInterface != null) {
                    int position = getAdapterPosition();
                    if (position != RecyclerView.NO_POSITION) {
                        recyclerViewInterface.onAlbumCoverClick(position);
                    }
                }
            });

            // Long press on album cover — play individually (no queue). Any host that
            // implements the interface handles it; the default is a no-op.
            imageCoverView.setOnLongClickListener(view -> {
                if (recyclerViewInterface != null) {
                    int position = getAdapterPosition();
                    if (position != RecyclerView.NO_POSITION) {
                        recyclerViewInterface.onAlbumCoverLongClick(position);
                        return true;
                    }
                }
                return false;
            });
        }

        private void showQueuedEdge(boolean show) {
            queuedEdge.setVisibility(show ? View.VISIBLE : View.GONE);
        }

        private void setQueuedEdgeColor(int color) {
            queuedEdge.setBackgroundTintList(ColorStateList.valueOf(color));
        }

        private SongModel songAt() {
            int pos = getAdapterPosition();
            if (adapter == null || pos == RecyclerView.NO_POSITION) return null;
            ArrayList<SongModel> songs = adapter.getSongs();
            return pos < songs.size() ? songs.get(pos) : null;
        }

        private void notifyQueueChange(boolean added) {
            if (adapter != null) adapter.onQueueChanged(getAdapterPosition(), added);
        }

    }

    /**
     * Replaces the list, dispatching a URI-keyed diff so unchanged rows keep
     * their views (and their loaded covers) instead of all rebinding. The list
     * is copied, so callers may keep mutating their own instance.
     */
    public void updateSongs(List<SongModel> newSongs) {
        ArrayList<SongModel> next = new ArrayList<>(newSongs);
        ArrayList<SongModel> previous = this.songModels;
        this.songModels = next;
        if (previous.isEmpty()) {
            if (!next.isEmpty()) notifyItemRangeInserted(0, next.size());
            return;
        }
        if (!SongListDiff.shouldDiff(previous.size(), next.size())) {
            notifyDataSetChanged();
            return;
        }
        DiffUtil.calculateDiff(new SongListDiff(previous, next),
                        SongListDiff.shouldDetectMoves(previous.size(), next.size()))
                .dispatchUpdatesTo(this);
    }

    private ArrayList<SongModel> getSongModels() {
        return this.songModels;
    }

    public ArrayList<SongModel> getSongs() {
        return getSongModels();
    }

    public Context getContext() {
        return context;
    }

    /**
     * Re-evaluates the now-playing highlight and queued edge of every row after a
     * track change or new queue. Queue membership can shift across arbitrary rows,
     * so all rows are flagged, but only via a lightweight payload: just the bound
     * rows rebind, and only their playback indicators (no cover reload).
     */
    public void refreshPlaybackState() {
        notifyAllRows(PAYLOAD_PLAYBACK);
    }

    // Refresh the playback indicators of only the rows matching the given URIs
    // (every occurrence, since a playlist can hold the same song twice).
    public void refreshRowsForUris(String... uris) {
        for (String uri : uris) {
            if (uri == null) continue;
            for (int i = 0; i < songModels.size(); i++) {
                if (uri.equals(songModels.get(i).getUri())) {
                    notifyItemChanged(i, PAYLOAD_PLAYBACK);
                }
            }
        }
    }

    // Notified after a swipe toggles a song in the queue.
    public interface OnQueueChangeListener {
        void onQueueChanged(int position, boolean added);
    }

    private OnQueueChangeListener queueChangeListener;

    public void setOnQueueChangeListener(OnQueueChangeListener listener) {
        this.queueChangeListener = listener;
    }

    void onQueueChanged(int position, boolean added) {
        if (queueChangeListener != null) queueChangeListener.onQueueChanged(position, added);
    }

    public void updateSortContext(int sortOption) {
        this.currentSortOption = sortOption;
        // Show contextual info for Date Added (0), Last Listened (1), Length (3), Popularity (5), Listen Count (6), Release Date (7), and Rank (8)
        this.shouldShowContextualInfo = (sortOption == 0 || sortOption == 1 || sortOption == 3 || sortOption == 5 || sortOption == 6 || sortOption == 7 || sortOption == 8
                || sortOption == CONTEXT_ALBUM_TRACK);
        notifyAllRows(PAYLOAD_CONTEXT);
    }

    // Hide the artist-name row (ArtistView Songs tab). Default true elsewhere.
    public void setShowArtist(boolean showArtist) {
        if (this.showArtist == showArtist) return;
        this.showArtist = showArtist;
        if (!songModels.isEmpty()) notifyItemRangeChanged(0, songModels.size());
    }

    // Marks which songs are locally added (their URI shows a green tick). Pass null to disable.
    public void setAddedUris(java.util.Set<String> addedUris) {
        this.addedUris = addedUris;
        notifyAllRows(PAYLOAD_FLAGS);
    }

    public void updateListenCounts(Map<String, Integer> listenCountMap) {
        this.listenCountMap = listenCountMap;
        notifyAllRows(PAYLOAD_CONTEXT);
    }

    public void updatePopularityMap(Map<String, Integer> popularityMap) {
        this.popularityMap = popularityMap;
        notifyAllRows(PAYLOAD_CONTEXT);
    }

    public void updateLastListenedMap(Map<String, String> lastListenedMap) {
        this.lastListenedMap = lastListenedMap;
        notifyAllRows(PAYLOAD_CONTEXT);
    }

    public void updateTrackNumbers(Map<String, Integer> trackNumberMap) {
        this.trackNumberMap = trackNumberMap;
        notifyAllRows(PAYLOAD_CONTEXT);
    }

    public void updateRankInfoMap(Map<String, SongRankInfo> rankInfoMap) {
        this.rankInfoMap = rankInfoMap;
        notifyAllRows(PAYLOAD_CONTEXT);
    }

    private String formatDateForDisplay(Date date) {
        java.text.SimpleDateFormat formatter = new java.text.SimpleDateFormat("MMM dd, yyyy", java.util.Locale.getDefault());
        return formatter.format(date);
    }

    private String formatReleaseDateForDisplay(String releaseDate) {
        if (releaseDate == null || releaseDate.isEmpty()) {
            return "Unknown";
        }

        try {
            // Parse the date string (Spotify format: "YYYY-MM-DD", "YYYY-MM", or "YYYY")
            String[] parts = releaseDate.split("-");

            if (parts.length == 1) {
                // Only year available
                return parts[0];
            } else if (parts.length == 2) {
                // Year and month available
                int month = Integer.parseInt(parts[1]);
                String[] monthNames = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};
                return monthNames[month - 1] + " " + parts[0];
            } else if (parts.length == 3) {
                // Full date available
                int day = Integer.parseInt(parts[2]);
                int month = Integer.parseInt(parts[1]);
                String year = parts[0];
                String[] monthNames = {"Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};

                // If January 1st, show only year
                if (month == 1 && day == 1) {
                    return year;
                }
                // If 1st of any month, show month and year only
                else if (day == 1) {
                    return monthNames[month - 1] + " " + year;
                }
                // Otherwise show full date
                else {
                    return day + " " + monthNames[month - 1] + " " + year;
                }
            }
        } catch (Exception e) {
            // If parsing fails, return the original string
            return releaseDate;
        }

        return releaseDate;
    }
}