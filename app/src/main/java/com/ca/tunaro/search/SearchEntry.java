package com.ca.tunaro.search;

import com.ca.tunaro.models.SongModel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A known song as the search index holds it: the song plus everything a result row
 * shows, and the pre-split words matching runs against. Immutable.
 */
public final class SearchEntry {
    private final SongModel song;
    private final List<String> artistNames;
    private final String albumName;
    private final Set<String> isrcs;
    private final List<PlaylistMembership> memberships;
    private final Long lastListenedAt;
    private final boolean hasNotes;
    private final boolean hasSnippets;
    private final Long annotatedAt;
    private final Long latestSnippetId;
    private final int tier;

    // Matching data, computed once at index-build time.
    final String titleJoined;
    final String[] titleWords;
    final String[] otherWords;
    final String sortTitle;

    /**
     * @param artistNames    every credited artist, in credit order (falls back to the song's
     *                       primary artist when null or empty)
     * @param albumName      album name, or null (falls back to the song's album name)
     * @param isrcs          ISRCs of the recording, including linked variants; may be null
     * @param memberships    playlist memberships in any order; stored in display order
     * @param lastListenedAt epoch millis of the latest listen, or null if never played
     * @param annotatedAt    epoch millis of the latest note, or null when unknown
     */
    public SearchEntry(SongModel song, List<String> artistNames, String albumName, Collection<String> isrcs,
                       List<PlaylistMembership> memberships, Long lastListenedAt,
                       boolean hasNotes, boolean hasSnippets, Long annotatedAt) {
        this(song, artistNames, albumName, isrcs, memberships, lastListenedAt, hasNotes, hasSnippets,
                annotatedAt, null);
    }

    /**
     * @param latestSnippetId highest {@code song_snippets.id} for the song, or null. Snippets
     *                        carry no timestamp; the AUTOINCREMENT id gives insertion order.
     */
    public SearchEntry(SongModel song, List<String> artistNames, String albumName, Collection<String> isrcs,
                       List<PlaylistMembership> memberships, Long lastListenedAt,
                       boolean hasNotes, boolean hasSnippets, Long annotatedAt, Long latestSnippetId) {
        this.song = song;
        List<String> artists = new ArrayList<>();
        if (artistNames != null) {
            for (String a : artistNames) if (a != null) artists.add(a);
        }
        if (artists.isEmpty() && song.getPrimaryArtist() != null) artists.add(song.getPrimaryArtist());
        this.artistNames = Collections.unmodifiableList(artists);
        this.albumName = albumName != null ? albumName : song.getAlbumName();
        Set<String> isrcSet = new HashSet<>();
        if (isrcs != null) {
            for (String i : isrcs) if (i != null && !i.isEmpty()) isrcSet.add(i);
        }
        if (song.getIsrc() != null && !song.getIsrc().isEmpty()) isrcSet.add(song.getIsrc());
        this.isrcs = Collections.unmodifiableSet(isrcSet);
        List<PlaylistMembership> ms = memberships != null ? new ArrayList<>(memberships) : new ArrayList<>();
        Collections.sort(ms, PlaylistMembership.DISPLAY_ORDER);
        this.memberships = Collections.unmodifiableList(ms);
        this.lastListenedAt = lastListenedAt;
        this.hasNotes = hasNotes;
        this.hasSnippets = hasSnippets;
        this.annotatedAt = annotatedAt;
        this.latestSnippetId = latestSnippetId;
        int t = SearchResult.TIER_KNOWN;
        for (PlaylistMembership m : ms) {
            if (m.isLive()) { t = SearchResult.TIER_PLAYLIST; break; }
        }
        this.tier = t;

        this.titleJoined = SearchText.joinedWords(song.getName());
        this.titleWords = SearchText.words(song.getName());
        List<String> other = new ArrayList<>();
        for (String a : artists) Collections.addAll(other, SearchText.words(a));
        Collections.addAll(other, SearchText.words(this.albumName));
        this.otherWords = other.toArray(new String[0]);
        this.sortTitle = SearchText.normalise(song.getName());
    }

    /** A bare known song: no playlists, listens or annotations (a freshly persisted tier 3 hit). */
    public static SearchEntry bare(SongModel song) {
        List<String> artists = song.getArtistArray() != null
                ? java.util.Arrays.asList(song.getArtistArray()) : null;
        return new SearchEntry(song, artists, song.getAlbumName(), null, null, null, false, false, null);
    }

    public SongModel getSong() { return song; }
    public String getUri() { return song.getId(); }
    public List<String> getArtistNames() { return artistNames; }
    public String getAlbumName() { return albumName; }
    public Set<String> getIsrcs() { return isrcs; }
    /** Live memberships first (most recently added first), then past ones. */
    public List<PlaylistMembership> getMemberships() { return memberships; }
    public Long getLastListenedAt() { return lastListenedAt; }
    public boolean hasNotes() { return hasNotes; }
    public boolean hasSnippets() { return hasSnippets; }
    public Long getAnnotatedAt() { return annotatedAt; }
    /** Highest snippet id (insertion order), or null when unknown or no snippets. */
    public Long getLatestSnippetId() { return latestSnippetId; }
    /** {@link SearchResult#TIER_PLAYLIST} with a live membership, else {@link SearchResult#TIER_KNOWN}. */
    public int getTier() { return tier; }
}
