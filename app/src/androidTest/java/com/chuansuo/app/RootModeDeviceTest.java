package com.chuansuo.app;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import android.content.Context;
import android.os.SystemClock;

import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.chuansuo.root.RootCompatibility;
import com.chuansuo.root.RootModeManager;

import org.junit.Test;
import org.junit.runner.RunWith;

/** 仅在显式传入 -e verifyRootMode true 时运行，系统授权由设备使用者手动确认。 */
@RunWith(AndroidJUnit4.class)
public class RootModeDeviceTest {
    @Test
    public void requestAccessAndReturnToNormalMode() {
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("verifyRootMode")));
        assumeTrue(RootCompatibility.current() == RootCompatibility.SUPPORTED);
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        try (ActivityScenario<SettingsActivity> activity = ActivityScenario.launch(SettingsActivity.class)) {
            State initial = read(activity);
            assumeTrue(!initial.checked);
            assertTrue(initial.enabled);
            assertEquals(context.getString(R.string.root_device_supported), initial.device);
            try {
                requestAndVerify(activity, context);
                onView(withText(R.string.root_mode_title)).perform(click());
                assertFalse(read(activity).checked);
            } finally {
                activity.onActivity(screen -> RootModeManager.get(screen).useNormalMode());
            }
        }
    }

    static void requestAndVerify(ActivityScenario<SettingsActivity> activity, Context context) {
        int title = read(activity).checked ? R.string.root_access_title : R.string.root_mode_title;
        onView(withText(title)).perform(click());
        onView(withText(R.string.root_request_action)).inRoot(isDialog()).perform(click());
        long deadline = SystemClock.elapsedRealtime() + 27_000;
        State result = read(activity);
        while ((result.checking || !result.enabled) && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(100);
            result = read(activity);
        }
        assertTrue(result.access, result.checked);
        assertEquals(context.getString(R.string.root_granted), result.access);
    }

    private static State read(ActivityScenario<SettingsActivity> activity) {
        State state = new State();
        activity.onActivity(screen -> {
            FragmentSettings settings = (FragmentSettings) screen.getSupportFragmentManager()
                    .findFragmentById(R.id.settings);
            SwitchPreferenceCompat mode = settings.findPreference("setting_root_mode");
            Preference device = settings.findPreference("setting_root_device");
            Preference access = settings.findPreference("setting_root_access");
            state.checked = mode.isChecked();
            state.checking = RootModeManager.get(screen).state().getValue().checking;
            state.enabled = mode.isEnabled();
            state.device = String.valueOf(device.getSummary());
            state.access = String.valueOf(access.getSummary());
        });
        return state;
    }

    private static class State {
        boolean checked;
        boolean checking;
        boolean enabled;
        String device;
        String access;
    }
}
