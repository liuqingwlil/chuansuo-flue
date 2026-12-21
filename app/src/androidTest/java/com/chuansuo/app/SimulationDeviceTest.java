package com.chuansuo.app;

import android.Manifest;
import android.app.AppOpsManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowManager;
import android.widget.SeekBar;

import androidx.core.location.LocationCompat;
import androidx.preference.PreferenceManager;
import androidx.preference.SwitchPreferenceCompat;
import androidx.test.core.app.ActivityScenario;
import androidx.test.espresso.action.GeneralSwipeAction;
import androidx.test.espresso.action.Press;
import androidx.test.espresso.action.Swipe;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.chuansuo.database.LibraryRepository;
import com.chuansuo.model.Coordinate;
import com.chuansuo.model.LibraryItem;
import com.chuansuo.root.RootCompatibility;
import com.chuansuo.root.RootMockLocationClient;
import com.chuansuo.root.RootModeManager;
import com.chuansuo.service.LocationSimulationService;
import com.chuansuo.simulation.RoutePlayer;
import com.chuansuo.utils.AppUtils;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;
import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;

/** 使用系统定位监听器验证模拟位置发布和停止后的真实定位恢复。开发：YH（定位服务引用调整） */
@RunWith(AndroidJUnit4.class)
public class SimulationDeviceTest {
    static final Coordinate FIRST_POSITION = new Coordinate(116.397123456789, 39.908123456789, 55);

    @Test
    public void homeRouteControlsPublishNodeAndSliderSeeksToSystemLocation() throws Exception {
        Context context = requireLocationTestDevice();
        assumeTrue("Accept the map privacy agreement on the test device first", AppConsent.isAccepted(context));
        LibraryItem route = new LibraryItem("地图播放测试", true);
        Coordinate node = new Coordinate(116.399, 39.909, 10, null, 0, "地图测试节点");
        route.points.add(FIRST_POSITION);
        route.points.add(node);
        route.points.add(new Coordinate(116.400, 39.907, 55, null, 1, ""));
        route.points.add(new Coordinate(116.402, 39.906, 55, null, 1, ""));
        long routeId;
        try (LibraryRepository db = new LibraryRepository(context)) {
            routeId = db.save(route);
        }
        LocationManager manager = context.getSystemService(LocationManager.class);
        BlockingQueue<Location> updates = new LinkedBlockingQueue<>();
        LocationListener listener = listenForGps(manager, updates);
        try (ActivityScenario<MainActivity> activity = ActivityScenario.launch(MainActivity.class)) {
            activity.onActivity(screen -> LocationSimulationService.startRoute(screen, routeId));
            awaitRouteState(RoutePlayer.State.RUNNING);
            onView(withId(R.id.map_pause_route)).perform(click());
            awaitRouteState(RoutePlayer.State.PAUSED);
            updates.clear();

            onView(withId(R.id.map_route_nodes)).perform(click());
            onView(withText(context.getString(R.string.map_route_named_node,
                    context.getString(R.string.map_route_node_number, 2), node.name))).perform(click());
            awaitPosition(updates, node);

            onView(withId(R.id.map_route_progress)).perform(new GeneralSwipeAction(Swipe.SLOW, view -> {
                SeekBar slider = (SeekBar) view;
                int[] origin = new int[2];
                slider.getLocationOnScreen(origin);
                float trackWidth = slider.getWidth() - slider.getPaddingLeft() - slider.getPaddingRight();
                return new float[]{origin[0] + slider.getPaddingLeft() + trackWidth * slider.getProgress() / slider.getMax(),
                        origin[1] + slider.getHeight() / 2f};
            }, view -> {
                int[] origin = new int[2];
                view.getLocationOnScreen(origin);
                return new float[]{origin[0] + view.getPaddingLeft(), origin[1] + view.getHeight() / 2f};
            }, Press.FINGER));
            awaitPosition(updates, FIRST_POSITION);
            assertEquals(RoutePlayer.State.PAUSED, LocationSimulationService.routePlayback().playback.state);
        } finally {
            manager.removeUpdates(listener);
            stopActiveSimulation(context);
            try (LibraryRepository db = new LibraryRepository(context)) {
                db.delete(routeId);
            }
        }
    }

