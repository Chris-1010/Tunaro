package com.ca.tunaro.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.ca.tunaro.models.SongModel;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class SearchIndexTest {

    private static SongModel song(String id, String name, String artist, String album) {
        return new SongModel("spotify:track:" + id, name, artist, 1000,
                "spotify:track:" + id, null, 0, album, null);
    }

    private static PlaylistMembership live(String pl, long addedAt) {
        return new PlaylistMembership(pl, "img-" + pl, true, false, addedAt);
    }

    private static PlaylistMembership past(String pl, long addedAt) {
        return new PlaylistMembership(pl, "img-" + pl, false, false, addedAt);
    }

    /** Builder-style helper for the many entry variants the tests need. */
    private static final class E {
        String id, name, artist, album = "Album";
        List<PlaylistMembership> ms = new ArrayList<>();
        Long listened, annotated, snippetId;
        boolean notes, snippets;

        E(String id, String name, String artist) { this.id = id; this.name = name; this.artist = artist; }
        E album(String a) { album = a; return this; }
        E inPlaylist() { ms.add(live("p" + id, 1L)); return this; }
        E memberships(PlaylistMembership... m) { ms.addAll(Arrays.asList(m)); return this; }
        E listened(long t) { listened = t; return this; }
        E notes() { notes = true; return this; }
        E snippets() { snippets = true; return this; }
        E snippet(long id) { snippets = true; snippetId = id; return this; }
        E annotated(long t) { annotated = t; return this; }

        SearchEntry build() {
            return new SearchEntry(song(id, name, artist, album), Collections.singletonList(artist),
                    album, null, ms, listened, notes, snippets, annotated, snippetId);
        }
    }

    private static SearchIndex index(E... es) {
        List<SearchEntry> list = new ArrayList<>();
        for (E e : es) list.add(e.build());
        return new SearchIndex(list);
    }

    private static List<String> names(List<SearchResult> results) {
        List<String> out = new ArrayList<>();
        for (SearchResult r : results) out.add(r.getSong().getName());
        return out;
    }

    // ---- matching ----

    @Test
    public void everyTokenMustPrefixSomeWord() {
        SearchIndex idx = index(new E("1", "Bohemian Rhapsody", "Queen"));
        assertEquals(1, idx.search("bohem rhap", false, false).size());
        assertEquals(1, idx.search("rhap", false, false).size());
        assertEquals(0, idx.search("hemian", false, false).size());
        assertEquals(0, idx.search("bohem xyz", false, false).size());
    }

    @Test
    public void tokensMayMatchAcrossTitleArtistAndAlbum() {
        SearchIndex idx = index(new E("1", "Bohemian Rhapsody", "Queen").album("A Night at the Opera"));
        assertEquals(1, idx.search("queen bohem", false, false).size());
        assertEquals(1, idx.search("opera", false, false).size());
    }

    @Test
    public void matchingIgnoresCaseAndAccents() {
        SearchIndex idx = index(new E("1", "Café Del Mar", "Energy 52"), new E("2", "Halo", "Beyoncé"));
        assertEquals(Collections.singletonList("Café Del Mar"), names(idx.search("CAFE", false, false)));
        assertEquals(Collections.singletonList("Halo"), names(idx.search("beyonce", false, false)));
        assertEquals(Collections.singletonList("Halo"), names(idx.search("BEYONCÉ", false, false)));
    }

    @Test
    public void matchesAnyCreditedArtist() {
        SongModel s = song("1", "Under Pressure", "Queen", "Hot Space");
        SearchEntry e = new SearchEntry(s, Arrays.asList("Queen", "David Bowie"), "Hot Space",
                null, null, null, false, false, null);
        SearchIndex idx = new SearchIndex(Collections.singletonList(e));
        assertEquals(1, idx.search("bowie", false, false).size());
    }

    // ---- ordering ----

    @Test
    public void matchClassComesBeforeTier() {
        SearchIndex idx = index(
                new E("1", "Other Song", "Love Band").inPlaylist(),   // artist-only, tier 1
                new E("2", "Other", "X").album("Love Album"),         // album-only, tier 2
                new E("3", "Love Me", "Y"),                           // title, tier 2
                new E("4", "Love You", "Z").inPlaylist());            // title, tier 1
        List<SearchResult> r = idx.search("love", false, false);
        assertEquals(Arrays.asList("Love You", "Love Me", "Other Song", "Other"), names(r));
        assertEquals(SearchResult.MatchClass.TITLE, r.get(0).getMatchClass());
        assertEquals(1, r.get(0).getTier());
        assertEquals(2, r.get(1).getTier());
        assertEquals(SearchResult.MatchClass.OTHER, r.get(2).getMatchClass());
    }

    @Test
    public void titleStartingWithQueryBeatsWordInTitle() {
        SearchIndex idx = index(
                new E("1", "All You Need Is Love", "Beatles").listened(999),
                new E("2", "Love Story", "Taylor").listened(1));
        assertEquals(Arrays.asList("Love Story", "All You Need Is Love"),
                names(idx.search("love", false, false)));
    }

    @Test
    public void phraseInTitleBeatsScatteredTokens() {
        SearchIndex idx = index(
                new E("1", "Love Me Do Not", "A").listened(999), // "me do" not ... scattered for "do me"
                new E("2", "Hey Do Me Now", "B").listened(1));
        assertEquals(Arrays.asList("Hey Do Me Now", "Love Me Do Not"),
                names(idx.search("do me", false, false)));
    }

    @Test
    public void mostRecentListenBreaksTies() {
        SearchIndex idx = index(
                new E("1", "Love A", "x").listened(100),
                new E("2", "Love B", "x"),
                new E("3", "Love C", "x").listened(300));
        assertEquals(Arrays.asList("Love C", "Love A", "Love B"),
                names(idx.search("love", false, false)));
    }

    @Test
    public void alphabeticalBreaksRemainingTies() {
        SearchIndex idx = index(
                new E("1", "Love zebra", "x"),
                new E("2", "Love Apple", "x"),
                new E("3", "love Mango", "x"));
        assertEquals(Arrays.asList("Love Apple", "love Mango", "Love zebra"),
                names(idx.search("love", false, false)));
    }

    // ---- chips & empty query ----

    @Test
    public void emptyQueryWithoutChipReturnsNothing() {
        SearchIndex idx = index(new E("1", "A", "x").notes());
        assertTrue(idx.search("", false, false).isEmpty());
        assertTrue(idx.search("   ", false, false).isEmpty());
        assertTrue(idx.search(null, false, false).isEmpty());
    }

    @Test
    public void emptyQueryWithChipListsMostRecentlyAnnotatedFirst() {
        SearchIndex idx = index(
                new E("1", "Old", "x").notes().annotated(100),
                new E("2", "New", "x").notes().annotated(500),
                new E("3", "Undated", "x").snippets(),
                new E("4", "Plain", "x"));
        assertEquals(Arrays.asList("New", "Old"), names(idx.search("", true, false)));
        assertEquals(Collections.singletonList("Undated"), names(idx.search("", false, true)));
    }

    @Test
    public void snippetChipAloneListsNewestSnippetFirst() {
        SearchIndex idx = index(
                new E("1", "First", "x").snippet(3),
                new E("2", "Latest", "x").snippet(9),
                new E("3", "Middle", "x").snippet(5).notes().annotated(1),
                new E("4", "Noted Late", "x").notes().annotated(999));
        assertEquals(Arrays.asList("Latest", "Middle", "First"), names(idx.search("", false, true)));
    }

    @Test
    public void detailsChipOrdersByNoteRecencyIgnoringSnippets() {
        SearchIndex idx = index(
                new E("1", "Old Note New Snip", "x").notes().annotated(100).snippet(50),
                new E("2", "New Note Old Snip", "x").notes().annotated(500).snippet(1));
        assertEquals(Arrays.asList("New Note Old Snip", "Old Note New Snip"), names(idx.search("", true, false)));
    }

    @Test
    public void bothChipsOrderByNoteRecencyThenNewestSnippet() {
        SearchIndex idx = index(
                new E("1", "Same Time Old Snip", "x").notes().annotated(100).snippet(2),
                new E("2", "Same Time New Snip", "x").notes().annotated(100).snippet(8),
                new E("3", "Newest Note", "x").notes().annotated(300).snippet(1));
        assertEquals(Arrays.asList("Newest Note", "Same Time New Snip", "Same Time Old Snip"),
                names(idx.search("", true, true)));
    }

    @Test
    public void chipsCombineWithAnd() {
        SearchIndex idx = index(
                new E("1", "Song Notes", "x").notes(),
                new E("2", "Song Snips", "x").snippets(),
                new E("3", "Song Both", "x").notes().snippets(),
                new E("4", "Song None", "x"));
        assertEquals(Collections.singletonList("Song Both"), names(idx.search("", true, true)));
        assertEquals(Collections.singletonList("Song Both"), names(idx.search("song", true, true)));
        assertEquals(Arrays.asList("Song Both", "Song Notes"), names(idx.search("song", true, false)));
        assertEquals(4, idx.search("song", false, false).size());
    }

    // ---- row data ----

    @Test
    public void tierFollowsLiveMembershipOnly() {
        SearchEntry archivedLive = new E("1", "A", "x")
                .memberships(new PlaylistMembership("p", null, true, true, 1L)).build();
        SearchEntry pastOnly = new E("2", "B", "x").memberships(past("p", 1L)).build();
        assertEquals(1, archivedLive.getTier());
        assertEquals(2, pastOnly.getTier());
    }

    @Test
    public void membershipsOrderLiveByRecencyThenPast() {
        SearchEntry e = new E("1", "A", "x").memberships(
                past("old-past", 900L), live("older", 10L), live("newer", 20L),
                new PlaylistMembership("undated", null, true, false, null)).build();
        List<String> ids = new ArrayList<>();
        for (PlaylistMembership m : e.getMemberships()) ids.add(m.getPlaylistId());
        assertEquals(Arrays.asList("newer", "older", "undated", "old-past"), ids);
    }

    @Test
    public void resultCarriesRowData() {
        SearchIndex idx = index(new E("1", "Song", "x").inPlaylist().listened(42).notes());
        SearchResult r = idx.search("song", false, false).get(0);
        assertEquals(Long.valueOf(42), r.getLastListenedAt());
        assertTrue(r.hasNotes());
        assertFalse(r.hasSnippets());
        assertEquals(1, r.getMemberships().size());
        assertFalse(r.isSpotify());
    }

    // ---- mutation ----

    @Test
    public void markKnownAddsTierTwoEntryOnce() {
        SearchIndex idx = SearchIndex.empty();
        SongModel s = new SongModel("spotify:track:9", "Fresh Find", new String[]{"New Artist"},
                1000, "spotify:track:9", null);
        SearchEntry first = idx.markKnown(s);
        assertEquals(2, first.getTier());
        assertSame(first, idx.markKnown(s));
        assertEquals(1, idx.size());
        assertEquals(Collections.singletonList("Fresh Find"), names(idx.search("new art", false, false)));
    }

    @Test
    public void putReplacesExistingEntry() {
        SearchIndex idx = index(new E("1", "Song", "x"));
        idx.put(new E("1", "Song", "x").notes().build());
        assertEquals(1, idx.size());
        assertTrue(idx.get("spotify:track:1").hasNotes());
        assertNull(idx.get("spotify:track:404"));
    }

    // ---- speed ----

    @Test
    public void searchOverThousandsOfSongsIsFast() {
        List<SearchEntry> list = new ArrayList<>();
        String[] words = {"love", "night", "dance", "heart", "fire", "blue", "summer", "road", "light", "dream"};
        for (int i = 0; i < 6000; i++) {
            String name = words[i % 10] + " " + words[(i / 10) % 10] + " " + i;
            list.add(new E(String.valueOf(i), name, "Artist " + (i % 300)).album("Album " + (i % 700)).build());
        }
        SearchIndex idx = new SearchIndex(list);
        for (int i = 0; i < 50; i++) idx.search("lo", false, false); // warm up the JIT
        long start = System.nanoTime();
        int runs = 100;
        for (int i = 0; i < runs; i++) idx.search(i % 2 == 0 ? "lo ni" : "art", false, false);
        double avgMs = (System.nanoTime() - start) / 1e6 / runs;
        assertTrue("avg search took " + avgMs + "ms", avgMs < 15);
    }
}
