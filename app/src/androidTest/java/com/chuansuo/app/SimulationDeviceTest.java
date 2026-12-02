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

import androidx.core.location.LocationCompat;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.chuansuo.model.Coordinate;
import com.chuansuo.service.ServiceGo;
import com.chuansuo.utils.GoUtils;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;

@RunWith(AndroidJUnit4.class)
public class SimulationDeviceTest {
    @Test
    public void fixedPositionAndReplacementReachSystemListenerWithOriginalCoordinates() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assumeTrue("Grant precise location on the device used for this test",
                context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED);
        assumeTrue("Enable location and select ChuanSuo as the mock location app on the test device",
                GoUtils.isLocationEnabled(context) && GoUtils.isAllowMockLocation(context));
        LocationManager manager = context.getSystemService(LocationManager.class);
        BlockingQueue<Location> updates = new LinkedBlockingQueue<>();
        LocationListener listener = new LocationListener() {
            @Override public void onLocationChanged(Location location) { updates.offer(location); }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) { }
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
        };
        Coordinate first = new Coordinate(116.397123456789, 39.908123456789, 55);
        Coordinate replacement = new Coordinate(139.691712345678, 35.689512345678, 16);

        try (ActivityScenario<WelcomeActivity> activity = ActivityScenario.launch(WelcomeActivity.class)) {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 0L, 0f, listener, Looper.getMainLooper());
            try {
                activity.onActivity(screen -> assertTrue(ServiceGo.startPlace(screen, first)));
                Location initial = awaitPosition(updates, first);
                Location repeated = awaitPosition(updates, first);
                assertEquals(5f, initial.getAccuracy(), 0f);
                assertTrue(repeated.getElapsedRealtimeNanos() > initial.getElapsedRealtimeNanos());

                activity.onActivity(screen -> assertTrue(ServiceGo.startPlace(screen, replacement)));
                awaitPosition(updates, replacement);
                activity.onActivity(screen -> ServiceGo.control(screen, ServiceGo.ACTION_STOP, 0));
                assertStopped(updates);
            } finally {
                activity.onActivity(screen -> {
                    if (ServiceGo.isRunning() || ServiceGo.state() == ServiceGo.State.STARTING) {
                        ServiceGo.control(screen, ServiceGo.ACTION_STOP, 0);
                    }
                });
                manager.removeUpdates(listener);
            }
        }
    }

    private static void assertStopped(BlockingQueue<Location> updates) throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        while (ServiceGo.state() != ServiceGo.State.IDLE && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(50);
        }
        assertEquals(ServiceGo.status(), ServiceGo.State.IDLE, ServiceGo.state());
        SystemClock.sleep(250);
        updates.clear();
        deadline = SystemClock.elapsedRealtime() + 500;
        long remaining;
        while ((remaining = deadline - SystemClock.elapsedRealtime()) > 0) {
            Location location = updates.poll(remaining, TimeUnit.MILLISECONDS);
            if (location == null) break;
            assertFalse("Received a mock update after stopping", LocationCompat.isMock(location));
        }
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
        fail("System GPS listener did not receive the exact mock position. " + ServiceGo.status());
        return null;
    }
}