    private static void awaitRouteState(RoutePlayer.State expected) {
        long deadline = SystemClock.elapsedRealtime() + 8000;
        while (SystemClock.elapsedRealtime() < deadline) {
            LocationSimulationService.RoutePlayback route = LocationSimulationService.routePlayback();
            if (route != null && route.playback.state == expected) return;
            SystemClock.sleep(50);
        }
        fail("Route did not reach " + expected + ". " + LocationSimulationService.status());
    }

    @Test
    public void fixedPositionAndReplacementReachSystemListenerWithOriginalCoordinates() throws Exception {
        Context context = requireLocationTestDevice();
        LocationManager manager = context.getSystemService(LocationManager.class);
        BlockingQueue<Location> updates = new LinkedBlockingQueue<>();
        Coordinate replacement = new Coordinate(139.691712345678, 35.689512345678, 16);

        try (ActivityScenario<WelcomeActivity> activity = ActivityScenario.launch(WelcomeActivity.class)) {
            LocationListener listener = listenForGps(manager, updates);
            try {
                activity.onActivity(screen -> assertTrue(LocationSimulationService.startPlace(screen, FIRST_POSITION)));
                Location initial = awaitPosition(updates, FIRST_POSITION);
                Location repeated = awaitPosition(updates, FIRST_POSITION);
                assertEquals(5f, initial.getAccuracy(), 0f);
                assertTrue(repeated.getElapsedRealtimeNanos() > initial.getElapsedRealtimeNanos());

                activity.onActivity(screen -> assertTrue(LocationSimulationService.startPlace(screen, replacement)));
                awaitPosition(updates, replacement);
                activity.onActivity(screen -> LocationSimulationService.control(screen, LocationSimulationService.ACTION_STOP, 0));
                assertNoMockUpdatesAfter(updates, awaitStopped(manager));
            } finally {
                manager.removeUpdates(listener);
                stopActiveSimulation(context);
            }
        }
    }

