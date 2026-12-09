package com.ca.tunaro.search;

import java.util.Comparator;

/** One playlist a known song is or was in, as a search row's playlist dot shows it. */
public final class PlaylistMembership {
    private final String playlistId;
    private final String imageUrl;
    private final boolean live;
    private final boolean archived;
    private final Long addedAt;

    public PlaylistMembership(String playlistId, String imageUrl, boolean live, boolean archived, Long addedAt) {
        this.playlistId = playlistId;
        this.imageUrl = imageUrl;
        this.live = live;
        this.archived = archived;
        this.addedAt = addedAt;
    }

    public String getPlaylistId() { return playlistId; }
    /** Playlist cover URL, or null when the playlist has no cached image. */
    public String getImageUrl() { return imageUrl; }
    /** True while the song is still in the playlist; false once removed (a past membership). */
    public boolean isLive() { return live; }
    public boolean isArchived() { return archived; }
    /** Epoch millis the song was added, or null when unknown. */
    public Long getAddedAt() { return addedAt; }

    /** Live first, each group most recently added first (unknown dates last), then by id. */
    public static final Comparator<PlaylistMembership> DISPLAY_ORDER = (a, b) -> {
        if (a.live != b.live) return a.live ? -1 : 1;
        int byDate = compareDesc(a.addedAt, b.addedAt);
        if (byDate != 0) return byDate;
        return String.valueOf(a.playlistId).compareTo(String.valueOf(b.playlistId));
    };

    /** Descending with nulls last. */
    static int compareDesc(Long a, Long b) {
        if (a == null) return b == null ? 0 : 1;
        if (b == null) return -1;
        return Long.compare(b, a);
    }
}
