package com.chuansuo.app;

import android.content.Context;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.core.location.LocationCompat;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.chuansuo.model.Coordinate;
import com.chuansuo.root.RootCompatibility;
import com.chuansuo.root.RootMockLocationClient;
import com.chuansuo.root.RootModeManager;
import com.chuansuo.service.LocationSimulationService;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static com.chuansuo.app.SimulationDeviceTest.FIRST_POSITION;
import static com.chuansuo.app.SimulationDeviceTest.awaitStopped;
import static com.chuansuo.app.SimulationDeviceTest.developerOptions;
import static com.chuansuo.app.SimulationDeviceTest.mockAppOp;
import static com.chuansuo.app.SimulationDeviceTest.requireLocationTestDevice;
import static com.chuansuo.app.SimulationDeviceTest.restoreRootMode;
import static com.chuansuo.app.SimulationDeviceTest.rootState;
import static com.chuansuo.app.SimulationDeviceTest.startTimedSession;
import static com.chuansuo.app.SimulationDeviceTest.stopActiveSimulation;
import static com.chuansuo.app.SimulationDeviceTest.verifyRootAccess;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** 仅在显式传入 -e verifyRootMockLocation true 时操作本机 Root 模式和测试定位源。 */
@RunWith(AndroidJUnit4.class)
public class RootMockLocationDeviceTest {
    private static final String[] PROVIDERS = {
            LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER
    };

