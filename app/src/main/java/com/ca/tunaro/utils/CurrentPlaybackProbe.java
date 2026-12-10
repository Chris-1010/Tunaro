package com.ca.tunaro.utils;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ca.tunaro.activites.MainActivity;
import com.ca.tunaro.models.SongModel;
import com.ca.tunaro.search.SpotifyTracks;
import com.ca.tunaro.utils.CurrentPlaybackDecision.Decision;
import com.ca.tunaro.utils.DeviceSelection.DeviceRef;
import com.ca.tunaro.utils.DeviceSelection.ThisPhone;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import se.michaelthelin.spotify.model_objects.IPlaylistItem;
import se.michaelthelin.spotify.model_objects.miscellaneous.CurrentlyPlayingContext;
import se.michaelthelin.spotify.model_objects.specification.Track;

/**
 * Reads {@code GET /me/player} and the device list in parallel and classifies the result,
 * so the playback bar can show playback on another device before App Remote connects.
 * The result is delivered on the main thread.
 */
public final class CurrentPlaybackProbe {
    private static final String TAG = "CurrentPlaybackProbe";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private CurrentPlaybackProbe() {}

    /** Outcome of a successful {@link #run}. */
    public static final class Outcome {
        @NonNull public final Decision decision;
        /** The loaded track for OTHER_DEVICE, else null. */
        @Nullable public final SongModel song;
        public final long progressMs;
        public final boolean playing;
        /** The device check made alongside, or null if it failed. */
        @Nullable public final DeviceChecker.Result devices;
        @Nullable public final String deviceName;

        Outcome(@NonNull Decision decision, @Nullable SongModel song, long progressMs, boolean playing,
                @Nullable DeviceChecker.Result devices, @Nullable String deviceName) {
            this.decision = decision;
            this.song = song;
            this.progressMs = progressMs;
            this.playing = playing;
            this.devices = devices;
            this.deviceName = deviceName;
        }
    }

    /**
     * Runs the probe. {@code onDone} receives null when {@code /me/player} could not be read
     * (not signed in yet, or the request failed).
     */
    public static void run(@NonNull Context context, @NonNull Consumer<Outcome> onDone) {
        Context appContext = context.getApplicationContext();
        MainActivity main = MainActivity.getInstance();
        if (main == null || main.getSpotifyApi() == null) {
            MAIN.post(() -> onDone.accept(null));
            return;
        }
        Log.d(TAG, "API: getInformationAboutUsersCurrentPlayback");
        CompletableFuture<CurrentlyPlayingContext[]> playback = main.executeWithTokenRefresh(
                        () -> main.getSpotifyApi().getInformationAboutUsersCurrentPlayback().build())
                // Wrapped so a 204 (null) is told apart from a failure (null array).
                .handle((p, e) -> {
                    if (e != null) {
                        Log.w(TAG, "GET /me/player failed: " + e.getMessage());
                        return null;
                    }
                    return new CurrentlyPlayingContext[]{p};
                });
        CompletableFuture<DeviceChecker.Result> devices = new CompletableFuture<>();
        DeviceChecker.check(appContext, devices::complete);

        playback.thenCombine(devices, (read, deviceResult) -> read == null ? null
                        : classify(appContext, read[0], deviceResult))
                .whenComplete((outcome, e) -> {
                    if (e != null) Log.w(TAG, "Probe failed", e);
                    MAIN.post(() -> onDone.accept(e != null ? null : outcome));
                });
    }

    private static Outcome classify(Context context, @Nullable CurrentlyPlayingContext p,
                                    @Nullable DeviceChecker.Result deviceResult) {
        IPlaylistItem item = p != null ? p.getItem() : null;
        Track track = item instanceof Track ? (Track) item : null;
        DeviceRef active = p != null ? PlaybackDevices.toRef(p.getDevice()) : null;
        DeviceRef thisPhone = deviceResult != null && deviceResult.thisPhone.kind == ThisPhone.Kind.RESOLVED
                ? deviceResult.thisPhone.device : PlaybackDevices.getThisPhone(context);
        SongModel song = track != null ? SpotifyTracks.toSongModel(track) : null;
        Decision decision = CurrentPlaybackDecision.decide(p != null, song != null, active, thisPhone,
                PlaybackDevices.systemDeviceName(context));
        long progress = p != null && p.getProgress_ms() != null ? p.getProgress_ms() : 0;
        boolean playing = p != null && Boolean.TRUE.equals(p.getIs_playing());
        Log.d(TAG, "Current playback: " + (song != null ? "'" + song.getName() + "'" : "none")
                + " on " + (active != null ? active.name : "no device") + " -> " + decision);
        return new Outcome(decision, decision == Decision.OTHER_DEVICE ? song : null, progress, playing,
                deviceResult, active != null ? active.name : null);
    }
}
