package com.ca.tunaro.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ca.tunaro.models.SongModel;

import org.junit.Test;

import java.util.Collections;
import java.util.List;

public class SpotifySectionTest {

    private static List<SearchResult> oneRow() {
        SongModel s = new SongModel("spotify:track:k", "Known", "x", 1000, "spotify:track:k", null, 0, null, null);
        return Collections.singletonList(SearchResult.spotify(s, null));
    }

    @Test
    public void blankQuery_noFooter() {
        SpotifySection section = new SpotifySection();
        section.onQueryChanged("  ", false);
        assertFalse(section.showFooter());
    }

    @Test
    public void chipOn_suppressesFooter() {
        SpotifySection section = new SpotifySection();
        section.onQueryChanged("house", true);
        assertFalse(section.showFooter());
    }

    @Test
    public void searchableQuery_offersFooterUntilRowsArrive() {
        SpotifySection section = new SpotifySection();
        section.onQueryChanged("house", false);
        section.onCleared("house");
        assertTrue(section.showFooter());
        assertFalse(section.isLoading());

        section.onLoading("house");
        assertTrue(section.showFooter());
        assertTrue(section.isLoading());

        section.onResults("house", oneRow());
        assertFalse(section.showFooter());
        assertFalse(section.isLoading());
        assertEquals(1, section.getRows().size());
    }

    @Test
    public void emptyDelivery_hidesFooterWithNoRows() {
        SpotifySection section = new SpotifySection();
        section.onQueryChanged("zzz", false);
        section.onResults("zzz", Collections.emptyList());
        assertFalse(section.showFooter());
        assertTrue(section.getRows().isEmpty());
    }

    @Test
    public void failure_bringsFooterBackForRetry() {
        SpotifySection section = new SpotifySection();
        section.onQueryChanged("house", false);
        section.onLoading("house");
        section.onFailed("house");
        assertTrue(section.showFooter());
        assertFalse(section.isLoading());
    }

    @Test
    public void staleCallbacks_ignored() {
        SpotifySection section = new SpotifySection();
        section.onQueryChanged("hou", false);
        section.onQueryChanged("house", false);
        section.onResults("hou", oneRow());
        assertTrue(section.getRows().isEmpty());
        assertTrue(section.showFooter());
    }

    @Test
    public void newQuery_dropsOldRowsOnClear() {
        SpotifySection section = new SpotifySection();
        section.onQueryChanged("house", false);
        section.onResults("house", oneRow());
        section.onQueryChanged("houses", false);
        section.onCleared("houses");
        assertTrue(section.getRows().isEmpty());
        assertTrue(section.showFooter());
    }

    @Test
    public void chipTurnedOn_withRowsShown_footerStaysHidden() {
        SpotifySection section = new SpotifySection();
        section.onQueryChanged("house", false);
        section.onResults("house", oneRow());
        section.onQueryChanged("house", true);
        section.onCleared("house");
        assertTrue(section.getRows().isEmpty());
        assertFalse(section.showFooter());
    }
}
