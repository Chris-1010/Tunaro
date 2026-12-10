package com.ca.tunaro.utils;

import static org.junit.Assert.assertEquals;

import com.ca.tunaro.utils.CurrentPlaybackDecision.Decision;
import com.ca.tunaro.utils.DeviceSelection.DeviceRef;

import org.junit.Test;

public class CurrentPlaybackDecisionTest {

    private static final DeviceRef PHONE = new DeviceRef("p1", "Galaxy S21", "Smartphone");
    private static final DeviceRef OTHER_PHONE = new DeviceRef("p2", "Pixel", "Smartphone");
    private static final DeviceRef LAPTOP = new DeviceRef("c1", "Laptop", "Computer");

    @Test
    public void noContentIsIdle() {
        assertEquals(Decision.IDLE, CurrentPlaybackDecision.decide(false, false, null, PHONE, "Galaxy S21"));
    }

    @Test
    public void nonTrackItemIsUnknown() {
        assertEquals(Decision.UNKNOWN, CurrentPlaybackDecision.decide(true, false, LAPTOP, PHONE, null));
    }

    @Test
    public void missingDeviceIsUnknown() {
        assertEquals(Decision.UNKNOWN, CurrentPlaybackDecision.decide(true, true, null, PHONE, null));
    }

    @Test
    public void knownThisPhoneByIdIsThisPhone() {
        DeviceRef renamed = new DeviceRef("p1", "Renamed", "Smartphone");
        assertEquals(Decision.THIS_PHONE, CurrentPlaybackDecision.decide(true, true, renamed, PHONE, null));
    }

    @Test
    public void systemNameMatchIsThisPhoneEvenWhenUnidentified() {
        DeviceRef active = new DeviceRef("x", "galaxy s21 ", "Smartphone");
        assertEquals(Decision.THIS_PHONE, CurrentPlaybackDecision.decide(true, true, active, null, "Galaxy S21"));
    }

    @Test
    public void otherDeviceWithKnownPhone() {
        assertEquals(Decision.OTHER_DEVICE, CurrentPlaybackDecision.decide(true, true, LAPTOP, PHONE, "Galaxy S21"));
        assertEquals(Decision.OTHER_DEVICE, CurrentPlaybackDecision.decide(true, true, OTHER_PHONE, PHONE, null));
    }

    @Test
    public void unidentifiedPhoneLeavesItToAppRemote() {
        assertEquals(Decision.UNKNOWN, CurrentPlaybackDecision.decide(true, true, OTHER_PHONE, null, null));
    }

    @Test
    public void nonPhoneIsOtherDeviceEvenWhenPhoneUnidentified() {
        assertEquals(Decision.OTHER_DEVICE, CurrentPlaybackDecision.decide(true, true, LAPTOP, null, null));
    }
}
