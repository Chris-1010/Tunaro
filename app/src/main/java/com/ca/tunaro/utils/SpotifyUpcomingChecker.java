package com.ca.tunaro.utils;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ca.tunaro.activites.MainActivity;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import se.michaelthelin.spotify.model_objects.IPlaylistItem;
import se.michaelthelin.spotify.model_objects.specification.Context;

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

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private SpotifyUpcomingChecker() {}

    /** What Spotify has lined up. */
    public static final class Upcoming {
        /** Items in Spotify's queue (user-queued and context items together). */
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
        MainActivity main = MainActivity.getInstance();
        if (main == null || main.getSpotifyApi() == null) {
            MAIN.post(() -> onResult.accept(null));
            return;
        }
        Log.d(TAG, "API: getTheUsersQueue");
        main.executeWithTokenRefresh(() -> main.getSpotifyApi().getTheUsersQueue().build())
                .thenCompose(queue -> {
                    List<IPlaylistItem> items = queue != null ? queue.getQueue() : null;
                    int count = items != null ? items.size() : 0;
                    if (count == 0) {
                        return CompletableFuture.completedFuture((Upcoming) null);
                    }
                    if (count < QUEUE_CAP) {
                        return CompletableFuture.completedFuture(new Upcoming(count, false, null));
                    }
                    return fetchContextName(main)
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
                    MAIN.post(() -> onResult.accept(upcoming));
                })
                .exceptionally(throwable -> {
                    Log.w(TAG, "Queue check failed: " + throwable.getMessage());
                    MAIN.post(() -> onResult.accept(null));
                    return null;
                });
    }

    // Name of the context in the current playback, or null when there is none.
    private static CompletableFuture<String> fetchContextName(MainActivity main) {
        return main.executeWithTokenRefresh(
                        () -> main.getSpotifyApi().getInformationAboutUsersCurrentPlayback().build())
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
                            return main.executeWithTokenRefresh(
                                            () -> main.getSpotifyApi().getPlaylist(id).fields("name").build())
                                    .thenApply(p -> p != null ? p.getName() : null);
                        case "album":
                            return main.executeWithTokenRefresh(() -> main.getSpotifyApi().getAlbum(id).build())
                                    .thenApply(a -> a != null ? a.getName() : null);
                        case "artist":
                            return main.executeWithTokenRefresh(() -> main.getSpotifyApi().getArtist(id).build())
                                    .thenApply(a -> a != null ? a.getName() : null);
                        case "show":
                            return main.executeWithTokenRefresh(() -> main.getSpotifyApi().getShow(id).build())
                                    .thenApply(s -> s != null ? s.getName() : null);
                        default:
                            return CompletableFuture.completedFuture(null);
                    }
                });
    }
}
