package com.ca.tunaro.utils;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.ca.tunaro.utils.DeviceSelection.DeviceRef;
import com.ca.tunaro.utils.DeviceSelection.ThisPhone;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

import se.michaelthelin.spotify.model_objects.miscellaneous.Device;

/**
 * Stores the user's selected Spotify Connect devices and this phone's identity in
 * TunaroPrefs, applying the matching rules in {@link DeviceSelection}. This phone is
 * always selected, whether or not it appears in the stored list.
 */
public final class PlaybackDevices {

    private static final String PREFS_NAME = "TunaroPrefs";
    static final String KEY_SELECTED_DEVICES = "selected_devices";
    static final String KEY_THIS_PHONE = "this_phone_device";
    private static final String LEGACY_KEY_DEVICE_CHECK_ENABLED = "device_check_enabled";
    private static final String LEGACY_KEY_DEVICE_NAME = "device_name";

    private static final Object LOCK = new Object();

    private PlaybackDevices() {}

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** Converts a Web API device into the stored/matched form (keeps the type for phone detection). */
    @Nullable
    public static DeviceRef toRef(@Nullable Device device) {
        if (device == null) return null;
        return new DeviceRef(device.getId(), device.getName(), device.getType());
    }

    @NonNull
    public static List<DeviceRef> toRefs(@Nullable Device[] devices) {
        List<DeviceRef> out = new ArrayList<>();
        if (devices == null) return out;
        for (Device d : devices) {
            DeviceRef ref = toRef(d);
            if (ref != null) out.add(ref);
        }
        return out;
    }

    // region Stored selection

    /** The stored selected devices (this phone is implicit and not necessarily included). */
    @NonNull
    public static List<DeviceRef> getSelected(Context context) {
        synchronized (LOCK) {
            return DeviceSelection.listFromJson(prefs(context).getString(KEY_SELECTED_DEVICES, null));
        }
    }

    /** Replaces the stored selection. */
    public static void setSelected(Context context, @Nullable List<DeviceRef> devices) {
        synchronized (LOCK) {
            prefs(context).edit()
                    .putString(KEY_SELECTED_DEVICES, DeviceSelection.toJson(
                            devices != null ? devices : Collections.<DeviceRef>emptyList()))
                    .apply();
        }
    }

    /** The saved identity of this phone, or null if never resolved with certainty. */
    @Nullable
    public static DeviceRef getThisPhone(Context context) {
        synchronized (LOCK) {
            return DeviceSelection.deviceFromJson(prefs(context).getString(KEY_THIS_PHONE, null));
        }
    }

    public static void setThisPhone(Context context, @NonNull DeviceRef device) {
        synchronized (LOCK) {
            prefs(context).edit()
                    .putString(KEY_THIS_PHONE, DeviceSelection.deviceToJson(
                            new DeviceRef(device.id, device.name)))
                    .apply();
        }
    }

    /** Removes the prefs of the old single-device check. No migration is done. */
    public static void clearLegacyPrefs(Context context) {
        prefs(context).edit()
                .remove(LEGACY_KEY_DEVICE_CHECK_ENABLED)
                .remove(LEGACY_KEY_DEVICE_NAME)
                .apply();
    }

    // endregion

    // region This phone

