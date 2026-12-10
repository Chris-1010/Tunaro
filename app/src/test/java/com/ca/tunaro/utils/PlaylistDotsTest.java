package com.ca.tunaro.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PlaylistDotsTest {

    @Test
    public void noMemberships_drawsNothing() {
        assertEquals(0, PlaylistDots.visibleDots(0));
        assertEquals(0, PlaylistDots.overflow(0));
        assertNull(PlaylistDots.overflowLabel(0));
    }

    @Test
    public void upToThree_allGetDots() {
        for (int n = 1; n <= 3; n++) {
            assertEquals(n, PlaylistDots.visibleDots(n));
            assertNull(PlaylistDots.overflowLabel(n));
        }
    }

    @Test
    public void moreThanThree_capsAtThreeAndCountsTheRest() {
        assertEquals(3, PlaylistDots.visibleDots(4));
        assertEquals("+1", PlaylistDots.overflowLabel(4));
        assertEquals(3, PlaylistDots.visibleDots(6));
        assertEquals("+3", PlaylistDots.overflowLabel(6));
    }

    @Test
    public void mosaicUrl_usesSixtyPixelVariant() {
        assertEquals("https://mosaic.scdn.co/60/abc123def",
                PlaylistDots.smallImageUrl("https://mosaic.scdn.co/640/abc123def"));
        assertEquals("https://mosaic.scdn.co/60/abc",
                PlaylistDots.smallImageUrl("https://mosaic.scdn.co/300/abc"));
    }

    @Test
    public void albumArtUrl_usesSixtyFourPixelVariant() {
        assertEquals("https://i.scdn.co/image/ab67616d00004851ffee",
                PlaylistDots.smallImageUrl("https://i.scdn.co/image/ab67616d0000b273ffee"));
        assertEquals("https://i.scdn.co/image/ab67616d00004851ffee",
                PlaylistDots.smallImageUrl("https://i.scdn.co/image/ab67616d00001e02ffee"));
    }

    @Test
    public void otherUrls_unchanged() {
        String custom = "https://image-cdn-ak.spotifycdn.com/image/ab67706c0000bebbaa";
        assertEquals(custom, PlaylistDots.smallImageUrl(custom));
        assertNull(PlaylistDots.smallImageUrl(null));
    }
}
