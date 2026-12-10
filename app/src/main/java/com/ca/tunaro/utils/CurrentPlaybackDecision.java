package com.ca.tunaro.utils;

import com.ca.tunaro.utils.DeviceSelection.DeviceRef;

/**
 * Pure classification of a Web API {@code GET /me/player} reading, used at launch and on
 * resume to fill the playback bar before App Remote reports anything.
 */
public final class CurrentPlaybackDecision {

    public enum Decision {
        /** 204 / no playback: Spotify is confirmed idle. */
        IDLE,
        /** Playing (or paused) on this phone: App Remote reports it, so leave it alone. */
        THIS_PHONE,
        /** A track is loaded on another device: show it in the bar straight away. */
        OTHER_DEVICE,
        /** Nothing usable (an episode, an ad, no device, or a phone that may be this one). */
        UNKNOWN
    }

    private CurrentPlaybackDecision() {}

    /**
     * @param hasPlayback      false for a 204 (nothing loaded anywhere)
     * @param hasTrack         true if the playing item is a music track with a URI
     * @param active           the device in the response, or null
     * @param knownThisPhone   this phone's identity when known (resolved or saved), else null
     * @param systemDeviceName the phone's system name, or null
     */
    public static Decision decide(boolean hasPlayback, boolean hasTrack, DeviceRef active,
                                  DeviceRef knownThisPhone, String systemDeviceName) {
        if (!hasPlayback) return Decision.IDLE;
        if (!hasTrack || active == null) return Decision.UNKNOWN;
        if (DeviceSelection.namesMatch(active.name, systemDeviceName)) return Decision.THIS_PHONE;
        if (knownThisPhone != null) {
            return DeviceSelection.matches(knownThisPhone, active) ? Decision.THIS_PHONE : Decision.OTHER_DEVICE;
        }
        // This phone is unidentified: another phone might be it, so App Remote decides.
        return active.isSmartphone() ? Decision.UNKNOWN : Decision.OTHER_DEVICE;
    }
}