    /** The phone's user-visible device name (Settings > About phone), or null. */
    @Nullable
    public static String systemDeviceName(Context context) {
        try {
            return Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Resolves this phone among the online devices, saving the identity when it is certain
     * (system-name match, or an id refresh of the saved answer). A NEEDS_PICKER result
     * means {@link #showThisPhonePicker} should be shown once.
     */
    @NonNull
    public static ThisPhone resolveThisPhone(Context context, @Nullable Device[] online) {
        return resolveThisPhone(context, toRefs(online));
    }

    @NonNull
    public static ThisPhone resolveThisPhone(Context context, @NonNull List<DeviceRef> online) {
        synchronized (LOCK) {
            ThisPhone result = DeviceSelection.resolveThisPhone(
                    online, systemDeviceName(context), getThisPhone(context));
            if (result.kind == ThisPhone.Kind.RESOLVED && result.shouldPersist) {
                setThisPhone(context, result.device);
            }
            return result;
        }
    }

    /**
     * The one-time "Which one is this phone?" picker. The answer is saved and then passed
     * to {@code onPicked}; dismissing without a choice calls {@code onCancelled}.
     */
    public static void showThisPhonePicker(@NonNull Activity activity, @NonNull List<DeviceRef> candidates,
                                           @NonNull Consumer<DeviceRef> onPicked,
                                           @Nullable Runnable onCancelled) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (candidates.isEmpty()) {
            if (onCancelled != null) onCancelled.run();
            return;
        }
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            labels[i] = candidates.get(i).name;
        }
        boolean[] picked = {false};
        new AlertDialog.Builder(activity)
                .setTitle("Which one is this phone?")
                .setItems(labels, (dialog, which) -> {
                    picked[0] = true;
                    DeviceRef choice = candidates.get(which);
                    setThisPhone(activity, choice);
                    onPicked.accept(choice);
                })
                .setNegativeButton("Cancel", null)
                .setOnDismissListener(dialog -> {
                    if (!picked[0] && onCancelled != null) onCancelled.run();
                })
                .show();
    }

    // endregion

    // region Selection checks

    /**
     * True if {@code device} is selected: this phone or a stored device. Uses only stored
     * state (the saved phone identity), so prefer {@link #isSelected(Context, Device, Device[])}
     * when the full device list is at hand.
     */
    public static boolean isSelected(Context context, @Nullable Device device) {
        DeviceRef live = toRef(device);
        if (live == null) return false;
        synchronized (LOCK) {
            List<DeviceRef> selected = getSelected(context);
            boolean result = DeviceSelection.isSelected(live, selected, getThisPhone(context));
            List<DeviceRef> single = Collections.singletonList(live);
            if (DeviceSelection.refreshIds(selected, single)) setSelected(context, selected);
            return result;
        }
    }

    /**
     * True if {@code device} is selected, resolving this phone from {@code online} (the
     * result of getUsersAvailableDevices). Refreshes stored ids on name-only matches.
     */
    public static boolean isSelected(Context context, @Nullable Device device, @Nullable Device[] online) {
        DeviceRef live = toRef(device);
        if (live == null) return false;
        List<DeviceRef> onlineRefs = toRefs(online);
        synchronized (LOCK) {
            ThisPhone phone = resolveThisPhone(context, onlineRefs);
            DeviceRef thisPhone = phone.kind == ThisPhone.Kind.RESOLVED ? phone.device : getThisPhone(context);
            List<DeviceRef> selected = getSelected(context);
            if (DeviceSelection.refreshIds(selected, onlineRefs)) setSelected(context, selected);
            return DeviceSelection.isSelected(live, selected, thisPhone);
        }
    }

    /**
     * Classifies {@code active} against the selected set, resolving this phone from
     * {@code online} (saving its identity when certain) and refreshing stored ids on
     * name-only matches. Returns this phone's resolution alongside.
     */
    @NonNull
    public static Classification classifyActive(Context context, @Nullable Device active,
                                                @Nullable Device[] online) {
        List<DeviceRef> onlineRefs = toRefs(online);
        synchronized (LOCK) {
            ThisPhone phone = resolveThisPhone(context, onlineRefs);
            List<DeviceRef> selected = getSelected(context);
            if (DeviceSelection.refreshIds(selected, onlineRefs)) setSelected(context, selected);
            DeviceSelection.ActiveState state = DeviceSelection.classifyActive(
                    toRef(active), selected, phone, getThisPhone(context));
            return new Classification(state, phone);
        }
    }

    /** Result of {@link #classifyActive}. */
    public static final class Classification {
        @NonNull public final DeviceSelection.ActiveState state;
        @NonNull public final ThisPhone thisPhone;

        Classification(@NonNull DeviceSelection.ActiveState state, @NonNull ThisPhone thisPhone) {
            this.state = state;
            this.thisPhone = thisPhone;
        }
    }

    // endregion
}
