package com.ca.tunaro.utils;

import android.app.Activity;
import android.util.Log;

import androidx.appcompat.app.AlertDialog;

import com.ca.tunaro.R;
import com.ca.tunaro.activites.MainActivity;
import com.ca.tunaro.managers.PlaybackManager;

import se.michaelthelin.spotify.model_objects.miscellaneous.Device;

/**
 * Lets the user pick which Spotify device playback should run on. Devices come from the
 * Web API's "available devices" endpoint; selecting one transfers playback there via the
 * Web API's transfer-playback endpoint.
 */
public class DeviceChooser {
    private static final String TAG = "DeviceChooser";

    public static void showDeviceChooser(Activity activity, MainActivity mainActivity) {
        if (mainActivity == null || mainActivity.getSpotifyApi() == null) {
            UiFeedback.show(activity, "Not connected to Spotify yet");
            return;
        }

        Log.d(TAG, "API: getUsersAvailableDevices");
        mainActivity.executeWithTokenRefresh(() -> mainActivity.getSpotifyApi().getUsersAvailableDevices().build())
                .thenAccept(devices -> runIfAlive(activity, () -> showDeviceDialog(activity, mainActivity, devices)))
                .exceptionally(throwable -> {
                    Log.e(TAG, "Failed to list devices", throwable);
                    runIfAlive(activity, () -> UiFeedback.show(activity, "Couldn't load devices",
                            R.string.retry, () -> showDeviceChooser(activity, mainActivity)));
                    return null;
                });
    }

    // Runs the action on the UI thread only if the Activity is still alive, avoiding
    // BadTokenException when an async callback returns after the screen is gone.
    private static void runIfAlive(Activity activity, Runnable action) {
        activity.runOnUiThread(() -> {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
                action.run();
            }
        });
    }

    private static void showDeviceDialog(Activity activity, MainActivity mainActivity, Device[] devices) {
        if (devices == null || devices.length == 0) {
            UiFeedback.show(activity, "No devices found. Open Spotify on a device and try again.");
            return;
        }

        String[] deviceLabels = new String[devices.length];
        int activeIndex = -1;
        for (int i = 0; i < devices.length; i++) {
            deviceLabels[i] = devices[i].getName();
            if (devices[i].getIs_active()) {
                deviceLabels[i] += " (Active)";
                activeIndex = i;
            }
        }

        new AlertDialog.Builder(activity)
                .setTitle("Choose Playback Device")
                .setSingleChoiceItems(deviceLabels, activeIndex, (dialog, which) -> {
                    transferPlayback(activity, devices[which]);
                    dialog.dismiss();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static void transferPlayback(Activity activity, Device device) {
        if (device.getIs_active()) {
            UiFeedback.show(activity, "Already playing on " + device.getName());
            return;
        }

        String deviceId = device.getId();
        if (deviceId == null) {
            UiFeedback.show(activity, "Couldn't switch to that device");
            return;
        }

        attemptTransfer(activity, device, deviceId);
    }

    private static void attemptTransfer(Activity activity, Device device, String deviceId) {
        DeviceChecker.transferPlayback(deviceId, true, new DeviceChecker.TransferCallback() {
            @Override
            public void onTransferred() {
                PlaybackManager.getInstance().refreshDeviceState();
                runIfAlive(activity, () -> UiFeedback.show(activity, "Playing on " + device.getName()));
            }

            @Override
            public void onFailed(Throwable error) {
                Log.e(TAG, "Transfer failed", error);
                runIfAlive(activity, () -> UiFeedback.show(activity,
                        "Couldn't switch to " + device.getName(), R.string.retry,
                        () -> attemptTransfer(activity, device, deviceId)));
            }
        });
    }
}