    @Test
    public void rootSwitchHidesBothProvidersAndStoppingClearsTheirNativeCaches() throws Exception {
        assumeTrue("true".equals(InstrumentationRegistry.getArguments().getString("verifyRootMockLocation")));
        assertEquals(RootCompatibility.SUPPORTED, RootCompatibility.current());
        Context context = requireLocationTestDevice();
        assumeTrue("Accept the map privacy agreement before running this device test", AppConsent.isAccepted(context));
        assumeTrue("Leave any existing simulation untouched; run this test with the service idle",
                LocationSimulationService.state() == LocationSimulationService.State.IDLE);
        RootModeManager.State original = rootState(context);
        assumeTrue("Finish the user's pending Root authorization before running this test", !original.checking);
        String originalDeveloperOptions = developerOptions(context);
        int originalMockAppOp = mockAppOp(context);
        LocationManager manager = context.getSystemService(LocationManager.class);
        BlockingQueue<Location> updates = new LinkedBlockingQueue<>();
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location location) { updates.offer(location); }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) { }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
        };
        Handler watchdog = new Handler(Looper.getMainLooper());
        AtomicLong ownedRequest = new AtomicLong(-1);
        Coordinate secondPosition = new Coordinate(139.691712345678, 35.689512345678, 16);
        try {
            verifyRootAccess(context);
            assertRootHidingActive(context);
            for (String provider : PROVIDERS) {
                manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper());
            }
            long firstCutoff = SystemClock.elapsedRealtimeNanos();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    ownedRequest.set(startTimedSession(context, watchdog, FIRST_POSITION, 40000)));
            awaitBothProviders(updates, FIRST_POSITION, firstCutoff, false);
            assertLastKnown(manager, FIRST_POSITION, false);

            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    RootModeManager.get(context).useNormalMode());
            awaitNormalMode(context);
            long normalCutoff = SystemClock.elapsedRealtimeNanos();
            updates.clear();
            awaitBothProviders(updates, FIRST_POSITION, normalCutoff, true);
            assertLastKnown(manager, FIRST_POSITION, true);
            assertTrue("Switching Root off must preserve the running simulation", LocationSimulationService.isRunning());
            stopOwnedSession(context, ownedRequest.get());
            assertNativeCleanup(manager, updates, FIRST_POSITION);
            assertEquals(originalDeveloperOptions, developerOptions(context));

            // 第二轮在隐藏保持开启时停止，避免只验证普通模式的缓存清理。
            verifyRootAccess(context);
            assertRootHidingActive(context);
            updates.clear();
            long secondCutoff = SystemClock.elapsedRealtimeNanos();
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                    ownedRequest.set(startTimedSession(context, watchdog, secondPosition, 40000)));
            awaitBothProviders(updates, secondPosition, secondCutoff, false);
            assertLastKnown(manager, secondPosition, false);
            assertRootHidingActive(context);
            stopOwnedSession(context, ownedRequest.get());
            assertNativeCleanup(manager, updates, secondPosition);
            assertEquals(originalDeveloperOptions, developerOptions(context));
            assertEquals(originalMockAppOp, mockAppOp(context));
        } finally {
            try {
                if (ownedRequest.get() >= 0) {
                    stopOwnedSession(context, ownedRequest.get());
                    awaitStopped(manager);
                }
            } finally {
                watchdog.removeCallbacksAndMessages(null);
                manager.removeUpdates(listener);
                // 恢复助手要求服务已清理完成；不会覆盖仍待恢复的会话状态。
                restoreRootMode(context, original);
                assertEquals(originalDeveloperOptions, developerOptions(context));
                assertEquals(originalMockAppOp, mockAppOp(context));
            }
        }
    }

    private static void assertRootHidingActive(Context context) {
        RootModeManager.State mode = rootState(context);
        assertTrue("Root authorization was not verified", mode.isVerified());
        assertEquals("The installed system module must acknowledge hiding; do not silently use ordinary mock mode",
                RootMockLocationClient.Status.ACTIVE, mode.mockStatus);
    }

    private static void awaitNormalMode(Context context) {
        long deadline = SystemClock.elapsedRealtime() + 25000;
        RootModeManager.State mode = rootState(context);
        while ((mode.rootSelected || mode.checking || mode.mockStatus == RootMockLocationClient.Status.ACTIVE)
                && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50);
            mode = rootState(context);
        }
        assertFalse(mode.rootSelected);
        assertFalse(mode.checking);
        assertEquals("Disabling Root must be acknowledged by the system module",
                RootMockLocationClient.Status.INACTIVE, mode.mockStatus);
    }

    private static void awaitBothProviders(BlockingQueue<Location> updates, Coordinate expected,
                                          long cutoff, boolean mock) throws InterruptedException {
        Set<String> seen = new HashSet<>();
        long deadline = SystemClock.elapsedRealtime() + 8000;
        long remaining;
        while (seen.size() < PROVIDERS.length && (remaining = deadline - SystemClock.elapsedRealtime()) > 0) {
            Location location = updates.poll(remaining, TimeUnit.MILLISECONDS);
            if (location == null) break;
            if (location.getElapsedRealtimeNanos() < cutoff || !samePosition(location, expected)) continue;
            assertLocation(location.getProvider() + " callback", location, expected, mock);
            if (LocationManager.GPS_PROVIDER.equals(location.getProvider())
                    || LocationManager.NETWORK_PROVIDER.equals(location.getProvider())) {
                seen.add(location.getProvider());
            }
        }
        for (String provider : PROVIDERS) {
            assertTrue("No fresh " + provider + " callback for the test position. "
                    + LocationSimulationService.status(), seen.contains(provider));
        }
    }

    private static void assertLastKnown(LocationManager manager, Coordinate expected, boolean mock) {
        for (String provider : PROVIDERS) {
            Location location = manager.getLastKnownLocation(provider);
            assertNotNull(provider + " lastKnownLocation was null", location);
            assertLocation(provider + " lastKnownLocation", location, expected, mock);
        }
    }

    private static void assertLocation(String source, Location location, Coordinate expected, boolean mock) {
        assertEquals(source, expected.longitude, location.getLongitude(), 0);
        assertEquals(source, expected.latitude, location.getLatitude(), 0);
        assertTrue(source + " lost altitude", location.hasAltitude());
        assertEquals(source, expected.altitude, location.getAltitude(), 0);
        assertEquals(source + " had the wrong mock marker", mock, LocationCompat.isMock(location));
    }

    private static boolean samePosition(Location location, Coordinate position) {
        return location.getLongitude() == position.longitude && location.getLatitude() == position.latitude;
    }

    private static void stopOwnedSession(Context context, long request) {
        assertEquals("Another simulation replaced the test session; do not stop it", request,
                LocationSimulationService.requestId());
        stopActiveSimulation(context);
    }

    private static void assertNativeCleanup(LocationManager manager, BlockingQueue<Location> updates,
                                            Coordinate testPosition) throws InterruptedException {
        long stoppedAt = awaitStopped(manager);
        for (String provider : PROVIDERS) {
            Location last = manager.getLastKnownLocation(provider);
            assertFalse(provider + " kept the simulated position after stopping, even though its mock bit was hidden",
                    last != null && samePosition(last, testPosition));
        }
        long deadline = SystemClock.elapsedRealtime() + 750;
        long remaining;
        while ((remaining = deadline - SystemClock.elapsedRealtime()) > 0) {
            Location location = updates.poll(remaining, TimeUnit.MILLISECONDS);
            if (location == null) break;
            if (location.getElapsedRealtimeNanos() >= stoppedAt) {
                assertFalse("A simulated update arrived after stopping", LocationCompat.isMock(location));
                assertFalse("A hidden simulated update arrived after stopping", samePosition(location, testPosition));
            }
        }
    }
}
