package com.ca.tunaro.search;

import com.ca.tunaro.models.SongModel;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * Assembles {@link SearchEntry} objects from the raw rows of a handful of bulk queries
 * (see {@code DatabaseHelper#loadSearchEntries}). Kept free of Android types so it can be
 * unit tested; stored timestamp strings are parsed here. Not thread-safe: use one builder
 * per load.
 */
public final class SearchIndexBuilder {

    private static final class SongRow {
        final String uri, name, isrc, albumId, albumName, albumType, releaseDate, coverUrl, createdAt;
        final int durationMs, popularity;
        final boolean playable;

        SongRow(String uri, String name, int durationMs, int popularity, String isrc, boolean playable,
                String albumId, String albumName, String albumType, String releaseDate, String coverUrl,
                String createdAt) {
            this.uri = uri; this.name = name; this.durationMs = durationMs; this.popularity = popularity;
            this.isrc = isrc; this.playable = playable; this.albumId = albumId; this.albumName = albumName;
            this.albumType = albumType; this.releaseDate = releaseDate; this.coverUrl = coverUrl;
            this.createdAt = createdAt;
        }
    }

    private final Map<String, SongRow> songs = new LinkedHashMap<>();
    private final Map<String, List<String>> artists = new HashMap<>();
    private final Map<String, List<PlaylistMembership>> memberships = new HashMap<>();
    private final Map<String, Long> lastListen = new HashMap<>();
    private final Map<String, Long> noteTimes = new HashMap<>();
    private final Set<String> withNotes = new HashSet<>();
    private final Map<String, Long> latestSnippetIds = new HashMap<>();
    private final Map<String, Set<String>> isrcsByUri = new HashMap<>();

    private final SimpleDateFormat utcMillis = utc("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'");
    private final SimpleDateFormat utcSeconds = utc("yyyy-MM-dd'T'HH:mm:ss'Z'");
    private final SimpleDateFormat noteFormat = new SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.US);

    private static SimpleDateFormat utc(String pattern) {
        SimpleDateFormat f = new SimpleDateFormat(pattern, Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        f.setLenient(false);
        return f;
    }

    /** One {@code songs} row joined with its album. */
    public SearchIndexBuilder addSong(String uri, String name, int durationMs, int popularity, String isrc,
                                      boolean playable, String albumId, String albumName, String albumType,
                                      String releaseDate, String coverUrl, String createdAt) {
        if (uri == null || name == null) return this;
        songs.put(uri, new SongRow(uri, name, durationMs, popularity, isrc, playable, albumId, albumName,
                albumType, releaseDate, coverUrl, createdAt));
        return this;
    }

    /** Call in credit order (song_artists.position ascending). */
    public SearchIndexBuilder addArtist(String uri, String artistName) {
        if (uri == null || artistName == null) return this;
        List<String> list = artists.get(uri);
        if (list == null) artists.put(uri, list = new ArrayList<>());
        list.add(artistName);
        return this;
    }

    /** One {@code song_playlists} row joined with its playlist; a null {@code removedAt} is live. */
    public SearchIndexBuilder addMembership(String uri, String playlistId, String imageUrl, boolean archived,
                                            String addedAt, String removedAt) {
        if (uri == null || playlistId == null) return this;
        List<PlaylistMembership> list = memberships.get(uri);
        if (list == null) memberships.put(uri, list = new ArrayList<>());
        list.add(new PlaylistMembership(playlistId, imageUrl, removedAt == null, archived, parseUtc(addedAt)));
        return this;
    }

    /** The latest {@code listen_history} timestamp (UTC ISO-8601) for a song. */
    public SearchIndexBuilder setLastListen(String uri, String utcTimestamp) {
        Long t = parseUtc(utcTimestamp);
        if (uri != null && t != null) {
            Long prev = lastListen.get(uri);
            if (prev == null || t > prev) lastListen.put(uri, t);
        }
        return this;
    }

    /** A note's {@code timestamp} ("dd-MM-yyyy HH:mm", device local time). Call per note or per song. */
    public SearchIndexBuilder addNote(String uri, String localTimestamp) {
        if (uri == null) return this;
        withNotes.add(uri);
        Long t = parseNoteTime(localTimestamp);
        if (t != null) {
            Long prev = noteTimes.get(uri);
            if (prev == null || t > prev) noteTimes.put(uri, t);
        }
        return this;
    }

    /** One {@code song_snippets} id (or the song's MAX id); the highest per song is kept. */
    public SearchIndexBuilder addSnippet(String uri, long snippetId) {
        if (uri == null) return this;
        Long prev = latestSnippetIds.get(uri);
        if (prev == null || snippetId > prev) latestSnippetIds.put(uri, snippetId);
        return this;
    }

    /** One {@code song_isrc_links} row. */
    public SearchIndexBuilder addIsrcLink(String isrc, String uri) {
        if (isrc == null || uri == null) return this;
        Set<String> set = isrcsByUri.get(uri);
        if (set == null) isrcsByUri.put(uri, set = new HashSet<>());
        set.add(isrc);
        return this;
    }

    public List<SearchEntry> build() {
        List<SearchEntry> out = new ArrayList<>(songs.size());
        for (SongRow r : songs.values()) {
            List<String> names = artists.get(r.uri);
            String[] nameArray = names != null ? names.toArray(new String[0]) : new String[0];
            String primary = nameArray.length > 0 ? nameArray[0] : null;
            SongModel song = new SongModel(r.uri, r.name, primary, nameArray, r.durationMs, r.uri,
                    r.coverUrl, r.popularity, r.albumId, r.albumName, r.albumType, r.releaseDate,
                    r.isrc, r.playable, r.createdAt);
            out.add(new SearchEntry(song, names, r.albumName, isrcsByUri.get(r.uri),
                    memberships.get(r.uri), lastListen.get(r.uri),
                    withNotes.contains(r.uri), latestSnippetIds.containsKey(r.uri), noteTimes.get(r.uri),
                    latestSnippetIds.get(r.uri)));
        }
        return out;
    }

    Long parseUtc(String ts) {
        if (ts == null || ts.isEmpty()) return null;
        try {
            return utcMillis.parse(ts).getTime();
        } catch (ParseException e) {
            try {
                return utcSeconds.parse(ts).getTime();
            } catch (ParseException e2) {
                return null;
            }
        }
    }

    Long parseNoteTime(String ts) {
        if (ts == null || ts.isEmpty()) return null;
        try {
            return noteFormat.parse(ts).getTime();
        } catch (ParseException e) {
            return null;
        }
    }
}
