package com.chuansuo.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.WindowManager;
import android.widget.SeekBar;

import androidx.core.location.LocationCompat;
import androidx.test.core.app.ActivityScenario;
import androidx.test.espresso.action.GeneralSwipeAction;
import androidx.test.espresso.action.Press;
import androidx.test.espresso.action.Swipe;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.chuansuo.database.LibraryRepository;
import com.chuansuo.model.Coordinate;
import com.chuansuo.model.LibraryItem;
import com.chuansuo.service.LocationSimulationService;
import com.chuansuo.simulation.RoutePlayer;
import com.chuansuo.utils.AppUtils;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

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
    private static final Coordinate FIRST_POSITION = new Coordinate(116.397123456789, 39.908123456789, 55);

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

    private static Context requireLocationTestDevice() {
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

    private static void stopActiveSimulation(Context context) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            LocationSimulationService.State state = LocationSimulationService.state();
            if (LocationSimulationService.isRunning() || state == LocationSimulationService.State.STARTING || state == LocationSimulationService.State.CLEANUP_FAILED) {
                LocationSimulationService.control(context, LocationSimulationService.ACTION_STOP, 0);
            }
        });
    }

    private static long awaitStopped(LocationManager manager) {
        long deadline = SystemClock.elapsedRealtime() + 5000;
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

    private static void assertNoMockUpdatesAfter(BlockingQueue<Location> updates, long stoppedAt)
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
            if (LocationCompat.isMock(position)
                    && position.getLongitude() == expected.longitude && position.getLatitude() == expected.latitude) {
                assertTrue(position.hasAltitude());
                assertEquals(expected.altitude, position.getAltitude(), 0);
                return position;
            }
        }
        fail("System GPS listener did not receive the exact mock position. " + LocationSimulationService.status());
        return null;
    }
}
