package com.ca.tunaro.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.ca.tunaro.models.SongModel;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import se.michaelthelin.spotify.model_objects.specification.AlbumSimplified;
import se.michaelthelin.spotify.model_objects.specification.ArtistSimplified;
import se.michaelthelin.spotify.model_objects.specification.Track;

public class KnownSongRecorderTest {

    private final List<Track> stored = new ArrayList<>();
    private final List<Runnable> queued = new ArrayList<>();
    private final KnownSongRecorder recorder =
            new KnownSongRecorder((track, song) -> stored.add(track), queued::add);

    private static SearchResult spotifyRow() {
        Track t = new Track.Builder()
                .setId("new1").setUri("spotify:track:new1").setName("Brand New Tune").setDurationMs(1000)
                .setArtists(new ArtistSimplified.Builder().setId("a").setName("Fresh Act").build())
                .setAlbum(new AlbumSimplified.Builder().setId("alb").setName("Debut Record").build())
                .build();
        return SpotifyTracks.toResults(Collections.singletonList(t), null).get(0);
    }

    @Test
    public void tierThreeInteractionUpdatesIndexAtOnceAndStoresInBackground() {
        SearchIndex index = SearchIndex.empty();
        SearchResult row = spotifyRow();

        assertTrue(recorder.recordInteraction(row, index));

        List<SearchResult> local = index.search("fresh", false, false);
        assertEquals(1, local.size());
        assertEquals(SearchResult.TIER_KNOWN, local.get(0).getTier());
        assertEquals(1, index.search("debut", false, false).size());
        assertTrue(stored.isEmpty()); // DB write waits for the executor
        queued.get(0).run();
        assertSame(row.getTrack(), stored.get(0));
    }

    @Test
    public void spotifyNowDedupesAgainstTheNewlyKnownSong() {
        SearchIndex index = SearchIndex.empty();
        SearchResult row = spotifyRow();
        recorder.recordInteraction(row, index);
        List<SearchResult> local = index.search("brand new", false, false);
        assertTrue(SpotifyTracks.toResults(Collections.singletonList(row.getTrack()), local).isEmpty());
    }

    @Test
    public void localRowsAreLeftAlone() {
        SongModel s = new SongModel("spotify:track:k", "Known", "x", 1000, "spotify:track:k", null, 0, null, null);
        SearchIndex index = new SearchIndex(Collections.singletonList(SearchEntry.bare(s)));
        SearchResult row = index.search("known", false, false).get(0);
        assertFalse(recorder.recordInteraction(row, index));
        assertTrue(queued.isEmpty());
    }

    @Test
    public void worksWithoutALoadedIndex() {
        assertTrue(recorder.recordInteraction(spotifyRow(), null));
        queued.get(0).run();
        assertEquals(1, stored.size());
    }
}
