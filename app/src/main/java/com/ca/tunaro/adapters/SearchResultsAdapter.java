package com.ca.tunaro.adapters;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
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
import com.ca.tunaro.search.SearchResult;
import com.ca.tunaro.utils.ImageLoads;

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
 * "Last Listened" line.
 */
public class SearchResultsAdapter extends RecyclerView.Adapter<SearchResultsAdapter.ViewHolder> {

    public interface Listener {
        /** Tap on a result row (open SongView). */
        void onResultClick(SearchResult result, int position);

        /** Tap on a result's album cover: play only that song, nothing queued after it. */
        void onResultCoverClick(SearchResult result);

        /** A queue swipe toggled the result in the queue. */
        void onResultQueueToggled(SearchResult result, boolean added);
    }

    // Partial rebind: refresh the now-playing highlight and queued edge only.
    private static final Object PAYLOAD_PLAYBACK = new Object();

    private final Listener listener;
    private List<SearchResult> items = Collections.emptyList();

    public SearchResultsAdapter(Listener listener) {
        this.listener = listener;
    }

    public List<SearchResult> getItems() {
        return items;
    }

    /** Replace the list, dispatching fine-grained changes. Main thread only. */
    public void submit(List<SearchResult> next) {
        final List<SearchResult> old = items;
        final List<SearchResult> fresh = next != null ? new ArrayList<>(next) : Collections.emptyList();
        DiffUtil.DiffResult diff = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override public int getOldListSize() { return old.size(); }
            @Override public int getNewListSize() { return fresh.size(); }

            @Override
            public boolean areItemsTheSame(int o, int n) {
                return Objects.equals(old.get(o).getUri(), fresh.get(n).getUri());
            }

            @Override
            public boolean areContentsTheSame(int o, int n) {
                return sameContents(old.get(o), fresh.get(n));
            }
        });
        items = fresh;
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

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.search_result_row, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position, @NonNull List<Object> payloads) {
        if (!payloads.isEmpty() && allPlayback(payloads)) {
            holder.bindPlaybackState(items.get(position).getSong());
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
        return position >= 0 && position < items.size() ? items.get(position) : null;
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

            bindPlaybackState(song);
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
