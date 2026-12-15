package com.ca.tunaro.search;


import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import se.michaelthelin.spotify.model_objects.specification.Track;
import com.ca.tunaro.services.SpotifySession;

/** {@link TrackSearcher} over the Web API's {@code searchTracks}, refreshing the token as needed. */
public final class SpotifyTrackSearcher implements TrackSearcher {

    @Override
    public CompletableFuture<List<Track>> search(String query, int limit) {
        SpotifySession session = SpotifySession.get();
        if (session.getSpotifyApi() == null) {
            CompletableFuture<List<Track>> failed = new CompletableFuture<>();
            failed.completeExceptionally(new IllegalStateException("Spotify API not ready"));
            return failed;
        }
        return session.executeWithTokenRefresh(() -> session.getSpotifyApi().searchTracks(query)
                        .market(com.neovisionaries.i18n.CountryCode.GB)
                        .limit(limit)
                        .build())
                .thenApply(paging -> paging == null || paging.getItems() == null
                        ? Collections.<Track>emptyList()
                        : Arrays.asList(paging.getItems()));
    }
}
