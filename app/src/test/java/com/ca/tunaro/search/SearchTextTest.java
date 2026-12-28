package com.ca.tunaro.search;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SearchTextTest {

    @Test
    public void normaliseFoldsCaseAndAccents() {
        assertEquals("beyonce", SearchText.normalise("BEYONCÉ"));
        assertEquals("sigur ros", SearchText.normalise("Sigur  Rós "));
        assertEquals("motley crue", SearchText.normalise("Mötley Crüe"));
    }

    @Test
    public void normaliseDropsApostrophes() {
        assertEquals("dont stop", SearchText.normalise("Don’t Stop"));
        assertEquals("dont stop", SearchText.normalise("Don't Stop"));
    }

    @Test
    public void normaliseHandlesNull() {
        assertEquals("", SearchText.normalise(null));
        assertArrayEquals(new String[0], SearchText.words(null));
    }

    @Test
    public void wordsSplitOnPunctuation() {
        assertArrayEquals(new String[]{"ac", "dc"}, SearchText.words("AC/DC"));
        assertArrayEquals(new String[]{"hello", "remastered", "2011"},
                SearchText.words("Hello - Remastered 2011"));
    }

    @Test
    public void queryTokensSplitOnWhitespace() {
        assertArrayEquals(new String[]{"bohem", "rhap"}, SearchText.queryTokens("  Bohem   RHAP "));
        assertArrayEquals(new String[0], SearchText.queryTokens("   "));
    }
}
