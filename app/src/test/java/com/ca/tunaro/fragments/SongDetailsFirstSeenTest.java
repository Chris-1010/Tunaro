package com.ca.tunaro.fragments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.TimeZone;

public class SongDetailsFirstSeenTest {

    private static final TimeZone UTC = TimeZone.getTimeZone("UTC");

    @Test
    public void formatsMillisTimestamp() {
        assertEquals("10 Dec 2026 12:41pm",
                SongDetailsFragment.formatFirstSeen("2026-12-10T12:41:17.813Z", UTC));
    }

    @Test
    public void formatsTimestampWithoutMillis() {
        assertEquals("2 Jan 2025 9:05am",
                SongDetailsFragment.formatFirstSeen("2025-01-02T09:05:00Z", UTC));
    }

    @Test
    public void convertsToLocalZone() {
        assertEquals("1 Sep 2026 1:00pm",
                SongDetailsFragment.formatFirstSeen("2026-09-01T12:00:00Z", TimeZone.getTimeZone("Europe/Dublin")));
    }

    @Test
    public void nullForMissingOrMalformed() {
        assertNull(SongDetailsFragment.formatFirstSeen(null, UTC));
        assertNull(SongDetailsFragment.formatFirstSeen("", UTC));
        assertNull(SongDetailsFragment.formatFirstSeen("yesterday", UTC));
    }
}
