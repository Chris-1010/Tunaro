package com.ca.tunaro.utils;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class SpotifyUpcomingCheckerTest {

    @Test
    public void playingTrackRepeatedCountsAsNothingUpcoming() {
        String a = "spotify:track:a";
        assertEquals(0, SpotifyUpcomingChecker.countUpcoming(
                Collections.nCopies(10, a), a));
    }

    @Test
    public void repeatedItemsCountOnce() {
        assertEquals(2, SpotifyUpcomingChecker.countUpcoming(
                Arrays.asList("spotify:track:b", "spotify:track:a", "spotify:track:c",
                        "spotify:track:b", null), "spotify:track:a"));
    }

    @Test
    public void noCurrentTrackCountsDistinctItems() {
        assertEquals(1, SpotifyUpcomingChecker.countUpcoming(
                Arrays.asList("spotify:track:b", "spotify:track:b"), null));
        assertEquals(0, SpotifyUpcomingChecker.countUpcoming(Collections.emptyList(), null));
    }
}
