package com.ca.tunaro.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * What the Spotify (tier 3) section of the results list shows for the current query: the
 * "Search Spotify for '…'" footer (with its progress indicator while a call is in flight)
 * or the delivered rows. Fed by the {@link SpotifySearchController.Listener} callbacks;
 * callbacks for a query other than the current one are ignored. Main thread only.
 */
public final class SpotifySection {

    private String query = "";
    private boolean anyChipActive;
    private boolean loading;
    private boolean delivered;
    private List<SearchResult> rows = Collections.emptyList();

    /** The query or chips changed; call before handing the query to the controller. */
    public void onQueryChanged(String query, boolean anyChipActive) {
        this.query = query != null ? query : "";
        this.anyChipActive = anyChipActive;
    }

    public void onLoading(String forQuery) {
        if (!isCurrent(forQuery)) return;
        loading = true;
        delivered = false;
        rows = Collections.emptyList();
    }

    public void onResults(String forQuery, List<SearchResult> results) {
        if (!isCurrent(forQuery)) return;
        loading = false;
        delivered = true;
        rows = results != null ? new ArrayList<>(results) : Collections.emptyList();
    }

    public void onCleared(String forQuery) {
        if (!isCurrent(forQuery)) return;
        clearRows();
    }

    public void onFailed(String forQuery) {
        if (!isCurrent(forQuery)) return;
        clearRows();
    }

    /** Back to nothing shown (leaving search). */
    public void reset() {
        query = "";
        anyChipActive = false;
        clearRows();
    }

    /** Tier 3 rows to show below the divider; empty when none. */
    public List<SearchResult> getRows() {
        return rows;
    }

    /** Whether the footer row shows: a search is possible and no rows were delivered yet. */
    public boolean showFooter() {
        return !delivered && SpotifySearchPolicy.canSearch(query, anyChipActive);
    }

    /** Whether the footer shows its progress indicator. */
    public boolean isLoading() {
        return loading && showFooter();
    }

    public String getQuery() {
        return query;
    }

    private void clearRows() {
        loading = false;
        delivered = false;
        rows = Collections.emptyList();
    }

    private boolean isCurrent(String forQuery) {
        return forQuery == null
                || SpotifySearchPolicy.cacheKey(forQuery).equals(SpotifySearchPolicy.cacheKey(query));
    }
}
