package com.ca.tunaro.utils;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Pure matching rules for the user's selected Spotify Connect devices and for
 * identifying "this phone". No Android dependencies, so it runs under plain JUnit;
 * {@link PlaybackDevices} wraps it with SharedPreferences storage.
 *
 * <p>Device ids from the Web API are not stable over time, so a stored device matches
 * a live one if its id matches OR its name matches (case-insensitive). On a name-only
 * match the stored id should be refreshed ({@link #refreshIds}).
 */
public final class DeviceSelection {

    /** Spotify's device type string for phones. */
    public static final String TYPE_SMARTPHONE = "Smartphone";

    private static final Gson GSON = new Gson();
    private static final Type LIST_TYPE = new TypeToken<List<DeviceRef>>() {}.getType();

    private DeviceSelection() {}

    /** A device as stored or as seen online. {@code type} is not persisted. */
    public static final class DeviceRef {
        @SerializedName("id")
        public final String id;
        @SerializedName("name")
        public final String name;
        public final transient String type;

        public DeviceRef(String id, String name) {
            this(id, name, null);
        }

        public DeviceRef(String id, String name, String type) {
            this.id = id;
            this.name = name;
            this.type = type;
        }

        public DeviceRef withId(String newId) {
            return new DeviceRef(newId, name, type);
        }

        public boolean isSmartphone() {
            return type != null && TYPE_SMARTPHONE.equalsIgnoreCase(type);
        }

        @Override
        public String toString() {
            return "DeviceRef{" + id + ", " + name + ", " + type + "}";
        }
    }

    /** Outcome of resolving which online device is the phone Tunaro runs on. */
    public static final class ThisPhone {
        public enum Kind {
            /** {@link #device} is this phone. */
            RESOLVED,
            /** Several phones, none identifiable: ask the user once via the picker. */
            NEEDS_PICKER,
            /** Nothing to go on (e.g. no phones online and no saved answer). */
            UNKNOWN
        }

        public final Kind kind;
        /** This phone when RESOLVED, otherwise null. */
        public final DeviceRef device;
        /** True when {@link #device} should be saved as this phone's identity. */
        public final boolean shouldPersist;
        /** Phones to offer in the picker when NEEDS_PICKER, otherwise empty. */
        public final List<DeviceRef> candidates;

        private ThisPhone(Kind kind, DeviceRef device, boolean shouldPersist, List<DeviceRef> candidates) {
            this.kind = kind;
            this.device = device;
            this.shouldPersist = shouldPersist;
            this.candidates = candidates;
        }

        static ThisPhone resolved(DeviceRef device, boolean persist) {
            return new ThisPhone(Kind.RESOLVED, device, persist, Collections.<DeviceRef>emptyList());
        }

        static ThisPhone needsPicker(List<DeviceRef> candidates) {
            return new ThisPhone(Kind.NEEDS_PICKER, null, false, Collections.unmodifiableList(candidates));
        }

        static ThisPhone unknown() {
            return new ThisPhone(Kind.UNKNOWN, null, false, Collections.<DeviceRef>emptyList());
        }
    }

    /** True if {@code stored} refers to the same device as {@code live} (id OR case-insensitive name). */
    public static boolean matches(DeviceRef stored, DeviceRef live) {
        if (stored == null || live == null) return false;
        if (stored.id != null && !stored.id.isEmpty() && stored.id.equals(live.id)) return true;
        return namesMatch(stored.name, live.name);
    }

    /** True if {@code stored} matches {@code live} by name alone, with a different id. */
    public static boolean isNameOnlyMatch(DeviceRef stored, DeviceRef live) {
        if (stored == null || live == null) return false;
        boolean idMatch = stored.id != null && !stored.id.isEmpty() && stored.id.equals(live.id);
        return !idMatch && namesMatch(stored.name, live.name);
    }

    static boolean namesMatch(String a, String b) {
        if (a == null || b == null) return false;
        String ta = a.trim();
        String tb = b.trim();
        return !ta.isEmpty() && ta.equalsIgnoreCase(tb);
    }

    /** Index of the first stored device matching {@code live}, or -1. */
    public static int indexOfMatch(List<DeviceRef> stored, DeviceRef live) {
        if (stored == null) return -1;
        for (int i = 0; i < stored.size(); i++) {
            if (matches(stored.get(i), live)) return i;
        }
        return -1;
    }

    /**
     * Updates, in place, the ids of stored devices that match a live device by name only.
     * Returns true if anything changed (so the caller knows to persist).
     */
    public static boolean refreshIds(List<DeviceRef> stored, List<DeviceRef> live) {
        if (stored == null || live == null) return false;
        boolean changed = false;
        for (int i = 0; i < stored.size(); i++) {
            DeviceRef s = stored.get(i);
            for (DeviceRef l : live) {
                if (isNameOnlyMatch(s, l) && l.id != null && !l.id.isEmpty()) {
                    stored.set(i, s.withId(l.id));
                    changed = true;
                    break;
                }
            }
        }
        return changed;
    }

    /**
     * Identifies this phone among the online devices. Order:
     * <ol>
     *   <li>the device named like the system device name (persisted, as it is certain);</li>
     *   <li>an online device matching the saved answer;</li>
     *   <li>the sole Smartphone-type device (not persisted: a different phone could be
     *       the only one online while this phone's Spotify is closed);</li>
     *   <li>the saved answer, even if offline;</li>
     *   <li>several phones online: the one-time picker; otherwise unknown.</li>
     * </ol>
     */
    public static ThisPhone resolveThisPhone(List<DeviceRef> online, String systemDeviceName, DeviceRef saved) {
        List<DeviceRef> devices = online != null ? online : Collections.<DeviceRef>emptyList();

        for (DeviceRef d : devices) {
            if (namesMatch(d.name, systemDeviceName)) {
                boolean changed = saved == null || !Objects.equals(saved.name, d.name)
                        || !Objects.equals(saved.id, d.id);
                return ThisPhone.resolved(d, changed);
            }
        }

        if (saved != null) {
            for (DeviceRef d : devices) {
                if (matches(saved, d)) {
                    // Persist only when the id needs refreshing after a name-only match.
                    return ThisPhone.resolved(d, isNameOnlyMatch(saved, d));
                }
            }
        }

        List<DeviceRef> phones = new ArrayList<>();
        for (DeviceRef d : devices) {
            if (d.isSmartphone()) phones.add(d);
        }
        if (phones.size() == 1) return ThisPhone.resolved(phones.get(0), false);

        if (saved != null) return ThisPhone.resolved(saved, false);

        if (phones.size() > 1) return ThisPhone.needsPicker(phones);
        return ThisPhone.unknown();
    }

    /**
     * True if {@code live} is a selected device: this phone (always selected) or a
     * match in the stored list.
     */
    public static boolean isSelected(DeviceRef live, List<DeviceRef> selected, DeviceRef thisPhone) {
        if (live == null) return false;
        if (matches(thisPhone, live)) return true;
        return indexOfMatch(selected, live) >= 0;
    }

    // region Queue gating

    /** How the currently active Spotify Connect device relates to the selected set. */
    public enum ActiveState {
        /** No device is active (nothing is playing anywhere). */
        NONE,
        /** A selected device (this phone or a stored one) is active. */
        SELECTED,
        /** A device outside the selected set is active. */
        NOT_SELECTED,
        /** Could be this phone, but this phone is not yet identified (picker pending). */
        UNKNOWN
    }

    /** What "play from Tunaro" should do before starting playback. */
    public enum PlayRoute {
        /** Play straight away on whatever device is active. */
        PLAY_HERE,
        /** Transfer playback to this phone first, then play. */
        TRANSFER,
        /** Ask which device is this phone, then play or transfer. */
        PICK_THIS_PHONE,
        /** This phone cannot be found among the online devices: give up. */
        FAIL
    }

    /**
     * Classifies the active device. {@code phone} is the result of {@link #resolveThisPhone};
     * when it is not RESOLVED, {@code savedThisPhone} (possibly null) stands in for this phone.
     * An unidentified phone that is one of the picker's candidates is UNKNOWN rather than
     * NOT_SELECTED, since it may well be this phone.
     */
    public static ActiveState classifyActive(DeviceRef active, List<DeviceRef> selected,
                                             ThisPhone phone, DeviceRef savedThisPhone) {
        if (active == null) return ActiveState.NONE;
        DeviceRef thisPhone = phone != null && phone.kind == ThisPhone.Kind.RESOLVED
                ? phone.device : savedThisPhone;
        if (isSelected(active, selected, thisPhone)) return ActiveState.SELECTED;
        if (phone != null && phone.kind == ThisPhone.Kind.NEEDS_PICKER
                && indexOfMatch(phone.candidates, active) >= 0) {
            return ActiveState.UNKNOWN;
        }
        return ActiveState.NOT_SELECTED;
    }

    /**
     * Whether the Tunaro queue is dormant for a check outcome. {@code state} is null when the
     * check failed. Failed or UNKNOWN checks keep the last known answer ({@code lastKnown},
     * null if none), falling back to active.
     */
    public static boolean isDormant(ActiveState state, Boolean lastKnown) {
        if (state == ActiveState.NOT_SELECTED) return true;
        if (state == ActiveState.SELECTED || state == ActiveState.NONE) return false;
        return lastKnown != null && lastKnown;
    }

    /** The route for "play from Tunaro" given the active device and this phone's resolution. */
    public static PlayRoute playRoute(ActiveState state, ThisPhone phone) {
        if (state == null || state == ActiveState.NONE || state == ActiveState.SELECTED) {
            return PlayRoute.PLAY_HERE;
        }
        if (state == ActiveState.UNKNOWN) return PlayRoute.PICK_THIS_PHONE;
        if (phone == null) return PlayRoute.FAIL;
        switch (phone.kind) {
            case RESOLVED:
                return phone.device != null && phone.device.id != null && !phone.device.id.isEmpty()
                        ? PlayRoute.TRANSFER : PlayRoute.FAIL;
            case NEEDS_PICKER:
                return PlayRoute.PICK_THIS_PHONE;
            default:
                return PlayRoute.FAIL;
        }
    }

    // endregion

    public static String toJson(List<DeviceRef> devices) {
        return GSON.toJson(devices != null ? devices : Collections.<DeviceRef>emptyList(), LIST_TYPE);
    }

    /** Parses a stored list; malformed or empty input yields an empty, mutable list. */
    public static List<DeviceRef> listFromJson(String json) {
        List<DeviceRef> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        try {
            List<DeviceRef> parsed = GSON.fromJson(json, LIST_TYPE);
            if (parsed != null) {
                for (DeviceRef d : parsed) {
                    if (d != null && (d.id != null || d.name != null)) out.add(d);
                }
            }
        } catch (JsonParseException e) {
            // Corrupt value: fall through with an empty list.
        }
        return out;
    }

    public static String deviceToJson(DeviceRef device) {
        return device == null ? null : GSON.toJson(device);
    }

    public static DeviceRef deviceFromJson(String json) {
        if (json == null || json.trim().isEmpty()) return null;
        try {
            DeviceRef d = GSON.fromJson(json, DeviceRef.class);
            return d != null && (d.id != null || d.name != null) ? d : null;
        } catch (JsonParseException e) {
            return null;
        }
    }
}
