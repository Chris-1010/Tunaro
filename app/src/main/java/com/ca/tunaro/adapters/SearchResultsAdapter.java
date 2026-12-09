package com.ca.tunaro.adapters;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Gravity;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.cardview.widget.CardView;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions;
import com.ca.tunaro.R;
import com.ca.tunaro.database.DatabaseHelper;
import com.ca.tunaro.managers.PlaybackManager;
import com.ca.tunaro.models.SongModel;
import com.ca.tunaro.search.PlaylistMembership;
import com.ca.tunaro.search.SearchResult;
import com.ca.tunaro.utils.ImageLoads;
import com.ca.tunaro.utils.PlaylistDots;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.shape.RelativeCornerSize;
import com.google.android.material.shape.ShapeAppearanceModel;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Objects;

/**
 * Home search results. Every update goes through {@link #submit} (DiffUtil), so the
 * list's {@link com.ca.tunaro.utils.SearchItemAnimator} sees precise inserts, moves and
 * removes and the list never re-slides as a whole.
 *
 * <p>Rows look and behave like playlist song rows: marquee title/artist, queue swipe
 * ({@link QueueSwipeGesture}), tap for SongView, notes/snippet indicators, plus a
 * "Last Listened" line and the playlist dots (covers of the playlists the song is or was
 * in, in the order the engine supplies).
 *
 * <p>Below the local rows sits the Spotify (tier 3) section: a dotted divider followed by
 * the Spotify rows, or the "Search Spotify for '…'" footer row while there are none.
 */
public class SearchResultsAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    public interface Listener {
        /** Tap on a result row (open SongView). */
        void onResultClick(SearchResult result, int position);

        /** Tap on a result's album cover: play only that song, nothing queued after it. */
        void onResultCoverClick(SearchResult result);

        /** A queue swipe toggled the result in the queue. */
        void onResultQueueToggled(SearchResult result, boolean added);

