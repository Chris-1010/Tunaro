package com.ca.tunaro.search;

/** When tier 3 (Spotify catalogue search) runs. Pure rules; {@link SpotifySearchController} applies them. */
public final class SpotifySearchPolicy {
    private SpotifySearchPolicy() {}

    /** Minimum normalised query length for an automatic search. */
    public static final int MIN_AUTO_CHARS = 3;
    /** Automatic search runs only when local results are fewer than this. */
    public static final int THIN_LOCAL_RESULTS = 5;
    /** Typing pause before an automatic search. */
    public static final long DEBOUNCE_MS = 450;
    /** One page of results. */
    public static final int PAGE_SIZE = 20;

    /** Cache key: queries that normalise the same share results. */
    public static String cacheKey(String query) {
        return SearchText.normalise(query);
    }

    /** True when any search (automatic or manual) is allowed: a non-blank query and no chip on. */
    public static boolean canSearch(String query, boolean anyChipActive) {
        return !anyChipActive && !cacheKey(query).isEmpty();
    }

    /** True when typing should trigger a search by itself (after {@link #DEBOUNCE_MS}). */
    public static boolean shouldAutoSearch(String query, int localResultCount, boolean anyChipActive) {
        return canSearch(query, anyChipActive)
                && cacheKey(query).length() >= MIN_AUTO_CHARS
                && localResultCount < THIN_LOCAL_RESULTS;
    }
}
