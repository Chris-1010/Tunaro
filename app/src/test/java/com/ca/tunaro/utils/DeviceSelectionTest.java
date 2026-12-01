package com.ca.tunaro.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.ca.tunaro.utils.DeviceSelection.DeviceRef;
import com.ca.tunaro.utils.DeviceSelection.ThisPhone;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class DeviceSelectionTest {

    private static DeviceRef phone(String id, String name) {
        return new DeviceRef(id, name, "Smartphone");
    }

    private static DeviceRef computer(String id, String name) {
        return new DeviceRef(id, name, "Computer");
    }

    // region matching

    @Test
    public void matchesById() {
        assertTrue(DeviceSelection.matches(new DeviceRef("a", "Laptop"), computer("a", "Renamed")));
    }

    @Test
    public void matchesByNameCaseInsensitive() {
        assertTrue(DeviceSelection.matches(new DeviceRef("old", "My Laptop"), computer("new", " my laptop ")));
    }

    @Test
    public void noMatchWhenIdAndNameDiffer() {
        assertFalse(DeviceSelection.matches(new DeviceRef("a", "Laptop"), computer("b", "Desktop")));
    }

    @Test
    public void nullOrEmptyFieldsNeverMatch() {
        assertFalse(DeviceSelection.matches(new DeviceRef(null, null), computer(null, null)));
        assertFalse(DeviceSelection.matches(new DeviceRef("", ""), computer("", "")));
        assertFalse(DeviceSelection.matches(null, computer("a", "x")));
    }

    @Test
    public void nameOnlyMatchDetected() {
        assertTrue(DeviceSelection.isNameOnlyMatch(new DeviceRef("old", "Laptop"), computer("new", "LAPTOP")));
        assertFalse(DeviceSelection.isNameOnlyMatch(new DeviceRef("same", "Laptop"), computer("same", "Laptop")));
    }

    @Test
    public void refreshIdsUpdatesNameOnlyMatches() {
        List<DeviceRef> stored = new ArrayList<>(Arrays.asList(
                new DeviceRef("old", "Laptop"), new DeviceRef("tv", "TV")));
        boolean changed = DeviceSelection.refreshIds(stored,
                Arrays.asList(computer("new", "laptop"), new DeviceRef("tv", "TV", "TV")));
        assertTrue(changed);
        assertEquals("new", stored.get(0).id);
        assertEquals("Laptop", stored.get(0).name);
        assertEquals("tv", stored.get(1).id);
    }

    @Test
    public void refreshIdsReportsNoChange() {
        List<DeviceRef> stored = new ArrayList<>(Collections.singletonList(new DeviceRef("a", "Laptop")));
        assertFalse(DeviceSelection.refreshIds(stored, Collections.singletonList(computer("a", "Laptop"))));
    }

    @Test
    public void isSelectedIncludesThisPhoneImplicitly() {
        DeviceRef thisPhone = new DeviceRef("p", "Pixel");
        assertTrue(DeviceSelection.isSelected(phone("p", "Pixel"), Collections.<DeviceRef>emptyList(), thisPhone));
        assertTrue(DeviceSelection.isSelected(computer("x", "laptop"),
                Collections.singletonList(new DeviceRef("old", "Laptop")), thisPhone));
        assertFalse(DeviceSelection.isSelected(computer("y", "Desktop"),
                Collections.singletonList(new DeviceRef("old", "Laptop")), thisPhone));
        assertFalse(DeviceSelection.isSelected(null, Collections.<DeviceRef>emptyList(), thisPhone));
    }

    // endregion

    // region this phone

    @Test
    public void systemNameWinsAndIsPersisted() {
        List<DeviceRef> online = Arrays.asList(phone("a", "Galaxy S21"), phone("b", "Chris's S21 Ultra"));
        ThisPhone r = DeviceSelection.resolveThisPhone(online, "chris's s21 ultra", phone("a", "Galaxy S21"));
        assertEquals(ThisPhone.Kind.RESOLVED, r.kind);
        assertEquals("b", r.device.id);
        assertTrue(r.shouldPersist);
    }

    @Test
    public void systemNameMatchNotPersistedWhenUnchanged() {
        DeviceRef d = phone("b", "S21");
        ThisPhone r = DeviceSelection.resolveThisPhone(Collections.singletonList(d), "S21", new DeviceRef("b", "S21"));
        assertEquals(ThisPhone.Kind.RESOLVED, r.kind);
        assertFalse(r.shouldPersist);
    }

    @Test
    public void savedAnswerUsedWhenOnline() {
        List<DeviceRef> online = Arrays.asList(phone("a", "Phone A"), phone("b", "Phone B"));
        ThisPhone r = DeviceSelection.resolveThisPhone(online, "Unrelated", new DeviceRef("b", "Phone B"));
        assertEquals(ThisPhone.Kind.RESOLVED, r.kind);
        assertEquals("b", r.device.id);
        assertFalse(r.shouldPersist);
    }

    @Test
    public void savedAnswerNameOnlyMatchRequestsPersist() {
        List<DeviceRef> online = Arrays.asList(phone("a", "Phone A"), phone("b2", "Phone B"));
        ThisPhone r = DeviceSelection.resolveThisPhone(online, null, new DeviceRef("b", "phone b"));
        assertEquals("b2", r.device.id);
        assertTrue(r.shouldPersist);
    }

    @Test
    public void soleSmartphoneResolvedButNotPersisted() {
        List<DeviceRef> online = Arrays.asList(computer("c", "Laptop"), phone("p", "Phone"));
        ThisPhone r = DeviceSelection.resolveThisPhone(online, "Something else", null);
        assertEquals(ThisPhone.Kind.RESOLVED, r.kind);
        assertEquals("p", r.device.id);
        assertFalse(r.shouldPersist);
    }

    @Test
    public void savedAnswerUsedWhenOfflineAndAmbiguous() {
        DeviceRef saved = new DeviceRef("me", "My Phone");
        List<DeviceRef> online = Arrays.asList(phone("a", "A"), phone("b", "B"));
        ThisPhone r = DeviceSelection.resolveThisPhone(online, null, saved);
        assertEquals(ThisPhone.Kind.RESOLVED, r.kind);
        assertSame(saved, r.device);
    }

    @Test
    public void severalPhonesNeedPicker() {
        List<DeviceRef> online = Arrays.asList(phone("a", "A"), computer("c", "Laptop"), phone("b", "B"));
        ThisPhone r = DeviceSelection.resolveThisPhone(online, "Nope", null);
        assertEquals(ThisPhone.Kind.NEEDS_PICKER, r.kind);
        assertNull(r.device);
        assertEquals(2, r.candidates.size());
        assertEquals("a", r.candidates.get(0).id);
        assertEquals("b", r.candidates.get(1).id);
    }

    @Test
    public void noPhonesIsUnknown() {
        ThisPhone r = DeviceSelection.resolveThisPhone(
                Collections.singletonList(computer("c", "Laptop")), null, null);
        assertEquals(ThisPhone.Kind.UNKNOWN, r.kind);
        assertEquals(ThisPhone.Kind.UNKNOWN, DeviceSelection.resolveThisPhone(null, null, null).kind);
    }

    // endregion

    // region JSON

    @Test
    public void listRoundTripsWithoutType() {
        List<DeviceRef> in = Arrays.asList(computer("a", "Laptop"), new DeviceRef(null, "TV"));
        String json = DeviceSelection.toJson(in);
        assertFalse(json.contains("Computer"));
        List<DeviceRef> out = DeviceSelection.listFromJson(json);
        assertEquals(2, out.size());
        assertEquals("a", out.get(0).id);
        assertEquals("Laptop", out.get(0).name);
        assertNull(out.get(1).id);
        assertEquals("TV", out.get(1).name);
    }

    @Test
    public void malformedListYieldsEmptyMutableList() {
        List<DeviceRef> out = DeviceSelection.listFromJson("{not json");
        assertTrue(out.isEmpty());
        out.add(new DeviceRef("a", "b"));
        assertTrue(DeviceSelection.listFromJson(null).isEmpty());
        assertTrue(DeviceSelection.listFromJson("").isEmpty());
    }

    @Test
    public void deviceRoundTrips() {
        DeviceRef d = DeviceSelection.deviceFromJson(DeviceSelection.deviceToJson(new DeviceRef("p", "Pixel")));
        assertEquals("p", d.id);
        assertEquals("Pixel", d.name);
        assertNull(DeviceSelection.deviceFromJson("garbage{"));
        assertNull(DeviceSelection.deviceFromJson(null));
    }

    // endregion
}
