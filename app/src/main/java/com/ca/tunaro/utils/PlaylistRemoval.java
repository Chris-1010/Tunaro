package com.ca.tunaro.utils;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Works out which URIs to send to Spotify when removing a song (and its other versions) from a
 * playlist.
 *
 * Playlist items are fetched with {@code market=from_token}, so Spotify relinks a track that is
 * unavailable in the user's market to a playable version: the item then reports the relinked URI,
 * and the URI actually stored in the playlist only appears as {@code linked_from}. A DELETE sent
 * with the relinked URI matches nothing and still succeeds, leaving the song in the playlist.
 * Removal must therefore send the stored URI.
 */
public final class PlaylistRemoval {

    private PlaylistRemoval() {}

    /** One playlist item: the URI Spotify reported, and the stored URI when it was relinked. */
    public static final class Item {
        final String uri;
        final String linkedFromUri;

        public Item(String uri, String linkedFromUri) {
            this.uri = uri;
            this.linkedFromUri = linkedFromUri;
        }
    }

    /** What to remove: URIs to send to Spotify, and URIs whose local links to mark removed. */
    public static final class Plan {
        public final Set<String> spotifyUris = new LinkedHashSet<>();
        public final Set<String> localUris = new LinkedHashSet<>();
    }

    /**
     * Matches items against the song's version URIs, through either the reported or the stored
     * URI. Each match contributes its stored URI to {@link Plan#spotifyUris} and both URIs to
     * {@link Plan#localUris}.
     */
    public static Plan plan(Iterable<Item> items, Collection<String> versionUris) {
        Set<String> versions = new HashSet<>(versionUris);
        Plan plan = new Plan();
        for (Item item : items) {
            if (item.uri == null) continue;
            boolean matches = versions.contains(item.uri)
                    || (item.linkedFromUri != null && versions.contains(item.linkedFromUri));
            if (!matches) continue;
            String stored = item.linkedFromUri != null ? item.linkedFromUri : item.uri;
            plan.spotifyUris.add(stored);
            plan.localUris.add(item.uri);
            plan.localUris.add(stored);
        }
        return plan;
    }
}