        /** Tap on the "Search Spotify for '…'" footer row. */
        void onSpotifyFooterClick();
    }

    private static final int TYPE_RESULT = 0;
    private static final int TYPE_DIVIDER = 1;
    private static final int TYPE_FOOTER = 2;

    /** Alpha of a dot for a past (removed) membership. */
    private static final float PAST_DOT_ALPHA = 0.35f;

    // Partial rebind: refresh the now-playing highlight and queued edge only.
    private static final Object PAYLOAD_PLAYBACK = new Object();

    /** One list entry: a result row, the Spotify divider, or the Spotify footer. */
    static final class Item {
        final int type;
        final SearchResult result;
        final String footerQuery;
        final boolean footerLoading;

        private Item(int type, SearchResult result, String footerQuery, boolean footerLoading) {
            this.type = type;
            this.result = result;
            this.footerQuery = footerQuery;
            this.footerLoading = footerLoading;
        }

        static Item result(SearchResult r) { return new Item(TYPE_RESULT, r, null, false); }
        static Item divider() { return new Item(TYPE_DIVIDER, null, null, false); }
        static Item footer(String query, boolean loading) { return new Item(TYPE_FOOTER, null, query, loading); }

        /** Identity across submits. A result keeps its key when it moves between sections. */
        String key() {
            switch (type) {
                case TYPE_RESULT: return "r:" + result.getUri();
                case TYPE_DIVIDER: return "divider";
                default: return "footer";
            }
        }

        boolean sameContents(Item other) {
            if (type != other.type) return false;
            if (type == TYPE_RESULT) return SearchResultsAdapter.sameContents(result, other.result);
            return Objects.equals(footerQuery, other.footerQuery) && footerLoading == other.footerLoading;
        }
    }

    private final Listener listener;
    private List<Item> items = Collections.emptyList();
    private boolean hasSpotifyRows;

    public SearchResultsAdapter(Listener listener) {
        this.listener = listener;
    }

    /** True when the list currently shows Spotify (tier 3) rows. */
    public boolean hasSpotifyRows() {
        return hasSpotifyRows;
    }

    /**
     * Cap on rendered local rows. A one-letter query matches most of the library, and
     * DiffUtil between two lists of thousands of rows stalls the main thread for
     * seconds; the ranking already puts the best matches first.
     */
    static final int MAX_LOCAL_ROWS = 100;

    /**
     * Replace the list, dispatching fine-grained changes. Main thread only.
     *
     * @param local       local (tier 1/2) rows
     * @param spotify     tier 3 rows, shown after a dotted divider
     * @param footerQuery query for the "Search Spotify" footer, or null to hide it
     */
    public void submit(List<SearchResult> local, List<SearchResult> spotify,
                       @Nullable String footerQuery, boolean footerLoading) {
        List<Item> fresh = new ArrayList<>();
        if (local != null) {
            int count = Math.min(local.size(), MAX_LOCAL_ROWS);
            for (int i = 0; i < count; i++) fresh.add(Item.result(local.get(i)));
        }
        boolean spotifyRows = spotify != null && !spotify.isEmpty();
        if (spotifyRows) {
            fresh.add(Item.divider());
            for (SearchResult r : spotify) fresh.add(Item.result(r));
        }
        if (footerQuery != null) fresh.add(Item.footer(footerQuery, footerLoading));

        final List<Item> old = items;
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return old.size(); }
            @Override public int getNewListSize() { return fresh.size(); }

            @Override
            public boolean areItemsTheSame(int o, int n) {
                return old.get(o).key().equals(fresh.get(n).key());
            }

            @Override
            public boolean areContentsTheSame(int o, int n) {
                return old.get(o).sameContents(fresh.get(n));
            }
        });
        items = fresh;
        hasSpotifyRows = spotifyRows;
        diff.dispatchUpdatesTo(this);
    }

    /** Re-evaluates the now-playing highlight and queued edges of every row. */
    public void refreshPlaybackState() {
        if (!items.isEmpty()) notifyItemRangeChanged(0, items.size(), PAYLOAD_PLAYBACK);
    }

    /** Whether a row bound to {@code a} would look the same bound to {@code b}. */
    static boolean sameContents(SearchResult a, SearchResult b) {
        return a.getTier() == b.getTier()
                && a.hasNotes() == b.hasNotes()
                && a.hasSnippets() == b.hasSnippets()
                && Objects.equals(a.getLastListenedAt(), b.getLastListenedAt())
                && Objects.equals(a.getMemberships(), b.getMemberships())
                && Objects.equals(a.getSong().getName(), b.getSong().getName())
                && Objects.equals(a.getSong().getArtist(), b.getSong().getArtist())
                && Objects.equals(a.getSong().getAlbumCoverUrl(), b.getSong().getAlbumCoverUrl());
    }

    /** "Last Listened: …" for a listen at {@code epochMs}, or null when never listened. */
    @Nullable
    static String lastListenedLine(@Nullable Long epochMs) {
        if (epochMs == null) return null;
        return "Last Listened: " + DatabaseHelper.getRelativeTimeDescription(new Date(epochMs));
    }

    @Override
    public int getItemViewType(int position) {
        return items.get(position).type;
    }

    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        if (viewType == TYPE_DIVIDER) {
            return new StaticHolder(inflater.inflate(R.layout.search_spotify_divider, parent, false));
        }
        if (viewType == TYPE_FOOTER) {
            return new FooterHolder(inflater.inflate(R.layout.search_spotify_footer, parent, false));
        }
        return new ViewHolder(inflater.inflate(R.layout.search_result_row, parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
        Item item = items.get(position);
        if (holder instanceof ViewHolder) ((ViewHolder) holder).bind(item.result);
        else if (holder instanceof FooterHolder) ((FooterHolder) holder).bind(item);
    }

    @Override
    public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && allPlayback(payloads)) {
            if (holder instanceof ViewHolder) {
                ((ViewHolder) holder).bindPlaybackState(items.get(position).result.getSong());
            }
            return;
        }
        onBindViewHolder(holder, position);
    }

    private static boolean allPlayback(List<Object> payloads) {
        for (Object p : payloads) if (p != PAYLOAD_PLAYBACK) return false;
        return true;
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @Nullable
    private SearchResult resultAt(int position) {
        if (position < 0 || position >= items.size()) return null;
        return items.get(position).result;
    }

    /** Dotted divider before the Spotify rows; nothing to bind. */
    static class StaticHolder extends RecyclerView.ViewHolder {
        StaticHolder(@NonNull View itemView) { super(itemView); }
    }

    /** "Search Spotify for '…' →", with a small progress indicator while the call runs. */
    class FooterHolder extends RecyclerView.ViewHolder {
        private final TextView label;
        private final ProgressBar progress;

        FooterHolder(@NonNull View itemView) {
            super(itemView);
            label = itemView.findViewById(R.id.spotify_footer_label);
            progress = itemView.findViewById(R.id.spotify_footer_progress);
            itemView.setOnClickListener(v -> { if (listener != null) listener.onSpotifyFooterClick(); });
        }

        void bind(Item item) {
            label.setText(itemView.getContext().getString(R.string.search_spotify_footer, item.footerQuery.trim()));
            progress.setVisibility(item.footerLoading ? View.VISIBLE : View.INVISIBLE);
            itemView.setEnabled(!item.footerLoading);
        }
    }

    class ViewHolder extends RecyclerView.ViewHolder {
        private final Context context;
        private final CardView cardView;
        private final ImageView cover;
        private final View coverClip;
        private final View queuedEdge;
        private final View indicatorRow;
        private final ImageView notesIcon;
        private final ImageView snippetsIcon;
        private final TextView title;
        private final TextView artist;
        private final TextView info;
        private final LinearLayout dotsRow;
        private final ShapeableImageView[] dots = new ShapeableImageView[PlaylistDots.MAX_DOTS];
        private final TextView moreDot;
        private final int dotSizePx;
        private final float dotBorderPx;
        private final QueueSwipeGesture swipe;
        private final int rowColor;
        private final int activeRowColor;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            context = itemView.getContext();
            cardView = itemView.findViewById(R.id.cardView);
            cover = itemView.findViewById(R.id.albumCoverView);
            coverClip = itemView.findViewById(R.id.coverClip);
            queuedEdge = itemView.findViewById(R.id.queuedEdge);
            indicatorRow = itemView.findViewById(R.id.indicatorRow);
            notesIcon = itemView.findViewById(R.id.hasNotesIcon);
            snippetsIcon = itemView.findViewById(R.id.hasSnippetsIcon);
            title = itemView.findViewById(R.id.songNameView);
            artist = itemView.findViewById(R.id.artistView);
            info = itemView.findViewById(R.id.contextualInfoView);
            rowColor = ContextCompat.getColor(context, R.color.surface);
            activeRowColor = ContextCompat.getColor(context, R.color.active_surface);
            dotsRow = itemView.findViewById(R.id.playlistDots);
            dotSizePx = context.getResources().getDimensionPixelSize(R.dimen.playlist_dot_size);
            dotBorderPx = context.getResources().getDimension(R.dimen.playlist_dot_border);
            for (int i = 0; i < dots.length; i++) dots[i] = addCoverDot(i > 0);
            moreDot = addMoreDot();

            // Clip overlays (queued edge, swipe overlay) to the cover's rounded corners.
            final float radius = 8 * context.getResources().getDisplayMetrics().density;
            coverClip.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
                }
            });
            coverClip.setClipToOutline(true);

            swipe = QueueSwipeGesture.attach(itemView, cover,
                    itemView.findViewById(R.id.queueSwipeOverlay),
                    itemView.findViewById(R.id.queueSwipeIcon),
                    new QueueSwipeGesture.Host() {
                        @Override
                        public SongModel songAt() {
                            SearchResult r = resultAt(getAdapterPosition());
                            return r != null ? r.getSong() : null;
                        }

                        @Override
                        public void onQueueToggled(SongModel song, boolean added) {
                            SearchResult r = resultAt(getAdapterPosition());
                            if (r != null && listener != null) listener.onResultQueueToggled(r, added);
                        }

                        @Override
                        public void onSwipeSettled() {
                            SongModel song = songAt();
                            showQueuedEdge(song != null && PlaybackManager.getInstance().isInQueue(song));
                        }
                    });

            itemView.setOnClickListener(v -> {
                if (swipe.consumeClick()) return;
                int pos = getAdapterPosition();
                SearchResult r = resultAt(pos);
                if (r != null && listener != null) listener.onResultClick(r, pos);
            });
            cover.setOnClickListener(v -> {
                if (swipe.consumeClick()) return;
                SearchResult r = resultAt(getAdapterPosition());
                if (r != null && listener != null) listener.onResultCoverClick(r);
            });
        }

        void bind(SearchResult result) {
            SongModel song = result.getSong();
            swipe.clearVisuals();

            title.setText(song.getName());
            title.setSelected(true); // marquee
            artist.setText(song.getArtist());
            artist.setSelected(true); // marquee

            Glide.with(context)
                    .load(song.getAlbumCoverUrl())
                    .apply(ImageLoads.thumbnail(context, 60))
                    .placeholder(R.drawable.song_placeholder)
                    .error(R.drawable.song_placeholder)
                    .transition(DrawableTransitionOptions.withCrossFade())
                    .into(cover);

            boolean notes = result.hasNotes();
            boolean snippets = result.hasSnippets();
            notesIcon.setVisibility(notes ? View.VISIBLE : View.GONE);
            snippetsIcon.setVisibility(snippets ? View.VISIBLE : View.GONE);
            indicatorRow.setVisibility(notes || snippets ? View.VISIBLE : View.GONE);

            // Tier 3 rows carry no listen data, so the line stays hidden for them too.
            String line = lastListenedLine(result.getLastListenedAt());
            info.setVisibility(line != null ? View.VISIBLE : View.GONE);
            info.setText(line);

            bindDots(result.getMemberships());
            bindPlaybackState(song);
        }

        private ShapeableImageView addCoverDot(boolean gapBefore) {
            ShapeableImageView dot = new ShapeableImageView(context);
            dot.setLayoutParams(dotParams(gapBefore));
            dot.setScaleType(ImageView.ScaleType.CENTER_CROP);
            dot.setShapeAppearanceModel(ShapeAppearanceModel.builder()
                    .setAllCornerSizes(new RelativeCornerSize(0.5f)).build());
            // Half the stroke falls outside the image; pad so the border is never clipped
            // and every dot keeps the same image size, bordered or not.
            int pad = Math.round(dotBorderPx / 2f);
            dot.setPadding(pad, pad, pad, pad);
            dot.setStrokeColor(ColorStateList.valueOf(
                    ContextCompat.getColor(context, R.color.playlist_dot_archived_border)));
            dot.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            dot.setVisibility(View.GONE);
            dotsRow.addView(dot);
            return dot;
        }

        private TextView addMoreDot() {
            TextView more = new TextView(context);
            more.setLayoutParams(dotParams(true));
            more.setBackgroundResource(R.drawable.playlist_dot_more);
            more.setGravity(Gravity.CENTER);
            more.setIncludeFontPadding(false);
            more.setTextColor(ContextCompat.getColor(context, R.color.black));
            more.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 10);
            more.setVisibility(View.GONE);
            dotsRow.addView(more);
            return more;
        }

        private LinearLayout.LayoutParams dotParams(boolean gapBefore) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dotSizePx, dotSizePx);
            if (gapBefore) {
                lp.setMarginStart(context.getResources().getDimensionPixelSize(R.dimen.playlist_dot_gap));
            }
            return lp;
        }

        // Up to three playlist covers, then "+N". Past memberships are dimmed; archived
        // playlists get a thin dark-grey border; live, non-archived ones have none.
        private void bindDots(List<PlaylistMembership> memberships) {
            int total = memberships != null ? memberships.size() : 0;
            int visible = PlaylistDots.visibleDots(total);
            for (int i = 0; i < dots.length; i++) {
                ShapeableImageView dot = dots[i];
                if (i >= visible) {
                    Glide.with(context).clear(dot);
                    dot.setVisibility(View.GONE);
                    continue;
                }
                PlaylistMembership m = memberships.get(i);
                dot.setVisibility(View.VISIBLE);
                dot.setAlpha(m.isLive() ? 1f : PAST_DOT_ALPHA);
                dot.setStrokeWidth(m.isArchived() ? dotBorderPx : 0f);
                Glide.with(context)
                        .load(PlaylistDots.smallImageUrl(m.getImageUrl()))
                        .apply(ImageLoads.thumbnailPx(dotSizePx))
                        .placeholder(R.drawable.playlist_dot_placeholder)
                        .error(R.drawable.playlist_dot_placeholder)
                        .into(dot);
            }
            String label = PlaylistDots.overflowLabel(total);
            moreDot.setVisibility(label != null ? View.VISIBLE : View.GONE);
            moreDot.setText(label);
            dotsRow.setVisibility(total > 0 ? View.VISIBLE : View.GONE);
        }

        // Now-playing highlight and the queued edge on the album cover.
        void bindPlaybackState(SongModel song) {
            PlaybackManager pm = PlaybackManager.getInstance();
            SongModel current = pm.getCurrentSong();
            boolean playing = current != null && Objects.equals(current.getUri(), song.getUri());
            cardView.setForeground(playing ? ContextCompat.getDrawable(context, R.drawable.song_active_border) : null);
            cardView.setCardBackgroundColor(playing ? activeRowColor : rowColor);
            showQueuedEdge(pm.isInQueue(song));
            queuedEdge.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(context,
                    pm.isQueueDormant() ? R.color.queue_dormant : R.color.active)));
        }

        private void showQueuedEdge(boolean show) {
            queuedEdge.setVisibility(show ? View.VISIBLE : View.GONE);
        }
    }
}
