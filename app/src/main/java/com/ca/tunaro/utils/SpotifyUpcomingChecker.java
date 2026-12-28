package com.ca.tunaro.utils;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;


import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import se.michaelthelin.spotify.model_objects.IPlaylistItem;
import se.michaelthelin.spotify.model_objects.specification.Context;
import com.ca.tunaro.services.SpotifySession;

/**
 * Asks the Web API what Spotify will play before the Tunaro queue gets its turn: the
 * player queue (which mixes user-queued and context items) and, when that queue is long,
 * the name of the context being played. Callbacks run on the main thread.
 */
public final class SpotifyUpcomingChecker {
    private static final String TAG = "SpotifyUpcoming";

    // The queue endpoint returns at most about this many items; a full page means the
    // real count is unknown, so the context name is shown instead of a number.
    public static final int QUEUE_CAP = 20;

    // Created on first use, so the pure helpers can be unit-tested without a Looper.
    private static final class Main {
        static final Handler HANDLER = new Handler(Looper.getMainLooper());
    }

    private SpotifyUpcomingChecker() {}

    /** What Spotify has lined up. */
    public static final class Upcoming {
        /**
         * Distinct items in Spotify's queue other than the playing track (user-queued and
         * context items together).
         */
        public final int count;
        /** True when the count reached {@link #QUEUE_CAP} and may be larger. */
        public final boolean capped;
        /** Name of the playing context (playlist, album, artist, show), if known. */
        @Nullable public final String contextName;

        Upcoming(int count, boolean capped, @Nullable String contextName) {
            this.count = count;
            this.capped = capped;
            this.contextName = contextName;
        }
    }

    /**
     * Queries Spotify's queue. {@code onResult} receives null when Spotify has nothing
     * upcoming or the check could not be made.
     */
    public static void check(@NonNull Consumer<Upcoming> onResult) {
        SpotifySession session = SpotifySession.get();
        if (session.getSpotifyApi() == null) {
            Main.HANDLER.post(() -> onResult.accept(null));
            return;
        }
        Log.d(TAG, "API: getTheUsersQueue");
        session.executeWithTokenRefresh(() -> session.getSpotifyApi().getTheUsersQueue().build())
                .thenCompose(queue -> {
                    List<IPlaylistItem> items = queue != null ? queue.getQueue() : null;
                    IPlaylistItem current = queue != null ? queue.getCurrentlyPlaying() : null;
                    String currentUri = current != null ? current.getUri() : null;
                    List<String> uris = new ArrayList<>();
                    if (items != null) {
                        for (IPlaylistItem item : items) {
                            uris.add(item != null ? item.getUri() : null);
                        }
                    }
                    Log.d(TAG, "queue: current=" + describe(current) + " items(" + uris.size()
                            + ")=" + describeAll(items));
                    // Spotify pads the queue with the playing track repeated, so only
                    // distinct other tracks count. A full page still means more may follow.
                    int count = countUpcoming(uris, currentUri);
                    boolean capped = uris.size() >= QUEUE_CAP;
                    if (count == 0) {
                        return CompletableFuture.completedFuture((Upcoming) null);
                    }
                    if (!capped) {
                        return CompletableFuture.completedFuture(new Upcoming(count, false, null));
                    }
                    return fetchContextName(session)
                            .exceptionally(t -> {
                                Log.w(TAG, "Context name lookup failed: " + t.getMessage());
                                return null;
                            })
                            .thenApply(name -> new Upcoming(count, true, name));
                })
                .thenAccept(upcoming -> {
                    Log.d(TAG, upcoming == null ? "Spotify has nothing upcoming"
                            : "Spotify upcoming: " + upcoming.count
                            + (upcoming.capped ? "+" : "") + " context=" + upcoming.contextName);
                    Main.HANDLER.post(() -> onResult.accept(upcoming));
                })
                .exceptionally(throwable -> {
                    Log.w(TAG, "Queue check failed: " + throwable.getMessage());
                    Main.HANDLER.post(() -> onResult.accept(null));
                    return null;
                });
    }

    /**
     * Number of distinct queue items other than the playing track. Null URIs are skipped.
     */
    public static int countUpcoming(@NonNull List<String> queueUris, @Nullable String currentUri) {
        Set<String> distinct = new LinkedHashSet<>();
        for (String uri : queueUris) {
            if (uri != null && !uri.equals(currentUri)) {
                distinct.add(uri);
            }
        }
        return distinct.size();
    }

    // Compact "id 'name'" for the debug log.
    private static String describe(@Nullable IPlaylistItem item) {
        if (item == null) return "none";
        String uri = item.getUri();
        String id = uri != null ? uri.substring(uri.lastIndexOf(':') + 1) : "?";
        return id + " '" + item.getName() + "'";
    }

    private static String describeAll(@Nullable List<IPlaylistItem> items) {
        if (items == null) return "[]";
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(describe(items.get(i)));
        }
        return sb.append(']').toString();
    }

    // Name of the context in the current playback, or null when there is none.
    private static CompletableFuture<String> fetchContextName(SpotifySession session) {
        return session.executeWithTokenRefresh(
                        () -> session.getSpotifyApi().getInformationAboutUsersCurrentPlayback().build())
                .thenCompose(playback -> {
                    Context context = playback != null ? playback.getContext() : null;
                    String uri = context != null ? context.getUri() : null;
                    if (uri == null) return CompletableFuture.completedFuture(null);
                    String[] parts = uri.split(":");
                    if (parts.length < 3) return CompletableFuture.completedFuture(null);
                    String type = parts[1];
                    String id = parts[parts.length - 1];
                    switch (type) {
                        case "playlist":
                            return session.executeWithTokenRefresh(
                                            () -> session.getSpotifyApi().getPlaylist(id).fields("name").build())
                                    .thenApply(p -> p != null ? p.getName() : null);
                        case "album":
                            return session.executeWithTokenRefresh(() -> session.getSpotifyApi().getAlbum(id).build())
                                    .thenApply(a -> a != null ? a.getName() : null);
                        case "artist":
                            return session.executeWithTokenRefresh(() -> session.getSpotifyApi().getArtist(id).build())
                                    .thenApply(a -> a != null ? a.getName() : null);
                        case "show":
                            return session.executeWithTokenRefresh(() -> session.getSpotifyApi().getShow(id).build())
                                    .thenApply(s -> s != null ? s.getName() : null);
                        default:
                            return CompletableFuture.completedFuture(null);
                    }
                });
    }
}
