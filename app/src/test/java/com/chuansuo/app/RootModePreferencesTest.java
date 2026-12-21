package com.chuansuo.app;

import android.app.AppOpsManager;
import android.app.Application;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.MutableLiveData;
import androidx.preference.Preference;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;

import com.chuansuo.root.RootAccessProbe;
import com.chuansuo.root.RootModeManager;
import com.chuansuo.root.RootMockLocationClient;
import com.chuansuo.utils.AppUtils;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowBuild;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.util.ReflectionHelpers;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;
import static org.robolectric.util.ReflectionHelpers.ClassParameter.from;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 35)
public class RootModePreferencesTest {
    // 同一 SDK 的 Robolectric 用例可能复用静态实例，每条用例必须从独立进程状态启动。
    @Before @After public void clearProcessState() {
        ReflectionHelpers.setStaticField(RootModeManager.class, "instance", null);
    }

    private static void configureK60() {
        ShadowBuild.setModel("23013RK75C");
        ShadowBuild.setDevice("mondrian");
        ShadowBuild.setSupported64BitAbis(new String[]{"arm64-v8a"});
    }

    private static void grantRoot(RootModeManager manager) {
        grantRoot(manager, RootMockLocationClient.Status.ACTIVE);
    }

    private static void grantRoot(RootModeManager manager, RootMockLocationClient.Status mockStatus) {
        MutableLiveData<RootModeManager.State> state = ReflectionHelpers.getField(manager, "state");
        state.setValue(ReflectionHelpers.callConstructor(RootModeManager.State.class,
                from(boolean.class, true), from(boolean.class, false),
                from(RootAccessProbe.Result.class, RootAccessProbe.Result.GRANTED),
                from(boolean.class, state.getValue().closeDeveloperOptions),
                from(RootMockLocationClient.Status.class, mockStatus)));
    }

    @Test public void moduleStatusDoesNotConfuseRootGrantWithHiddenMarkers() {
        configureK60();
        try (ActivityController<SettingsActivity> screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            SettingsActivity activity = screen.get();
            FragmentSettings settings = settings(activity);
            RootModeManager manager = RootModeManager.get(activity);
            Preference marker = settings.findPreference("setting_root_mock_status");
            assertFalse(marker.isVisible());
            grantRoot(manager, RootMockLocationClient.Status.UNAVAILABLE);
            assertTrue(marker.isVisible());
            assertEquals(activity.getString(R.string.root_marker_unavailable), marker.getSummary());
            assertEquals(activity.getString(R.string.root_module_required),
                    settings.findPreference("setting_root_mode").getSummary());
            marker.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog instructions = (AlertDialog) ShadowDialog.getLatestDialog();
            TextView message = instructions.findViewById(android.R.id.message);
            assertTrue(message.getText().toString().contains("LSPosed"));
            instructions.dismiss();
            grantRoot(manager);
            assertEquals(activity.getString(R.string.root_marker_active), marker.getSummary());
            manager.useNormalMode();
            assertFalse(marker.isVisible());
        }
    }

    @Test public void unconfirmedDisableRemainsVisibleAndOffersRetryWithoutClaimingNormalMode() {
        configureK60();
        try (ActivityController<SettingsActivity> screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            SettingsActivity activity = screen.get();
            RootModeManager manager = RootModeManager.get(activity);
            MutableLiveData<RootModeManager.State> state = ReflectionHelpers.getField(manager, "state");
            state.setValue(ReflectionHelpers.callConstructor(RootModeManager.State.class,
                    from(boolean.class, false), from(boolean.class, false),
                    from(RootAccessProbe.Result.class, null), from(boolean.class, true),
                    from(RootMockLocationClient.Status.class, RootMockLocationClient.Status.DISABLE_FAILED)));
            FragmentSettings settings = settings(activity);
            Preference marker = settings.findPreference("setting_root_mock_status");
            assertTrue(marker.isVisible());
            assertFalse(settings.findPreference("setting_root_mode").isEnabled());
            assertEquals(activity.getString(R.string.root_marker_disable_failed), marker.getSummary());
            marker.performClick();
            assertFalse(marker.isVisible());
            assertFalse(manager.state().getValue().needsMockCleanup());
            assertTrue(settings.findPreference("setting_root_mode").isEnabled());
        }
    }

