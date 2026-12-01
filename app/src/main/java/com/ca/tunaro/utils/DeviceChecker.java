package com.ca.tunaro.utils;

import android.content.Context;
import android.util.Log;


import se.michaelthelin.spotify.SpotifyApi;
import se.michaelthelin.spotify.model_objects.miscellaneous.Device;

public class DeviceChecker {
    private static final String TAG = "DeviceChecker";

    public interface DeviceCheckCallback {
        void onDeviceCheckResult(boolean isCorrectDevice, String message);
        default void onDeviceWarningStateChanged(boolean showWarning) {}
    }

    // The old single-device check (device_check_enabled / device_name prefs) is retired in
    // favour of PlaybackDevices. Until the selected-device gating replaces this class, the
    // check always reports disabled.
    public static void checkPlaybackDevice(Context context, SpotifyApi spotifyApi, DeviceCheckCallback callback) {
        callback.onDeviceCheckResult(true, "Device check disabled");
        callback.onDeviceWarningStateChanged(false);
    }

    private static void doDeviceCheck(SpotifyApi spotifyApi, String expectedDeviceName, DeviceCheckCallback callback) {
        Log.d(TAG, "API: getUsersAvailableDevices");
        spotifyApi.getUsersAvailableDevices()
                .build()
                .executeAsync()
                .thenAccept(devices -> {
                    Device activeDevice = null;
                    for (Device device : devices) {
                        if (device.getIs_active()) {
                            activeDevice = device;
                            break;
                        }
                    }

                    if (activeDevice == null) {
                        // Use Handler to post to main thread
                        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                            callback.onDeviceCheckResult(true, "No active device found");
                            callback.onDeviceWarningStateChanged(false);
                        });
                        return;
                    }

                    boolean isCorrectDevice = activeDevice.getName().equalsIgnoreCase(expectedDeviceName);
                    String message = isCorrectDevice
                            ? "Playing on correct device: " + activeDevice.getName()
                            : "Playing on " + activeDevice.getName();

                    Log.d(TAG, message);

                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                        callback.onDeviceCheckResult(isCorrectDevice, message);
                        callback.onDeviceWarningStateChanged(!isCorrectDevice);
                    });
                })
                .exceptionally(throwable -> {
                    Log.e(TAG, "Error checking devices: " + throwable.getMessage());
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                        callback.onDeviceCheckResult(false, "Error checking devices: " + throwable.getMessage());
                        callback.onDeviceWarningStateChanged(false);
                    });
                    return null;
                });
    }

    public static boolean isDeviceCheckEnabled(Context context) {
        return false;
    }
}
