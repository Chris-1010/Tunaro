package com.ca.tunaro.search;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import se.michaelthelin.spotify.model_objects.specification.Track;

/** One page of Spotify catalogue search. Abstracted so the controller can be tested offline. */
public interface TrackSearcher {
    CompletableFuture<List<Track>> search(String query, int limit);
}