    @Test
    public void stoppingSimulationRestoresFreshSystemLocation() throws Exception {
        Context context = requireLocationTestDevice();
        LocationManager manager = context.getSystemService(LocationManager.class);
        BlockingQueue<Location> updates = new LinkedBlockingQueue<>();

        try (ActivityScenario<WelcomeActivity> activity = ActivityScenario.launch(WelcomeActivity.class)) {
            activity.onActivity(screen -> screen.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON));
            LocationListener listener = listenForGps(manager, updates);
            try {
                assumeTrue("This test requires a fresh system GPS fix before starting simulation",
                        awaitFreshSystemFix(updates, SystemClock.elapsedRealtimeNanos()) != null);

                activity.onActivity(screen -> assertTrue(LocationSimulationService.startPlace(screen, FIRST_POSITION)));
                awaitPosition(updates, FIRST_POSITION);
                activity.onActivity(screen -> LocationSimulationService.control(screen, LocationSimulationService.ACTION_STOP, 0));

                long stoppedAt = awaitStopped(manager);
                // 部分设备停止模拟后不会自动恢复原订阅，重新请求系统定位以验证恢复。
                manager.removeUpdates(listener);
                updates.clear();
                manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper());
                if (manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    manager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper());
                }
                Location restored = awaitFreshSystemFix(updates, stoppedAt);
                assertNotNull("No fresh system location arrived after requesting location again", restored);
                Log.i("SimulationDeviceTest", "Restored system location provider: " + restored.getProvider());
            } finally {
                manager.removeUpdates(listener);
                stopActiveSimulation(context);
            }
        }
    }

    /** 仅在显式传入 -e verifyK60Phone true 时验证 K60 的系统设置和定位发布。 */
    @Test
    public void k60PhoneReadingsAfterLeavingSettings() throws Exception {
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("verifyK60Phone")));
        assertEquals(RootCompatibility.SUPPORTED, RootCompatibility.current());
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(AppConsent.isAccepted(context));
        assertTrue(AppUtils.isAllowMockLocation(context));
        assertTrue(AppUtils.isLocationEnabled(context));
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION));
        assertEquals(LocationSimulationService.State.IDLE, LocationSimulationService.state());
        String original = developerOptions(context);
        Log.i("K60ModeProbe", "mode=root-switch-on before developer=" + original);
        LocationManager manager = context.getSystemService(LocationManager.class);
        AtomicReference<RootModeManager.State> initial = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                initial.set(RootModeManager.get(context).state().getValue()));
        logRootMode(context, "root-switch-on initial", initial.get());
        try {
            try (ActivityScenario<SettingsActivity> settings = ActivityScenario.launch(SettingsActivity.class)) {
                RootModeDeviceTest.requestAndVerify(settings, context);
                settings.onActivity(screen -> {
                    FragmentSettings fragment = (FragmentSettings) screen.getSupportFragmentManager()
                            .findFragmentById(R.id.settings);
                    SwitchPreferenceCompat option = fragment.findPreference("setting_root_developer_options");
                    assertNotNull(option);
                    assertTrue(option.isShown());
                    assertTrue(option.isEnabled());
                    if (!option.isChecked()) option.performClick();
                    assertTrue(option.isChecked());
                });
            }
            assertEquals(original, developerOptions(context));
            try (ActivityScenario<MainActivity> map = ActivityScenario.launch(MainActivity.class)) {
                Handler watchdog = new Handler(Looper.getMainLooper());
                BlockingQueue<Location> updates = new LinkedBlockingQueue<>();
                LocationListener listener = listenForGps(manager, updates);
                try {
                    map.onActivity(screen -> startTimedSession(screen, watchdog));
                    awaitPosition(updates, FIRST_POSITION);
                    Location sample = awaitPosition(updates, FIRST_POSITION);
                    assertTrue(LocationSimulationService.isRunning());
                    assertEquals("0", developerOptions(context));
                    assertTrue(AppUtils.isAllowMockLocation(context));
                    Log.i("K60ModeProbe", "mode=root-switch-on during developer=" + developerOptions(context)
                            + " mock=" + LocationCompat.isMock(sample));
                } finally {
                    try {
                        stopActiveSimulation(context);
                        assertNoMockUpdatesAfter(updates, awaitStopped(manager));
                    } finally {
                        watchdog.removeCallbacksAndMessages(null);
                        manager.removeUpdates(listener);
                    }
                }
                assertEquals(original, developerOptions(context));
                assertTrue(AppUtils.isAllowMockLocation(context));
                Log.i("K60ModeProbe", "mode=root-switch-on after developer=" + developerOptions(context)
                        + " service=" + LocationSimulationService.state());
            }
        } finally {
            restoreRootMode(context, initial.get());
            logRootMode(context, "root-switch-on final", rootState(context));
        }
    }

    @Test
    public void normalModePreservesDeveloperOptions() throws Exception {
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("verifyK60Modes")));
        verifyDeveloperOptionsPreserved(false);
    }

    @Test
    public void rootModeWithSwitchOffPreservesDeveloperOptions() throws Exception {
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("verifyK60Modes")));
        verifyDeveloperOptionsPreserved(true);
    }

    /** 仅供已明确确认原模式的设备验收收尾，仍需通过真实 Root 授权。 */
    @Test
    public void restoreK60RootSelection() {
        Bundle arguments = InstrumentationRegistry.getArguments();
        assumeTrue("true".equals(arguments.getString("restoreK60RootSelection")));
        String closeArgument = arguments.getString("restoreCloseDeveloperOptions");
        assertTrue("Specify restoreCloseDeveloperOptions as true or false",
                "true".equals(closeArgument) || "false".equals(closeArgument));
        assertEquals(RootCompatibility.SUPPORTED, RootCompatibility.current());
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals(LocationSimulationService.State.IDLE, LocationSimulationService.state());
        String original = developerOptions(context);
        int originalMockOp = mockAppOp(context);
        logRootMode(context, "explicit-restore initial", rootState(context));
        verifyRootAccess(context);
        boolean close = Boolean.parseBoolean(closeArgument);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                RootModeManager.get(context).setCloseDeveloperOptions(close));
        assertTrue(rootState(context).rootSelected);
        assertEquals(close, rootState(context).closeDeveloperOptions);
        flushRootPreferences(context, rootState(context));
        logRootMode(context, "explicit-restore final", rootState(context));
        assertEquals(original, developerOptions(context));
        assertEquals(originalMockOp, mockAppOp(context));
    }

    /** 直接通过应用服务操作，不依赖 Activity、屏幕解锁或修改系统授权。 */
    private static void verifyDeveloperOptionsPreserved(boolean rootMode) throws Exception {
        assertEquals(RootCompatibility.SUPPORTED, RootCompatibility.current());
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertTrue(AppConsent.isAccepted(context));
        assertTrue(AppUtils.isAllowMockLocation(context));
        assertTrue(AppUtils.isLocationEnabled(context));
        assertEquals(PackageManager.PERMISSION_GRANTED,
                context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION));
        assertEquals(LocationSimulationService.State.IDLE, LocationSimulationService.state());
        RootModeManager.State initial = rootState(context);
        String original = developerOptions(context);
        int originalMockOp = mockAppOp(context);
        String mode = rootMode ? "root-switch-off" : "normal";
        logRootMode(context, mode + " initial", initial);
        LocationManager manager = context.getSystemService(LocationManager.class);
        BlockingQueue<Location> updates = new LinkedBlockingQueue<>();
        LocationListener listener = listenForGps(manager, updates);
        Handler watchdog = new Handler(Looper.getMainLooper());
        try {
            if (rootMode) {
                verifyRootAccess(context);
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                        RootModeManager.get(context).setCloseDeveloperOptions(false));
                assertTrue(rootState(context).isVerified());
                assertFalse(rootState(context).closeDeveloperOptions);
            } else {
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                        RootModeManager.get(context).useNormalMode());
                assertFalse(rootState(context).rootSelected);
            }
            assertEquals(original, developerOptions(context));
            Log.i("K60ModeProbe", "mode=" + mode + " before developer=" + original);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    startTimedSession(context, watchdog));
            awaitPosition(updates, FIRST_POSITION);
            Location sample = awaitPosition(updates, FIRST_POSITION);
            long until = SystemClock.elapsedRealtime() + 1500;
            do {
                assertTrue(LocationSimulationService.status(), LocationSimulationService.isRunning());
                assertEquals(original, developerOptions(context));
                assertEquals(originalMockOp, mockAppOp(context));
                assertMockMarker(context, sample);
                Log.i("K60ModeProbe", "mode=" + mode + " during developer=" + developerOptions(context)
                        + " mock=" + LocationCompat.isMock(sample));
                SystemClock.sleep(250);
                Location next = updates.poll();
                if (next != null) sample = next;
            } while (SystemClock.elapsedRealtime() < until);
            assertTrue(LocationSimulationService.isRunning());
            assertEquals(original, developerOptions(context));
        } finally {
            try {
                stopActiveSimulation(context);
                long deadline = SystemClock.elapsedRealtime() + 45000;
                while (SystemClock.elapsedRealtime() < deadline) {
                    LocationSimulationService.State state = LocationSimulationService.state();
                    if (state == LocationSimulationService.State.IDLE
                            || state == LocationSimulationService.State.FAILED
                            || state == LocationSimulationService.State.CLEANUP_FAILED) break;
                    SystemClock.sleep(50);
                }
                assertNoMockUpdatesAfter(updates, awaitStopped(manager));
            } finally {
                watchdog.removeCallbacksAndMessages(null);
                manager.removeUpdates(listener);
                LocationSimulationService.State state = LocationSimulationService.state();
                // 仅在服务清理已经结束后恢复模式，避免改变待清理会话的行为。
                if (state == LocationSimulationService.State.IDLE || state == LocationSimulationService.State.FAILED) {
                    restoreRootMode(context, initial);
                }
                logRootMode(context, mode + " final", rootState(context));
                Log.i("K60ModeProbe", "mode=" + mode + " after developer=" + developerOptions(context)
                        + " service=" + state + " mockAppOp=" + mockAppOp(context));
                assertEquals(original, developerOptions(context));
                assertEquals(originalMockOp, mockAppOp(context));
            }
        }
    }

    static RootModeManager.State rootState(Context context) {
        AtomicReference<RootModeManager.State> result = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                result.set(RootModeManager.get(context).state().getValue()));
        return result.get();
    }

    static void verifyRootAccess(Context context) {
        if (rootState(context).isVerified()) return;
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                RootModeManager.get(context).requestAccess());
        long deadline = SystemClock.elapsedRealtime() + 25000;
        RootModeManager.State result = rootState(context);
        while (result.checking && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50);
            result = rootState(context);
        }
        assertTrue("Root verification failed: " + result.lastResult, result.isVerified());
    }

    static void restoreRootMode(Context context, RootModeManager.State original) {
        LocationSimulationService.State service = LocationSimulationService.state();
        assertTrue("Service cleanup must finish before restoring the selected mode",
                service == LocationSimulationService.State.IDLE || service == LocationSimulationService.State.FAILED);
        if (original.rootSelected || rootState(context).closeDeveloperOptions != original.closeDeveloperOptions) {
            verifyRootAccess(context);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    RootModeManager.get(context).setCloseDeveloperOptions(original.closeDeveloperOptions));
        }
        if (!original.rootSelected) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    RootModeManager.get(context).useNormalMode());
        }
        assertEquals(original.rootSelected, rootState(context).rootSelected);
        assertEquals(original.closeDeveloperOptions, rootState(context).closeDeveloperOptions);
        flushRootPreferences(context, original);
    }

    private static void flushRootPreferences(Context context, RootModeManager.State expected) {
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
        // 空提交等待模式 API 的 apply 写入完成，不自行修改或伪造授权状态。
        assertTrue("Root preferences did not reach disk", preferences.edit().commit());
        assertEquals(expected.rootSelected, preferences.getBoolean("setting_root_mode", false));
        assertEquals(expected.closeDeveloperOptions,
                preferences.getBoolean("setting_root_developer_options", true));
    }

    private static void logRootMode(Context context, String stage, RootModeManager.State state) {
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
        Log.i("K60ModeProbe", "stage=" + stage + " rootSelected=" + state.rootSelected
                + " closeDeveloperOptions=" + state.closeDeveloperOptions
                + " mockStatus=" + state.mockStatus
                + " storedRoot=" + preferences.getBoolean("setting_root_mode", false)
                + " storedClose=" + preferences.getBoolean("setting_root_developer_options", true));
    }

    static int mockAppOp(Context context) {
        return context.getSystemService(AppOpsManager.class).checkOpNoThrow(
                AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), context.getPackageName());
    }

    static String developerOptions(Context context) {
        return Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED);
    }

    private static void startTimedSession(Context screen, Handler watchdog) {
        startTimedSession(screen, watchdog, FIRST_POSITION, 5000);
    }

    static long startTimedSession(Context screen, Handler watchdog, Coordinate position, long timeoutMillis) {
        assertTrue(LocationSimulationService.startPlace(screen, position));
        long request = LocationSimulationService.requestId();
        // 独立于测试线程的停止保护，仅处理本次测试启动的会话。
        watchdog.postDelayed(() -> {
            if (request == LocationSimulationService.requestId()
                    && (LocationSimulationService.isRunning()
                    || LocationSimulationService.state() == LocationSimulationService.State.STARTING)) {
                LocationSimulationService.control(screen.getApplicationContext(), LocationSimulationService.ACTION_STOP, 0);
            }
        }, timeoutMillis);
        return request;
    }

    static Context requireLocationTestDevice() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assumeTrue("Grant precise location on the device used for this test",
                context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED);
        assumeTrue("Enable location and select ChuanSuo as the mock location app on the test device",
                AppUtils.isLocationEnabled(context) && AppUtils.isAllowMockLocation(context));
        return context;
    }

    private static LocationListener listenForGps(LocationManager manager, BlockingQueue<Location> updates) {
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location location) { updates.offer(location); }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) { }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
        };
        manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, listener, Looper.getMainLooper());
        return listener;
    }

    static void stopActiveSimulation(Context context) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            LocationSimulationService.State state = LocationSimulationService.state();
            if (LocationSimulationService.isRunning() || state == LocationSimulationService.State.STARTING || state == LocationSimulationService.State.CLEANUP_FAILED) {
                LocationSimulationService.control(context, LocationSimulationService.ACTION_STOP, 0);
            }
        });
    }

    static long awaitStopped(LocationManager manager) {
        // Root 系统设置命令本身最多等待 20 秒，允许停止流程完成恢复后再断言。
        long deadline = SystemClock.elapsedRealtime() + 45000;
        LocationSimulationService.State state = LocationSimulationService.state();
        while (state != LocationSimulationService.State.IDLE && state != LocationSimulationService.State.CLEANUP_FAILED
                && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50);
            state = LocationSimulationService.state();
        }
        assertEquals(LocationSimulationService.status(), LocationSimulationService.State.IDLE, state);
        long stoppedAt = SystemClock.elapsedRealtimeNanos();
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER}) {
            Location last = manager.getLastKnownLocation(provider);
            assertFalse("The last location for " + provider + " was still simulated after stopping",
                    last != null && LocationCompat.isMock(last));
        }
        return stoppedAt;
    }

    static void assertNoMockUpdatesAfter(BlockingQueue<Location> updates, long stoppedAt)
            throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 750;
        long remaining;
        while ((remaining = deadline - SystemClock.elapsedRealtime()) > 0) {
            Location location = updates.poll(remaining, TimeUnit.MILLISECONDS);
            if (location == null) break;
            if (location.getElapsedRealtimeNanos() >= stoppedAt) {
                assertFalse("Received a new mock update after stopping", LocationCompat.isMock(location));
            }
        }
    }

    private static Location awaitFreshSystemFix(BlockingQueue<Location> updates, long cutoffNanos)
            throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(45);
        long remaining;
        while ((remaining = deadline - SystemClock.elapsedRealtime()) > 0) {
            Location location = updates.poll(remaining, TimeUnit.MILLISECONDS);
            if (location == null) break;
            if (location.getElapsedRealtimeNanos() >= cutoffNanos && !LocationCompat.isMock(location)) {
                return location;
            }
        }
        return null;
    }

    private static Location awaitPosition(BlockingQueue<Location> updates, Coordinate expected)
            throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 8000;
        long remaining;
        while ((remaining = deadline - SystemClock.elapsedRealtime()) > 0) {
            Location position = updates.poll(remaining, TimeUnit.MILLISECONDS);
            if (position == null) break;
            if (position.getLongitude() == expected.longitude && position.getLatitude() == expected.latitude) {
                assertTrue(position.hasAltitude());
                assertEquals(expected.altitude, position.getAltitude(), 0);
                assertMockMarker(InstrumentationRegistry.getInstrumentation().getTargetContext(), position);
                return position;
            }
        }
        fail("System GPS listener did not receive the exact mock position. " + LocationSimulationService.status());
        return null;
    }

    private static void assertMockMarker(Context context, Location location) {
        RootModeManager.State mode = rootState(context);
        boolean hidden = mode.isVerified() && mode.mockStatus == RootMockLocationClient.Status.ACTIVE;
        assertEquals("Unexpected mock marker for rootSelected=" + mode.rootSelected
                        + ", verified=" + mode.isVerified() + ", mockStatus=" + mode.mockStatus,
                !hidden, LocationCompat.isMock(location));
    }
}
