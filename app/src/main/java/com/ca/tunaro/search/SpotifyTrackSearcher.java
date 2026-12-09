package com.ca.tunaro.search;

import com.ca.tunaro.activites.MainActivity;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import se.michaelthelin.spotify.model_objects.specification.Track;

/** {@link TrackSearcher} over the Web API's {@code searchTracks}, refreshing the token as needed. */
public final class SpotifyTrackSearcher implements TrackSearcher {

    @Override
    public CompletableFuture<List<Track>> search(String query, int limit) {
        MainActivity main = MainActivity.getInstance();
        if (main == null || main.getSpotifyApi() == null) {
            CompletableFuture<List<Track>> failed = new CompletableFuture<>();
            failed.completeExceptionally(new IllegalStateException("Spotify API not ready"));
            return failed;
        }
        return main.executeWithTokenRefresh(() -> main.getSpotifyApi().searchTracks(query)
                        .market(com.neovisionaries.i18n.CountryCode.GB)
                        .limit(limit)
                        .build())
                .thenApply(paging -> paging == null || paging.getItems() == null
                        ? Collections.<Track>emptyList()
                        : Arrays.asList(paging.getItems()));
    }
}
