package com.ca.tunaro.search;

import com.ca.tunaro.models.SongModel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import se.michaelthelin.spotify.model_objects.specification.AlbumSimplified;
import se.michaelthelin.spotify.model_objects.specification.Image;
import se.michaelthelin.spotify.model_objects.specification.Track;

/** Turns Spotify search tracks into tier 3 rows and drops the ones already shown locally. */
public final class SpotifyTracks {
    private SpotifyTracks() {}

    /** Full SongModel from a Spotify track (album and ISRC included), or null for a track with no URI. */
    public static SongModel toSongModel(Track track) {
        if (track == null || track.getUri() == null) return null;
        AlbumSimplified a = track.getAlbum();
        Image[] images = a != null ? a.getImages() : null;
        String imageUrl = images != null && images.length > 0 ? images[0].getUrl() : null;
        SongModel.Album album = a != null ? new SongModel.Album(a.getId(), a.getName(),
                a.getAlbumType() != null ? a.getAlbumType().getType() : null, a.getReleaseDate(), imageUrl) : null;
        Boolean playable = track.getIsPlayable();
        return new SongModel(track.getUri(), track.getName(), track.getArtists(),
                track.getDurationMs() != null ? track.getDurationMs() : 0, track.getUri(),
                track.getPopularity() != null ? track.getPopularity() : 0, album, isrcOf(track), null,
                playable == null || playable);
    }

    public static String isrcOf(Track track) {
        if (track.getExternalIds() == null || track.getExternalIds().getExternalIds() == null) return null;
        return track.getExternalIds().getExternalIds().get("isrc");
    }

    /**
     * Tier 3 rows for {@code tracks}, in Spotify's order, minus any whose URI or ISRC is
     * already among {@code localResults} (ISRC variants included) or earlier in the list.
     */
    public static List<SearchResult> toResults(List<Track> tracks, Collection<SearchResult> localResults) {
        Set<String> uris = new HashSet<>();
        Set<String> isrcs = new HashSet<>();
        if (localResults != null) {
            for (SearchResult r : localResults) {
                uris.add(r.getUri());
                if (r.getEntry() != null) isrcs.addAll(r.getEntry().getIsrcs());
                else if (r.getSong().getIsrc() != null) isrcs.add(r.getSong().getIsrc());
            }
        }
        List<SearchResult> out = new ArrayList<>();
        if (tracks == null) return out;
        for (Track t : tracks) {
            SongModel song = toSongModel(t);
            if (song == null || !uris.add(song.getId())) continue;
            String isrc = song.getIsrc();
            if (isrc != null && !isrc.isEmpty() && !isrcs.add(isrc)) continue;
            out.add(SearchResult.spotify(song, t));
        }
        return out;
    }
}
