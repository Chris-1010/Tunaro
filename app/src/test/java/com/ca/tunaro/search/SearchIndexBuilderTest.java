package com.ca.tunaro.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

public class SearchIndexBuilderTest {

    private static SearchIndexBuilder withSong(String uri, String name) {
        return new SearchIndexBuilder().addSong(uri, name, 1000, 5, "ISRC1", true,
                "alb", "The Album", "album", "2020", "cover", "2024-01-01T00:00:00.000Z");
    }

    @Test
    public void assemblesSongWithArtistsInCreditOrderAndAlbum() {
        List<SearchEntry> es = withSong("u1", "Song")
                .addArtist("u1", "Main").addArtist("u1", "Feat").build();
        SearchEntry e = es.get(0);
        assertEquals(Arrays.asList("Main", "Feat"), e.getArtistNames());
        assertEquals("Main", e.getSong().getPrimaryArtist());
        assertEquals("The Album", e.getAlbumName());
        assertEquals("cover", e.getSong().getAlbumCoverUrl());
        assertTrue(e.getIsrcs().contains("ISRC1"));
    }

    @Test
    public void removedAtMakesMembershipPastAndTierTwo() {
        SearchEntry e = withSong("u1", "Song")
                .addMembership("u1", "p1", "img", true, "2024-03-01T10:00:00Z", "2024-04-01T10:00:00Z")
                .build().get(0);
        assertEquals(2, e.getTier());
        PlaylistMembership m = e.getMemberships().get(0);
        assertFalse(m.isLive());
        assertTrue(m.isArchived());
        assertEquals("img", m.getImageUrl());
        assertEquals(Long.valueOf(1709287200000L), m.getAddedAt());
    }

    @Test
    public void liveMembershipMakesTierOne() {
        SearchEntry e = withSong("u1", "Song")
                .addMembership("u1", "p1", null, false, "2024-03-01T10:00:00.000Z", null)
                .build().get(0);
        assertEquals(1, e.getTier());
    }

    @Test
    public void parsesListenTimestampsWithAndWithoutMillis() {
        SearchIndexBuilder b = new SearchIndexBuilder();
        assertEquals(Long.valueOf(1000L), b.parseUtc("1970-01-01T00:00:01.000Z"));
        assertEquals(Long.valueOf(2000L), b.parseUtc("1970-01-01T00:00:02Z"));
        assertNull(b.parseUtc("garbage"));
        assertNull(b.parseUtc(null));
    }

    @Test
    public void notesTakeLatestTimestampAndKeepFlagWhenUnparseable() {
        SearchEntry e = withSong("u1", "Song")
                .addNote("u1", "01-02-2024 10:00")
                .addNote("u1", "15-01-2025 09:00")
                .addNote("u1", "05-06-2024 12:00")
                .build().get(0);
        assertTrue(e.hasNotes());
        assertEquals(new SearchIndexBuilder().parseNoteTime("15-01-2025 09:00"), e.getAnnotatedAt());

        SearchEntry odd = withSong("u2", "Song").addNote("u2", "bad").build().get(0);
        assertTrue(odd.hasNotes());
        assertNull(odd.getAnnotatedAt());
    }

    @Test
    public void snippetsAndListensAndIsrcLinks() {
        SearchEntry e = withSong("u1", "Song")
                .addSnippet("u1", 4)
                .addSnippet("u1", 11)
                .addSnippet("u1", 7)
                .setLastListen("u1", "1970-01-01T00:00:05.000Z")
                .setLastListen("u1", "1970-01-01T00:00:03.000Z")
                .addIsrcLink("ISRC2", "u1")
                .build().get(0);
        assertTrue(e.hasSnippets());
        assertEquals(Long.valueOf(11L), e.getLatestSnippetId());
        assertFalse(e.hasNotes());
        assertEquals(Long.valueOf(5000L), e.getLastListenedAt());
        assertTrue(e.getIsrcs().containsAll(Arrays.asList("ISRC1", "ISRC2")));
    }

    @Test
    public void rowsForUnknownSongsAreIgnored() {
        List<SearchEntry> es = withSong("u1", "Song")
                .addArtist("ghost", "X").addNote("ghost", null).build();
        assertEquals(1, es.size());
    }
}
