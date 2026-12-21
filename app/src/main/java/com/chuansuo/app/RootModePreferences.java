package com.chuansuo.app;

import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.DialogFragment;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;

import com.chuansuo.root.RootAccessProbe;
import com.chuansuo.root.RootCompatibility;
import com.chuansuo.root.RootModeManager;
import com.chuansuo.root.RootMockLocationClient;
import com.chuansuo.utils.AppUtils;

/** 设置页的运行模式、设备检查和本机系统设置。 */
public final class RootModePreferences {
    private RootModePreferences() {}

    static void bind(FragmentSettings screen) {
        RootModeManager manager = RootModeManager.get(screen.requireContext());
        SwitchPreferenceCompat mode = screen.findPreference("setting_root_mode");
        Preference device = screen.findPreference("setting_root_device");
        Preference access = screen.findPreference("setting_root_access");
        Preference marker = screen.findPreference("setting_root_mock_status");
        marker.setOnPreferenceClickListener(pref -> {
            if (manager.state().getValue().needsMockCleanup()) manager.useNormalMode();
            else new ModuleDialog().show(screen.getChildFragmentManager(), "root_module");
            return true;
        });
        Preference system = screen.findPreference("setting_root_system");
        SwitchPreferenceCompat developer = screen.findPreference("setting_root_developer_options");
        Preference mockApp = screen.findPreference("setting_root_mock_app");
        developer.setOnPreferenceChangeListener((pref, value) -> {
            if (!manager.state().getValue().isVerified()) return false;
            manager.setCloseDeveloperOptions(Boolean.TRUE.equals(value));
            return true;
        });
        mockApp.setOnPreferenceClickListener(pref -> {
            openDeveloperSettings(screen);
            return true;
        });
        screen.getViewLifecycleOwner().getLifecycle().addObserver((LifecycleEventObserver) (owner, event) -> {
            if (event == Lifecycle.Event.ON_RESUME && system.isVisible()) refreshMockApp(mockApp);
        });
        device.setSummary(deviceSummary(manager.compatibility));
        device.setOnPreferenceClickListener(pref -> {
            new DetailsDialog().show(screen.getChildFragmentManager(), "root_device");
            return true;
        });
        mode.setOnPreferenceChangeListener((pref, value) -> {
            if (Boolean.TRUE.equals(value)) {
                new RequestDialog().show(screen.getChildFragmentManager(), "root_request");
                // 等授权检查通过后再更新开关。
                return false;
            }
            manager.useNormalMode();
            AppUtils.DisplayToast(screen.requireContext(), screen.getString(manager.state().getValue().needsMockCleanup()
                    ? R.string.root_marker_disable_failed : R.string.root_disabled));
            return true;
        });
        access.setOnPreferenceClickListener(pref -> {
            if (manager.state().getValue().checking) manager.useNormalMode();
            else new RequestDialog().show(screen.getChildFragmentManager(), "root_request");
            return true;
        });
        manager.state().observe(screen.getViewLifecycleOwner(), state -> {
            mode.setChecked(state.rootSelected);
            mode.setEnabled(manager.compatibility == RootCompatibility.SUPPORTED && !state.checking
                    && !state.needsMockCleanup());
            if (state.needsMockCleanup()) mode.setSummary(R.string.root_marker_disable_failed);
            else if (state.checking) mode.setSummary(R.string.root_waiting);
            else if (!state.rootSelected) mode.setSummary(R.string.root_normal);
            else mode.setSummary(state.lastResult == RootAccessProbe.Result.GRANTED
                    ? (state.isMockMarkerHidden() ? R.string.root_enabled : R.string.root_module_required)
                    : R.string.root_selected_unverified);
            marker.setVisible(state.rootSelected || state.needsMockCleanup());
            marker.setSummary(state.needsMockCleanup() ? R.string.root_marker_disable_failed
                    : state.checking ? R.string.root_waiting
                    : !state.isVerified() ? R.string.root_marker_unverified
                    : state.mockStatus == RootMockLocationClient.Status.ACTIVE ? R.string.root_marker_active
                    : state.mockStatus == RootMockLocationClient.Status.ERROR ? R.string.root_marker_error
                    : R.string.root_marker_unavailable);
            access.setVisible(state.checking || state.rootSelected || state.lastResult != null);
            access.setTitle(state.checking ? R.string.root_cancel_title : R.string.root_access_title);
            access.setSummary(state.checking ? R.string.root_cancel_detail : statusSummary(state.lastResult));
            system.setVisible(state.isVerified());
            developer.setChecked(state.closeDeveloperOptions);
            if (state.isVerified()) refreshMockApp(mockApp);
        });
    }

    private static void refreshMockApp(Preference mockApp) {
        // 只能确认本应用是否获准模拟定位，不能据此判定系统未选择其他应用。
        mockApp.setSummary(AppUtils.isAllowMockLocation(mockApp.getContext())
                ? R.string.root_mock_selected : R.string.root_mock_not_selected);
    }

    private static void openDeveloperSettings(FragmentSettings screen) {
        try {
            screen.startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            try {
                screen.startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (ActivityNotFoundException | SecurityException blocked) {
                AppUtils.DisplayToast(screen.requireContext(), screen.getString(R.string.root_mock_unavailable));
            }
        }
    }

    private static int statusSummary(RootAccessProbe.Result result) {
        if (result == null) return R.string.root_unverified;
        switch (result) {
            case GRANTED: return R.string.root_granted;
            case DENIED: return R.string.root_denied;
            case UNAVAILABLE: return R.string.root_unavailable;
            case TIMEOUT: return R.string.root_timeout;
            default: return R.string.root_error;
        }
    }

    private static int deviceSummary(RootCompatibility status) {
        switch (status) {
            case SUPPORTED: return R.string.root_device_supported;
            case OTHER_ANDROID: return R.string.root_device_android;
            case OTHER_ABI: return R.string.root_device_abi;
            default: return R.string.root_device_model;
        }
    }

    public static final class RequestDialog extends DialogFragment {
        @NonNull @Override public Dialog onCreateDialog(Bundle savedInstanceState) {
            RootModeManager manager = RootModeManager.get(requireContext());
            return new AlertDialog.Builder(requireContext())
                    .setTitle(manager.state().getValue().rootSelected
                            ? R.string.root_retry_title : R.string.root_request_title)
                    .setMessage(R.string.root_request_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.root_request_action, (dialog, which) -> manager.requestAccess())
                    .create();
        }
    }

    public static final class DetailsDialog extends DialogFragment {
        @NonNull @Override public Dialog onCreateDialog(Bundle savedInstanceState) {
            String summary = getString(deviceSummary(RootCompatibility.current()));
            String details = getString(R.string.root_device_detail, summary, Build.BRAND, Build.MODEL,
                    Build.DEVICE, Build.VERSION.RELEASE, Build.VERSION.SDK_INT, String.join(", ", Build.SUPPORTED_ABIS));
            return new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.root_device_title)
                    .setMessage(details)
                    .setPositiveButton(android.R.string.ok, null)
                    .create();
        }
    }

    public static final class ModuleDialog extends DialogFragment {
        @NonNull @Override public Dialog onCreateDialog(Bundle savedInstanceState) {
            return new AlertDialog.Builder(requireContext())
                    .setTitle(R.string.root_marker_title)
                    .setMessage(R.string.root_module_instructions)
                    .setPositiveButton(android.R.string.ok, null)
                    .create();
        }
    }
}
