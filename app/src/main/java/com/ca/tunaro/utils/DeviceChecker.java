package com.ca.tunaro.utils;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ca.tunaro.activites.MainActivity;
import com.ca.tunaro.utils.DeviceSelection.ActiveState;
import com.ca.tunaro.utils.DeviceSelection.ThisPhone;
import com.google.gson.JsonArray;

import java.util.function.Consumer;

import se.michaelthelin.spotify.model_objects.miscellaneous.Device;

/**
 * Web API side of the selected-device gating: finds the active Spotify Connect device and
 * classifies it against the selected set, and transfers playback with retries. All
 * callbacks run on the main thread.
 */
public final class DeviceChecker {
    private static final String TAG = "DeviceChecker";

    // Transferring playback occasionally fails on the first attempt; retry a couple of times
    // before giving up.
    public static final int MAX_TRANSFER_ATTEMPTS = 3;
    public static final long RETRY_DELAY_MS = 600;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private DeviceChecker() {}

    /** Outcome of a successful {@link #check}. */
    public static final class Result {
        @NonNull public final ActiveState state;
        /** The active device, or null when nothing is active. */
        @Nullable public final Device active;
        @NonNull public final Device[] online;
        @NonNull public final ThisPhone thisPhone;

        Result(@NonNull ActiveState state, @Nullable Device active, @NonNull Device[] online,
               @NonNull ThisPhone thisPhone) {
            this.state = state;
            this.active = active;
            this.online = online;
            this.thisPhone = thisPhone;
        }

        @Nullable
        public String activeName() {
            return active != null ? active.getName() : null;
        }
    }

    public interface TransferCallback {
        void onTransferred();

        void onFailed(@Nullable Throwable error);
    }

    /**
     * Queries the available devices and classifies the active one. {@code onResult} receives
     * null when the check could not be made (not signed in yet, or the request failed).
     */
    public static void check(@NonNull Context context, @NonNull Consumer<Result> onResult) {
        Context appContext = context.getApplicationContext();
        MainActivity main = MainActivity.getInstance();
        if (main == null || main.getSpotifyApi() == null) {
            MAIN.post(() -> onResult.accept(null));
            return;
        }
        Log.d(TAG, "API: getUsersAvailableDevices");
        main.executeWithTokenRefresh(() -> main.getSpotifyApi().getUsersAvailableDevices().build())
                .thenAccept(devices -> {
                    Device[] online = devices != null ? devices : new Device[0];
                    Device active = null;
                    for (Device d : online) {
                        if (d != null && Boolean.TRUE.equals(d.getIs_active())) {
                            active = d;
                            break;
                        }
                    }
                    PlaybackDevices.Classification c =
                            PlaybackDevices.classifyActive(appContext, active, online);
                    Result result = new Result(c.state, active, online, c.thisPhone);
                    Log.d(TAG, "Active device: " + result.activeName() + " -> " + c.state);
                    MAIN.post(() -> onResult.accept(result));
                })
                .exceptionally(throwable -> {
                    Log.w(TAG, "Device check failed: " + throwable.getMessage());
                    MAIN.post(() -> onResult.accept(null));
                    return null;
                });
    }

    /**
     * Transfers playback to {@code deviceId}, retrying up to {@link #MAX_TRANSFER_ATTEMPTS}
     * times {@link #RETRY_DELAY_MS} apart. {@code play} asks the target to start playing.
     */
    public static void transferPlayback(@NonNull String deviceId, boolean play,
                                        @NonNull TransferCallback callback) {
        JsonArray deviceIds = new JsonArray();
        deviceIds.add(deviceId);
        attemptTransfer(deviceIds, play, callback, 1);
    }

    private static void attemptTransfer(JsonArray deviceIds, boolean play, TransferCallback callback,
                                        int attempt) {
        MainActivity main = MainActivity.getInstance();
        if (main == null || main.getSpotifyApi() == null) {
            MAIN.post(() -> callback.onFailed(null));
            return;
        }
        Log.d(TAG, "API: transferUsersPlayback -> " + deviceIds + " (attempt " + attempt + "/"
                + MAX_TRANSFER_ATTEMPTS + ")");
        main.executeWithTokenRefresh(
                        () -> main.getSpotifyApi().transferUsersPlayback(deviceIds).play(play).build())
                .thenRun(() -> MAIN.post(callback::onTransferred))
                .exceptionally(throwable -> {
                    Log.w(TAG, "Transfer attempt " + attempt + " failed: " + throwable.getMessage());
                    if (attempt < MAX_TRANSFER_ATTEMPTS) {
                        MAIN.postDelayed(() -> attemptTransfer(deviceIds, play, callback, attempt + 1),
                                RETRY_DELAY_MS);
                    } else {
                        MAIN.post(() -> callback.onFailed(throwable));
                    }
                    return null;
                });
    }
}
