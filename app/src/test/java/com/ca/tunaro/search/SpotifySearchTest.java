package com.ca.tunaro.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.ca.tunaro.models.SongModel;

import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import se.michaelthelin.spotify.model_objects.specification.ArtistSimplified;
import se.michaelthelin.spotify.model_objects.specification.ExternalId;
import se.michaelthelin.spotify.model_objects.specification.Track;

public class SpotifySearchTest {

    // ---- fixtures ----

    private static Track track(String id, String name, String isrc) {
        Map<String, String> ids = new HashMap<>();
        if (isrc != null) ids.put("isrc", isrc);
        return new Track.Builder()
                .setId(id)
                .setUri("spotify:track:" + id)
                .setName(name)
                .setDurationMs(1000)
                .setArtists(new ArtistSimplified.Builder().setId("a").setName("Artist").build())
                .setExternalIds(new ExternalId.Builder().setExternalIds(ids).build())
                .build();
    }

    private static SearchResult local(String id, String isrc) {
        SongModel s = new SongModel("spotify:track:" + id, "Local " + id, "x", 1000,
                "spotify:track:" + id, null, 0, null, null);
        SearchEntry e = new SearchEntry(s, null, null,
                isrc != null ? Collections.singletonList(isrc) : null, null, null, false, false, null);
        return new SearchIndex(Collections.singletonList(e)).search("local", false, false).get(0);
    }

    private static List<SearchResult> locals(int n) {
        List<SearchResult> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(local("L" + i, null));
        return out;
    }

    /** Searcher whose calls complete only when the test says so. */
    private static final class FakeSearcher implements TrackSearcher {
        final List<String> queries = new ArrayList<>();
        final List<CompletableFuture<List<Track>>> calls = new ArrayList<>();

        @Override
        public CompletableFuture<List<Track>> search(String query, int limit) {
            assertEquals(SpotifySearchPolicy.PAGE_SIZE, limit);
            queries.add(query);
            CompletableFuture<List<Track>> f = new CompletableFuture<>();
            calls.add(f);
            return f;
        }
    }

    /** Delayer that runs tasks only on {@link #fire}. */
    private static final class ManualDelayer implements SpotifySearchController.Delayer {
        final List<Runnable> tasks = new ArrayList<>();
        long lastDelay;

        @Override
        public Runnable schedule(Runnable task, long delayMs) {
            lastDelay = delayMs;
            tasks.add(task);
            return () -> tasks.remove(task);
        }

        void fire() {
            for (Runnable r : new ArrayList<>(tasks)) r.run();
            tasks.clear();
        }
    }

    private static final class Recorder implements SpotifySearchController.Listener {
        final List<String> events = new ArrayList<>();
        List<SearchResult> last;

        @Override public void onSpotifyLoading(String q) { events.add("loading:" + q); }
        @Override public void onSpotifyResults(String q, List<SearchResult> r) { events.add("results:" + q + ":" + r.size()); last = r; }
        @Override public void onSpotifyCleared(String q) { events.add("cleared:" + q); }
        @Override public void onSpotifyFailed(String q, Throwable t) { events.add("failed:" + q); }
    }

    private FakeSearcher searcher;
    private ManualDelayer delayer;
    private Recorder rec;
    private SpotifySearchController controller;

    @Before
    public void setUp() {
        searcher = new FakeSearcher();
        delayer = new ManualDelayer();
        rec = new Recorder();
        controller = new SpotifySearchController(searcher, delayer, Runnable::run, rec);
    }

    // ---- policy ----

    @Test
    public void autoSearchNeedsThreeCharsFewLocalResultsAndNoChip() {
        assertTrue(SpotifySearchPolicy.shouldAutoSearch("abc", 4, false));
        assertFalse(SpotifySearchPolicy.shouldAutoSearch("ab", 0, false));
        assertFalse(SpotifySearchPolicy.shouldAutoSearch("  ab  ", 0, false));
        assertFalse(SpotifySearchPolicy.shouldAutoSearch("abc", 5, false));
        assertFalse(SpotifySearchPolicy.shouldAutoSearch("abc", 0, true));
    }

    @Test
    public void manualSearchNeedsQueryAndNoChip() {
        assertTrue(SpotifySearchPolicy.canSearch("a", false));
        assertFalse(SpotifySearchPolicy.canSearch("  ", false));
        assertFalse(SpotifySearchPolicy.canSearch("a", true));
    }

    @Test
    public void cacheKeyIsNormalised() {
        assertEquals(SpotifySearchPolicy.cacheKey("Beyoncé  Halo"), SpotifySearchPolicy.cacheKey(" beyonce halo"));
    }

    // ---- dedupe ----

