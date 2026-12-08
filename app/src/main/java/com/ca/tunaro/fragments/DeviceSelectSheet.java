package com.ca.tunaro.fragments;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.ca.tunaro.R;
import com.ca.tunaro.activites.MainActivity;
import com.ca.tunaro.managers.PlaybackManager;
import com.ca.tunaro.utils.DeviceSelection;
import com.ca.tunaro.utils.DeviceSelection.DeviceRef;
import com.ca.tunaro.utils.DeviceSelection.ThisPhone;
import com.ca.tunaro.utils.PlaybackDevices;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;

import java.util.ArrayList;
import java.util.List;

/**
 * Multi-select sheet for the user's playback devices. Lists the devices online now plus
 * stored devices that are offline (greyed, but can still be unticked to forget them). This phone is pinned at the
 * top, ticked and locked. Done saves; Cancel discards.
 */
public class DeviceSelectSheet extends BottomSheetDialogFragment {
    private static final String TAG = "DeviceSelectSheet";

    /** Implemented by the host Activity to refresh its summary after a save. */
    public interface OnDevicesSavedListener {
        void onDevicesSaved(@Nullable DeviceRef thisPhone);
    }

    private ViewGroup rowsContainer;
    private View progress;
    private TextView messageText;
    private MaterialButton doneButton;

    private final List<Row> rows = new ArrayList<>();
    private DeviceRef resolvedPhone;

    /** One selectable (non-phone) device row. */
    private static final class Row {
        final DeviceRef device;
        final MaterialCheckBox checkBox;

        Row(DeviceRef device, MaterialCheckBox checkBox) {
            this.device = device;
            this.checkBox = checkBox;
        }
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.sheet_select_devices, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        rowsContainer = view.findViewById(R.id.select_devices_rows);
        progress = view.findViewById(R.id.select_devices_progress);
        messageText = view.findViewById(R.id.select_devices_message);
        doneButton = view.findViewById(R.id.select_devices_done);
        MaterialButton cancelButton = view.findViewById(R.id.select_devices_cancel);

        cancelButton.setOnClickListener(v -> dismiss());
        doneButton.setOnClickListener(v -> save());

        loadDevices();
    }

    // Runs the action on the UI thread only while the sheet's view is still attached,
    // so a late Web API callback can't touch a dismissed sheet.
    private void runIfAlive(Runnable action) {
        Activity activity = getActivity();
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            if (isAdded() && getView() != null && !activity.isFinishing() && !activity.isDestroyed()) {
                action.run();
            }
        });
    }

    private void loadDevices() {
        MainActivity mainActivity = MainActivity.getInstance();
        if (mainActivity == null || mainActivity.getSpotifyApi() == null) {
            showRows(new ArrayList<>(), "Not connected to Spotify: showing saved devices only.");
            return;
        }
        Log.d(TAG, "API: getUsersAvailableDevices");
        mainActivity.executeWithTokenRefresh(() -> mainActivity.getSpotifyApi().getUsersAvailableDevices().build())
                .thenAccept(devices -> runIfAlive(() -> onDevicesLoaded(PlaybackDevices.toRefs(devices))))
                .exceptionally(throwable -> {
                    Log.e(TAG, "Failed to list devices", throwable);
                    runIfAlive(() -> showRows(new ArrayList<>(),
                            "Couldn't load online devices: showing saved devices only."));
                    return null;
                });
    }

    private void onDevicesLoaded(List<DeviceRef> online) {
        ThisPhone phone = PlaybackDevices.resolveThisPhone(requireContext(), online);
        if (phone.kind == ThisPhone.Kind.NEEDS_PICKER) {
            PlaybackDevices.showThisPhonePicker(requireActivity(), phone.candidates,
                    picked -> runIfAlive(() -> {
                        resolvedPhone = picked;
                        showRows(online, null);
                    }),
                    () -> runIfAlive(() -> showRows(online, null)));
            return;
        }
        resolvedPhone = phone.kind == ThisPhone.Kind.RESOLVED ? phone.device : null;
        showRows(online, null);
    }

    private void showRows(List<DeviceRef> online, @Nullable String message) {
        progress.setVisibility(View.GONE);
        if (message != null) {
            messageText.setText(message);
            messageText.setVisibility(View.VISIBLE);
        }
        rowsContainer.removeAllViews();
        rows.clear();

        if (resolvedPhone == null) resolvedPhone = PlaybackDevices.getThisPhone(requireContext());
        List<DeviceRef> stored = PlaybackDevices.getSelected(requireContext());

        if (resolvedPhone != null) {
            boolean phoneOnline = DeviceSelection.indexOfMatch(online, resolvedPhone) >= 0;
            MaterialCheckBox box = addRow(resolvedPhone.name, "(this phone)", !phoneOnline, true);
            box.setEnabled(false);
        }

        for (DeviceRef device : online) {
            if (DeviceSelection.matches(resolvedPhone, device)) continue;
            boolean ticked = DeviceSelection.indexOfMatch(stored, device) >= 0;
            rows.add(new Row(device, addRow(device.name, null, false, ticked)));
        }

        for (DeviceRef device : stored) {
            if (DeviceSelection.matches(resolvedPhone, device)) continue;
            if (DeviceSelection.indexOfMatch(online, device) >= 0) continue;
            rows.add(new Row(device, addRow(device.name, null, true, true)));
        }

        if (rows.isEmpty() && resolvedPhone == null) {
            messageText.setText(message != null ? message
                    : "No devices found. Open Spotify on a device and try again.");
            messageText.setVisibility(View.VISIBLE);
        }
        doneButton.setEnabled(true);
    }

    private MaterialCheckBox addRow(String name, @Nullable String tag, boolean offline, boolean checked) {
        MaterialCheckBox box = new MaterialCheckBox(requireContext());
        StringBuilder label = new StringBuilder(name != null ? name : "Unknown device");
        if (tag != null) label.append("  ").append(tag);
        if (offline) label.append("  · offline");
        box.setText(label);
        box.setChecked(checked);
        box.setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimension(R.dimen.text_body));
        box.setTextColor(ContextCompat.getColor(requireContext(),
                offline ? R.color.text_tertiary : R.color.text_primary));
        box.setButtonTintList(ColorStateList.valueOf(ContextCompat.getColor(requireContext(),
                offline ? R.color.text_tertiary : R.color.active)));
        int vertical = getResources().getDimensionPixelSize(R.dimen.space_xs);
        box.setPadding(box.getPaddingLeft(), vertical, box.getPaddingRight(), vertical);
        rowsContainer.addView(box, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private void save() {
        List<DeviceRef> selected = new ArrayList<>();
        for (Row row : rows) {
            if (row.checkBox.isChecked()) selected.add(new DeviceRef(row.device.id, row.device.name));
        }
        PlaybackDevices.setSelected(requireContext(), selected);
        // Re-classify the active device now, so ticking or unticking it wakes or parks the
        // queue without waiting for the next player-state check.
        PlaybackManager.getInstance().refreshDeviceState();
        if (getActivity() instanceof OnDevicesSavedListener) {
            ((OnDevicesSavedListener) getActivity()).onDevicesSaved(resolvedPhone);
        }
        dismiss();
    }
}
