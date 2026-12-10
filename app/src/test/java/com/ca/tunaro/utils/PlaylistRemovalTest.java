package com.ca.tunaro.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class PlaylistRemovalTest {

    @Test
    public void sendsStoredUriForRelinkedItem() {
        // The playlist holds "orig", which Spotify relinked to the playable "relinked".
        PlaylistRemoval.Plan plan = PlaylistRemoval.plan(
                Collections.singletonList(new PlaylistRemoval.Item("relinked", "orig")),
                Arrays.asList("relinked", "other"));
        assertEquals(Collections.singleton("orig"), plan.spotifyUris);
        assertTrue(plan.localUris.containsAll(Arrays.asList("relinked", "orig")));
    }

    @Test
    public void matchesThroughStoredUri() {
        PlaylistRemoval.Plan plan = PlaylistRemoval.plan(
                Collections.singletonList(new PlaylistRemoval.Item("relinked", "orig")),
                Collections.singletonList("orig"));
        assertEquals(Collections.singleton("orig"), plan.spotifyUris);
    }

    @Test
    public void removesEveryVersionPresentAndIgnoresOthers() {
        PlaylistRemoval.Plan plan = PlaylistRemoval.plan(
                Arrays.asList(
                        new PlaylistRemoval.Item("a", null),
                        new PlaylistRemoval.Item("x", null),
                        new PlaylistRemoval.Item("b", null),
                        new PlaylistRemoval.Item(null, null)),
                Arrays.asList("a", "b"));
        assertEquals(Arrays.asList("a", "b"), Arrays.asList(plan.spotifyUris.toArray()));
    }

    @Test
    public void emptyWhenSongIsNotInPlaylist() {
        PlaylistRemoval.Plan plan = PlaylistRemoval.plan(
                Collections.singletonList(new PlaylistRemoval.Item("x", null)),
                Collections.singletonList("a"));
        assertTrue(plan.spotifyUris.isEmpty());
        assertTrue(plan.localUris.isEmpty());
    }
}
