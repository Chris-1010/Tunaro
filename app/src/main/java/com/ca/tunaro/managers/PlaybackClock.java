package com.ca.tunaro.managers;

/**
 * Pure timing logic for playback position, kept free of Android types so it can
 * be unit tested on the JVM.
 *
 * <p>Spotify App Remote is only asked for the real position occasionally; in
 * between, the position is interpolated locally from the last synced anchor
 * ({@code anchorPosition + elapsed} while playing). The static end-of-song
 * helpers decide when to run the pre-end device check and whether a paused
 * reading means the track ran out on its own (a natural end). Songs are never
 * cut short: Tunaro only acts once Spotify has stopped or moved on.
 */
public final class PlaybackClock {

    /** How close to a track's end (either side) a reading must be to count as its end. */
    public static final long NATURAL_END_TOLERANCE_MS = 2000;
    /** The authoritative device check runs once this little of the song is left. */
    public static final long DEVICE_CHECK_LEAD_MS = 15_000;
    /** After a transition Tunaro started, ignore end-of-song signals for this long. */
    public static final long ADVANCE_GRACE_MS = 3000;

    private long anchorPositionMs = 0;
    private long anchorTimeMs = 0;
    private long durationMs = 0;
    private boolean playing = false;

    /** Re-anchor the clock to a position reported (or requested) at {@code nowMs}. */
    public void sync(long positionMs, long durationMs, boolean playing, long nowMs) {
        this.anchorPositionMs = Math.max(0, positionMs);
        this.anchorTimeMs = nowMs;
        this.durationMs = durationMs;
        this.playing = playing;
    }

    /** The interpolated position at {@code nowMs}, clamped to the track duration. */
    public long positionAt(long nowMs) {
        long pos = anchorPositionMs;
        if (playing) {
            pos += Math.max(0, nowMs - anchorTimeMs);
        }
        if (durationMs > 0 && pos > durationMs) {
            pos = durationMs;
        }
        return pos;
    }

    public long remainingAt(long nowMs) {
        return durationMs - positionAt(nowMs);
    }

    public long getDurationMs() {
        return durationMs;
    }

    public boolean isPlaying() {
        return playing;
    }

    /**
     * When to run the pre-end device check, given the interpolated time remaining.
     * Returns -1 when no check is needed (paused or duration unknown), otherwise a
     * delay in ms (0 = check now).
     */
    public static long deviceCheckDelay(long remainingMs, boolean playing, long durationMs) {
        if (!playing || durationMs <= 0) return -1;
        return Math.max(0, remainingMs - DEVICE_CHECK_LEAD_MS);
    }

    /** Whether {@code remainingMs} is within {@link #NATURAL_END_TOLERANCE_MS} of the end. */
    public static boolean isNearEnd(long remainingMs, long durationMs) {
        return durationMs > 0 && remainingMs <= NATURAL_END_TOLERANCE_MS;
    }

    /**
     * Whether a paused reading of the same track looks like the track ran out on its own.
     * Position reports are imprecise, so a reading within the tolerance of the end counts;
     * so does a position reset to (near) 0 when the local clock had reached the end.
     *
     * @param reportedPositionMs position in the paused reading
     * @param durationMs         track duration (0 or less = unknown)
     * @param clockRemainingMs   time left per the local clock just before the reading
     */
    public static boolean looksLikeNaturalEnd(long reportedPositionMs, long durationMs,
                                              long clockRemainingMs) {
        if (durationMs <= 0) return false;
        if (durationMs - reportedPositionMs <= NATURAL_END_TOLERANCE_MS) return true;
        return reportedPositionMs <= NATURAL_END_TOLERANCE_MS
                && clockRemainingMs <= NATURAL_END_TOLERANCE_MS;
    }
}
