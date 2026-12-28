package com.ca.tunaro.search;

import com.ca.tunaro.models.SongModel;

import java.util.Collections;
import java.util.List;

import se.michaelthelin.spotify.model_objects.specification.Track;

/** One search row: a local index hit (tier 1/2) or a Spotify catalogue hit (tier 3). */
public final class SearchResult {
    /** Live membership in any playlist, archived included. */
    public static final int TIER_PLAYLIST = 1;
    /** Any other known song. */
    public static final int TIER_KNOWN = 2;
    /** Spotify catalogue result, not stored locally. */
    public static final int TIER_SPOTIFY = 3;

    public enum MatchClass {
        /** At least one query token matched a word of the title. */
        TITLE,
        /** Only artist/album words matched. */
        OTHER,
        /** No query (chip-only listing) or a Spotify result. */
        NONE
    }

    private final SearchEntry entry;
    private final SongModel song;
    private final Track track;
    private final int tier;
    private final MatchClass matchClass;
    final int strength;

    SearchResult(SearchEntry entry, MatchClass matchClass, int strength) {
        this.entry = entry;
        this.song = entry.getSong();
        this.track = null;
        this.tier = entry.getTier();
        this.matchClass = matchClass;
        this.strength = strength;
    }

    private SearchResult(SongModel song, Track track) {
        this.entry = null;
        this.song = song;
        this.track = track;
        this.tier = TIER_SPOTIFY;
        this.matchClass = MatchClass.NONE;
        this.strength = 0;
    }

    /** A tier 3 row. {@code track} is kept so persisting can store full album/artist data. */
    public static SearchResult spotify(SongModel song, Track track) {
        return new SearchResult(song, track);
    }

    public SongModel getSong() { return song; }
    public String getUri() { return song.getId(); }
    public int getTier() { return tier; }
    public boolean isSpotify() { return tier == TIER_SPOTIFY; }
    public MatchClass getMatchClass() { return matchClass; }
    /** Index entry for local rows; null for tier 3. */
    public SearchEntry getEntry() { return entry; }
    /** Spotify track for tier 3 rows; null for local rows. */
    public Track getTrack() { return track; }
    /** Epoch millis of the latest listen, or null (always null for tier 3). */
    public Long getLastListenedAt() { return entry != null ? entry.getLastListenedAt() : null; }
    /** Playlist dots in display order; empty for tier 3. */
    public List<PlaylistMembership> getMemberships() {
        return entry != null ? entry.getMemberships() : Collections.<PlaylistMembership>emptyList();
    }
    public boolean hasNotes() { return entry != null && entry.hasNotes(); }
    public boolean hasSnippets() { return entry != null && entry.hasSnippets(); }
}
