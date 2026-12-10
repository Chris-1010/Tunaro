package com.ca.tunaro.search;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import se.michaelthelin.spotify.model_objects.specification.Track;

/**
 * Drives tier 3 for one search session: debounced automatic searches, manual forcing,
 * cancellation on query change, a per-session cache keyed by normalised query, and
 * de-duplication against the local rows. Call every method from one thread (the UI
 * thread); listener callbacks arrive through the {@code callbackExecutor}.
 *
 * <p>Typical use: on every keystroke run the local search, then
 * {@link #onQueryChanged}; for the footer row or the keyboard's Search key call
 * {@link #forceSearch}; on leaving search call {@link #cancel}.
 */
public final class SpotifySearchController {

    /** Receives tier 3 state for the query most recently passed in. */
    public interface Listener {
        /** A network call started for {@code query} (show the footer's progress indicator). */
        void onSpotifyLoading(String query);
        /** Rows for {@code query}, de-duplicated against the local rows; may be empty. */
        void onSpotifyResults(String query, List<SearchResult> results);
        /** No tier 3 rows apply to {@code query} (chips on, blank query, or nothing searched yet). */
        void onSpotifyCleared(String query);
        void onSpotifyFailed(String query, Throwable error);
    }

    /** Runs a task after a delay; the returned handle cancels it. */
    public interface Delayer {
        Runnable schedule(Runnable task, long delayMs);

        static Delayer of(ScheduledExecutorService service) {
            return (task, delayMs) -> {
                ScheduledFuture<?> f = service.schedule(task, delayMs, TimeUnit.MILLISECONDS);
                return () -> f.cancel(false);
            };
        }
    }

    private final TrackSearcher searcher;
    private final Delayer delayer;
    private final Executor callbackExecutor;
    private final Listener listener;
    private final Map<String, List<Track>> cache = new HashMap<>();

    private Runnable pendingTimer;
    private CompletableFuture<List<Track>> inFlight;
    private int generation;

    /**
     * @param delayer          debounce timer (e.g. a Handler's postDelayed wrapped as a Delayer)
     * @param callbackExecutor where listener calls run; use the main thread in the app
     */
    public SpotifySearchController(TrackSearcher searcher, Delayer delayer, Executor callbackExecutor,
                                   Listener listener) {
        this.searcher = searcher;
        this.delayer = delayer;
        this.callbackExecutor = callbackExecutor;
        this.listener = listener;
    }

    /**
     * The query, chips or local rows changed. Cancels any pending or in-flight call, then
     * shows cached rows at once, or schedules an automatic search when
     * {@link SpotifySearchPolicy#shouldAutoSearch} allows it, or clears tier 3.
     */
    public void onQueryChanged(String query, List<SearchResult> localResults, boolean anyChipActive) {
        cancel();
        final int gen = generation;
        if (!SpotifySearchPolicy.canSearch(query, anyChipActive)) {
            listener.onSpotifyCleared(query);
            return;
        }
        List<Track> cached = cache.get(SpotifySearchPolicy.cacheKey(query));
        if (cached != null) {
            listener.onSpotifyResults(query, SpotifyTracks.toResults(cached, localResults));
            return;
        }
        listener.onSpotifyCleared(query);
        int localCount = localResults != null ? localResults.size() : 0;
        if (SpotifySearchPolicy.shouldAutoSearch(query, localCount, anyChipActive)) {
            final List<SearchResult> local = snapshot(localResults);
            pendingTimer = delayer.schedule(
                    () -> callbackExecutor.execute(() -> {
                        if (gen == generation) {
                            pendingTimer = null;
                            fetch(query, local, gen);
                        }
                    }),
                    SpotifySearchPolicy.DEBOUNCE_MS);
        }
    }

    /**
     * Searches now (footer row or keyboard Search key), unless a chip is on or the query is
     * blank. Uses the cache when it can. Returns false when nothing was searched.
     */
    public boolean forceSearch(String query, List<SearchResult> localResults, boolean anyChipActive) {
        cancel();
        if (!SpotifySearchPolicy.canSearch(query, anyChipActive)) return false;
        List<Track> cached = cache.get(SpotifySearchPolicy.cacheKey(query));
        if (cached != null) {
            listener.onSpotifyResults(query, SpotifyTracks.toResults(cached, localResults));
        } else {
            fetch(query, snapshot(localResults), generation);
        }
        return true;
    }

    /** Drops any pending timer and in-flight call; their results are never delivered. */
    public void cancel() {
        generation++;
        if (pendingTimer != null) {
            pendingTimer.run();
            pendingTimer = null;
        }
        if (inFlight != null) {
            inFlight.cancel(true);
            inFlight = null;
        }
    }

    public boolean isInFlight() { return inFlight != null; }

    public boolean isPending() { return pendingTimer != null; }

    /** True when {@code query} already has cached rows. */
    public boolean isCached(String query) {
        return cache.containsKey(SpotifySearchPolicy.cacheKey(query));
    }

    /** Forget cached results (end of the search session). */
    public void clearCache() { cache.clear(); }

    private void fetch(String query, List<SearchResult> local, int gen) {
        final String key = SpotifySearchPolicy.cacheKey(query);
        listener.onSpotifyLoading(query);
        CompletableFuture<List<Track>> call = searcher.search(query.trim(), SpotifySearchPolicy.PAGE_SIZE);
        inFlight = call;
        call.whenComplete((tracks, error) -> callbackExecutor.execute(() -> {
            if (gen != generation) return;
            inFlight = null;
            if (error != null) {
                listener.onSpotifyFailed(query, error);
                return;
            }
            List<Track> page = tracks != null ? tracks : Collections.<Track>emptyList();
            cache.put(key, page);
            listener.onSpotifyResults(query, SpotifyTracks.toResults(page, local));
        }));
    }

    private static List<SearchResult> snapshot(List<SearchResult> local) {
        return local != null ? new ArrayList<>(local) : Collections.<SearchResult>emptyList();
    }
}
