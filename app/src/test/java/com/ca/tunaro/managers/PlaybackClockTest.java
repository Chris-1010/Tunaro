package com.ca.tunaro.managers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PlaybackClockTest {

    @Test
    public void interpolatesWhilePlaying() {
        PlaybackClock clock = new PlaybackClock();
        clock.sync(10_000, 200_000, true, 1_000);
        assertEquals(10_000, clock.positionAt(1_000));
        assertEquals(10_750, clock.positionAt(1_750));
        assertEquals(189_250, clock.remainingAt(1_750));
    }

    @Test
    public void holdsPositionWhilePaused() {
        PlaybackClock clock = new PlaybackClock();
        clock.sync(10_000, 200_000, false, 1_000);
        assertEquals(10_000, clock.positionAt(60_000));
        assertFalse(clock.isPlaying());
    }

    @Test
    public void clampsToDurationAndIgnoresClockGoingBackwards() {
        PlaybackClock clock = new PlaybackClock();
        clock.sync(199_000, 200_000, true, 0);
        assertEquals(200_000, clock.positionAt(5_000));
        assertEquals(199_000, clock.positionAt(-100));
    }

    @Test
    public void unknownDurationIsNotClamped() {
        PlaybackClock clock = new PlaybackClock();
        clock.sync(5_000, 0, true, 0);
        assertEquals(6_000, clock.positionAt(1_000));
    }

    @Test
    public void resyncReplacesAnchor() {
        PlaybackClock clock = new PlaybackClock();
        clock.sync(10_000, 200_000, true, 0);
        clock.sync(50_000, 200_000, true, 1_000);
        assertEquals(50_500, clock.positionAt(1_500));
        assertTrue(clock.isPlaying());
    }

    @Test
    public void deviceCheckArmsFifteenSecondsBeforeTheEnd() {
        assertEquals(45_000, PlaybackClock.deviceCheckDelay(60_000, true, 200_000));
        assertEquals(0, PlaybackClock.deviceCheckDelay(10_000, true, 200_000));
        assertEquals(-1, PlaybackClock.deviceCheckDelay(60_000, false, 200_000));
        assertEquals(-1, PlaybackClock.deviceCheckDelay(60_000, true, 0));
    }

    @Test
    public void nearEndNeedsAKnownDurationAndTheLastTwoSeconds() {
        assertTrue(PlaybackClock.isNearEnd(2_000, 200_000));
        assertTrue(PlaybackClock.isNearEnd(0, 200_000));
        assertFalse(PlaybackClock.isNearEnd(2_001, 200_000));
        assertFalse(PlaybackClock.isNearEnd(0, 0));
    }

    @Test
    public void pausedAtTheEndIsANaturalEnd() {
        assertTrue(PlaybackClock.looksLikeNaturalEnd(200_000, 200_000, 50_000));
        assertTrue(PlaybackClock.looksLikeNaturalEnd(198_500, 200_000, 50_000));
    }

    @Test
    public void positionResetToZeroCountsOnlyWhenTheClockHadReachedTheEnd() {
        assertTrue(PlaybackClock.looksLikeNaturalEnd(0, 200_000, 0));
        assertTrue(PlaybackClock.looksLikeNaturalEnd(0, 200_000, 1_500));
        assertFalse(PlaybackClock.looksLikeNaturalEnd(0, 200_000, 30_000));
    }

    @Test
    public void pauseMidSongIsNotANaturalEnd() {
        assertFalse(PlaybackClock.looksLikeNaturalEnd(100_000, 200_000, 100_000));
        assertFalse(PlaybackClock.looksLikeNaturalEnd(197_000, 200_000, 3_000));
        assertFalse(PlaybackClock.looksLikeNaturalEnd(200_000, 0, 0));
    }

    @Test
    public void nullTrackNearEndOfTunaroTrackEndsAtOnce() {
        assertEquals(PlaybackClock.NullTrackEnd.END_NOW,
                PlaybackClock.decideNullTrackEnd(1_500, 155_151, true, false, false, false, true));
        assertEquals(PlaybackClock.NullTrackEnd.END_NOW,
                PlaybackClock.decideNullTrackEnd(0, 155_151, true, false, false, false, true));
    }

    @Test
    public void nullTrackNearEndOfContextTrackNeedsConfirming() {
        assertEquals(PlaybackClock.NullTrackEnd.CONFIRM,
                PlaybackClock.decideNullTrackEnd(1_000, 200_000, true, false, false, false, false));
    }

    @Test
    public void nullTrackIgnoredWhenNotAnEnd() {
        // Mid-song (a transition), not playing (a duplicate null), Tunaro's own pause,
        // the grace window, the reconnect baseline and an unknown duration.
        PlaybackClock.NullTrackEnd ignore = PlaybackClock.NullTrackEnd.IGNORE;
        assertEquals(ignore, PlaybackClock.decideNullTrackEnd(2_001, 200_000, true, false, false, false, true));
        assertEquals(ignore, PlaybackClock.decideNullTrackEnd(1_000, 200_000, false, false, false, false, true));
        assertEquals(ignore, PlaybackClock.decideNullTrackEnd(1_000, 200_000, true, true, false, false, true));
        assertEquals(ignore, PlaybackClock.decideNullTrackEnd(1_000, 200_000, true, false, true, false, true));
        assertEquals(ignore, PlaybackClock.decideNullTrackEnd(1_000, 200_000, true, false, false, true, true));
        assertEquals(ignore, PlaybackClock.decideNullTrackEnd(0, 0, true, false, false, false, true));
    }

    @Test
    public void nullTrackEndConfirmedOnlyWhenPlaybackStopped() {
        assertTrue(PlaybackClock.confirmsNullTrackEnd(null, true, "spotify:track:a"));
        assertTrue(PlaybackClock.confirmsNullTrackEnd("spotify:track:a", true, "spotify:track:a"));
        assertFalse(PlaybackClock.confirmsNullTrackEnd("spotify:track:b", false, "spotify:track:a"));
        assertFalse(PlaybackClock.confirmsNullTrackEnd("spotify:track:a", false, "spotify:track:a"));
        assertFalse(PlaybackClock.confirmsNullTrackEnd("spotify:track:b", true, "spotify:track:a"));
    }
}
