package com.ca.tunaro.adapters;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.ca.tunaro.R;
import com.ca.tunaro.search.SearchResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Home search results. Every update goes through {@link #submit} (DiffUtil), so the
 * list's {@link com.ca.tunaro.utils.SearchItemAnimator} sees precise inserts, moves and
 * removes and the list never re-slides as a whole.
 *
 * <p>Rows are a minimal title/artist placeholder for now; the full row (cover, info line,
 * indicators, playlist dots, gestures) belongs in {@link ViewHolder#bind} and
 * {@code search_result_row.xml}.
 */
public class SearchResultsAdapter extends RecyclerView.Adapter<SearchResultsAdapter.ViewHolder> {

    public interface Listener {
        /** Tap on a result row. */
        void onResultClick(SearchResult result, int position);
    }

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

    /** Whether a row bound to {@code a} would look the same bound to {@code b}. */
    static boolean sameContents(SearchResult a, SearchResult b) {
        return a.getTier() == b.getTier()
                && a.hasNotes() == b.hasNotes()
                && a.hasSnippets() == b.hasSnippets()
                && Objects.equals(a.getLastListenedAt(), b.getLastListenedAt())
                && Objects.equals(a.getMemberships(), b.getMemberships())
                && Objects.equals(a.getSong().getName(), b.getSong().getName())
                && Objects.equals(a.getSong().getPrimaryArtist(), b.getSong().getPrimaryArtist());
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.search_result_row, parent, false);
        ViewHolder holder = new ViewHolder(view);
        view.setOnClickListener(v -> {
            int pos = holder.getAdapterPosition();
            if (pos != RecyclerView.NO_POSITION && listener != null) listener.onResultClick(items.get(pos), pos);
        });
        return holder;
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        holder.bind(items.get(position));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class ViewHolder extends RecyclerView.ViewHolder {
        private final TextView title;
        private final TextView artist;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            title = itemView.findViewById(R.id.search_result_title);
            artist = itemView.findViewById(R.id.search_result_artist);
        }

        void bind(SearchResult result) {
            title.setText(result.getSong().getName());
            artist.setText(result.getSong().getPrimaryArtist());
        }
    }
}