    @Test public void savedModeDoesNotAdvertiseVerifiedFeaturesOnColdStart() {
        configureK60();
        PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication())
                .edit().putBoolean("setting_root_mode", true).apply();
        try (ActivityController<SettingsActivity> screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            FragmentSettings settings = settings(screen.get());
            SwitchPreferenceCompat mode = settings.findPreference("setting_root_mode");
            assertTrue(mode.isChecked());
            assertEquals(screen.get().getString(R.string.root_selected_unverified), mode.getSummary());
            assertTrue(settings.findPreference("setting_root_access").isVisible());
            assertFalse(settings.findPreference("setting_root_system").isVisible());
        }
    }

    @Test public void phoneFeaturesFollowVerifiedRootAndTheDeveloperSwitchControlsItsOwnPreference() {
        configureK60();
        try (ActivityController<SettingsActivity> screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            FragmentSettings settings = settings(screen.get());
            RootModeManager manager = RootModeManager.get(screen.get());
            Preference system = settings.findPreference("setting_root_system");
            assertFalse(system.isVisible());
            grantRoot(manager);
            assertTrue(system.isVisible());
            SwitchPreferenceCompat developer = settings.findPreference("setting_root_developer_options");
            assertTrue(developer.isChecked());
            developer.performClick();
            assertFalse(developer.isChecked());
            assertFalse(manager.state().getValue().closeDeveloperOptions);
            assertTrue(manager.state().getValue().isVerified());
            manager.useNormalMode();
            assertFalse(system.isVisible());
        }
    }

    @Test public void mockAppOpIsReadOnlyAndRefreshesWhenReturningFromSystemSettings() {
        configureK60();
        try (ActivityController<SettingsActivity> screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            SettingsActivity activity = screen.get();
            AppOpsManager ops = activity.getSystemService(AppOpsManager.class);
            shadowOf(ops).setMode(AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(),
                    activity.getPackageName(), AppOpsManager.MODE_IGNORED);
            grantRoot(RootModeManager.get(activity));
            Preference mock = settings(activity).findPreference("setting_root_mock_app");
            assertFalse(mock instanceof SwitchPreferenceCompat);
            assertEquals(activity.getString(R.string.root_mock_not_selected), mock.getSummary());
            mock.performClick();
            Intent intent = shadowOf(activity).getNextStartedActivity();
            assertNotNull(intent);
            assertEquals(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS, intent.getAction());
            assertFalse(AppUtils.isAllowMockLocation(activity));

            screen.pause();
            shadowOf(ops).setMode(AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(),
                    activity.getPackageName(), AppOpsManager.MODE_ALLOWED);
            screen.resume();
            assertEquals(activity.getString(R.string.root_mock_selected), mock.getSummary());
            mock.performClick();
            assertTrue(AppUtils.isAllowMockLocation(activity));
        }
    }

    @Test public void k60ShowsDetailsAndAsksBeforeStartingAnyCheck() {
        configureK60();
        try (ActivityController<SettingsActivity> screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            SettingsActivity activity = screen.get();
            FragmentSettings settings = settings(activity);
            SwitchPreferenceCompat mode = settings.findPreference("setting_root_mode");
            Preference device = settings.findPreference("setting_root_device");
            assertTrue(mode.isEnabled());
            assertFalse(mode.isChecked());
            assertFalse(settings.findPreference("setting_root_access").isVisible());
            assertEquals(activity.getString(R.string.root_device_supported), device.getSummary());
            device.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog details = (AlertDialog) ShadowDialog.getLatestDialog();
            TextView message = details.findViewById(android.R.id.message);
            assertTrue(message.getText().toString().contains("23013RK75C"));
            details.dismiss();
            mode.performClick();
            shadowOf(Looper.getMainLooper()).idle();
            AlertDialog confirm = (AlertDialog) ShadowDialog.getLatestDialog();
            assertTrue(confirm.isShowing());
            assertFalse(mode.isChecked());
            confirm.getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse(mode.isChecked());
            RootModeManager.State state = RootModeManager.get(activity).state().getValue();
            assertFalse(state.checking);
            assertNull(state.lastResult);
        }
    }

    @Test @Config(sdk = 28)
    public void unsupportedDeviceKeepsNormalModeAndSettingsAvailable() {
        try (ActivityController<SettingsActivity> screen = Robolectric.buildActivity(SettingsActivity.class).setup()) {
            FragmentSettings settings = settings(screen.get());
            SwitchPreferenceCompat mode = settings.findPreference("setting_root_mode");
            assertFalse(mode.isEnabled());
            assertFalse(mode.isChecked());
            assertFalse(settings.findPreference("setting_root_system").isVisible());
            assertTrue(settings.findPreference("setting_root_device").isEnabled());
            assertTrue(settings.findPreference("setting_search_city").isEnabled());
        }
    }

    private FragmentSettings settings(SettingsActivity activity) {
        activity.getSupportFragmentManager().executePendingTransactions();
        return (FragmentSettings) activity.getSupportFragmentManager().findFragmentById(R.id.settings);
    }
}