    @Test
    public void dedupesAgainstLocalByUriAndIsrc() {
        List<Track> tracks = Arrays.asList(
                track("L1", "Same uri", null),
                track("X1", "Same isrc", "ISRC-LOCAL"),
                track("X2", "Fresh", "ISRC-NEW"),
                track("X3", "Dup of fresh by isrc", "ISRC-NEW"),
                track("X2", "Dup of fresh by uri", null));
        List<SearchResult> rows = SpotifyTracks.toResults(tracks,
                Arrays.asList(local("L1", null), local("L2", "ISRC-LOCAL")));
        assertEquals(1, rows.size());
        SearchResult r = rows.get(0);
        assertEquals("Fresh", r.getSong().getName());
        assertEquals(3, r.getTier());
        assertTrue(r.isSpotify());
        assertNotNull(r.getTrack());
        assertTrue(r.getMemberships().isEmpty());
        assertEquals(null, r.getLastListenedAt());
        assertEquals("ISRC-NEW", r.getSong().getIsrc());
    }

    // ---- controller ----

    @Test
    public void autoSearchIsDebouncedThenDelivered() {
        controller.onQueryChanged("abc", locals(1), false);
        assertTrue(searcher.queries.isEmpty());
        assertEquals(SpotifySearchPolicy.DEBOUNCE_MS, delayer.lastDelay);
        delayer.fire();
        assertEquals(Collections.singletonList("abc"), searcher.queries);
        assertTrue(controller.isInFlight());
        searcher.calls.get(0).complete(Arrays.asList(track("X1", "a", null), track("X2", "b", null)));
        assertFalse(controller.isInFlight());
        assertEquals("results:abc:2", rec.events.get(rec.events.size() - 1));
    }

    @Test
    public void noAutoSearchWhenLocalResultsAreEnough() {
        controller.onQueryChanged("abc", locals(5), false);
        assertTrue(delayer.tasks.isEmpty());
        assertFalse(controller.isPending());
    }

    @Test
    public void typingAgainCancelsPendingTimer() {
        controller.onQueryChanged("abc", locals(0), false);
        controller.onQueryChanged("abcd", locals(0), false);
        delayer.fire();
        assertEquals(Collections.singletonList("abcd"), searcher.queries);
    }

    @Test
    public void queryChangeCancelsInFlightCallAndDropsItsResult() {
        controller.forceSearch("first", locals(0), false);
        CompletableFuture<List<Track>> first = searcher.calls.get(0);
        controller.onQueryChanged("fi", locals(0), false);
        assertTrue(first.isCancelled());
        first.complete(Collections.singletonList(track("X", "late", null))); // no effect once cancelled
        for (String e : rec.events) assertFalse(e, e.startsWith("results:first"));
    }

    @Test
    public void staleCompletionIsIgnoredEvenIfNotCancellable() {
        controller.forceSearch("one", locals(0), false);
        CompletableFuture<List<Track>> first = searcher.calls.get(0);
        controller.forceSearch("two", locals(0), false);
        searcher.calls.get(1).complete(Collections.<Track>emptyList());
        assertEquals("results:two:0", rec.events.get(rec.events.size() - 1));
        assertFalse(controller.isCached("one"));
        assertTrue(first.isCancelled());
    }

    @Test
    public void forceSearchRunsImmediatelyForShortQueries() {
        assertTrue(controller.forceSearch("ab", locals(10), false));
        assertEquals(Collections.singletonList("ab"), searcher.queries);
        assertEquals("loading:ab", rec.events.get(rec.events.size() - 1));
    }

    @Test
    public void chipsSuppressBothModes() {
        assertFalse(controller.forceSearch("abcdef", locals(0), true));
        controller.onQueryChanged("abcdef", locals(0), true);
        delayer.fire();
        assertTrue(searcher.queries.isEmpty());
        assertEquals("cleared:abcdef", rec.events.get(rec.events.size() - 1));
    }

    @Test
    public void cachedResultsAreReusedForTheSameNormalisedQuery() {
        controller.forceSearch("Halo", locals(0), false);
        searcher.calls.get(0).complete(Arrays.asList(track("L0", "dup", null), track("X", "new", null)));
        rec.events.clear();

        controller.onQueryChanged(" halo ", locals(1), false);
        assertEquals(Collections.singletonList("results: halo :1"), rec.events);
        assertTrue(delayer.tasks.isEmpty());
        assertTrue(controller.forceSearch("HALO", Collections.<SearchResult>emptyList(), false));
        assertEquals(1, searcher.queries.size());
        assertEquals(2, rec.last.size()); // dedupe runs against the current local rows
    }

    @Test
    public void failureIsReportedAndNotCached() {
        controller.forceSearch("boom", locals(0), false);
        CompletableFuture<List<Track>> call = searcher.calls.get(0);
        call.completeExceptionally(new RuntimeException("network"));
        assertEquals("failed:boom", rec.events.get(rec.events.size() - 1));
        assertFalse(controller.isCached("boom"));
    }

    @Test
    public void cancelStopsEverything() {
        controller.onQueryChanged("abc", locals(0), false);
        controller.cancel();
        assertTrue(delayer.tasks.isEmpty());
        assertTrue(searcher.queries.isEmpty());
    }
}
