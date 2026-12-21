package com.chuansuo.service;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AppOpsManager;
import android.app.Application;
import android.content.Intent;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import androidx.lifecycle.MutableLiveData;

import com.chuansuo.model.Coordinate;
import com.chuansuo.root.DeveloperOptionsSession;
import com.chuansuo.root.RootAccessProbe;
import com.chuansuo.root.RootModeManager;
import com.chuansuo.root.RootMockLocationClient;
import com.elvishew.xlog.LogLevel;
import com.elvishew.xlog.XLog;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.util.ReflectionHelpers;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 使用真实服务状态机和串行工作队列，替换实际 Root 命令及定位系统调用。 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class DeveloperOptionsLifecycleTest {
    private ServiceController<LocationSimulationService> controller;
    private LocationSimulationService service;
    private RootModeManager modes;
    private Handler worker;
    private FakeSettings settings;
    private FakeBackend backend;
    private volatile String saved;

    @Before public void setUp() throws Exception {
        XLog.init(LogLevel.NONE);
        Application context = RuntimeEnvironment.getApplication();
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION);
        shadowOf(context.getSystemService(LocationManager.class)).setLocationEnabled(true);
        shadowOf(context.getSystemService(AppOpsManager.class)).setMode(
                AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), context.getPackageName(),
                AppOpsManager.MODE_ALLOWED);
        ReflectionHelpers.setStaticField(RootModeManager.class, "instance", null);
        modes = RootModeManager.get(context);
        settings = new FakeSettings();
        backend = new FakeBackend();
        ReflectionHelpers.setStaticField(LocationSimulationService.class, "active", null);
        ReflectionHelpers.setStaticField(LocationSimulationService.class, "publisher", new LocationPublisher<>(backend));
        ReflectionHelpers.setStaticField(LocationSimulationService.class, "developerOptions", createSession());
        resetStatus();
        worker = ReflectionHelpers.getStaticField(Class.forName(
                "com.chuansuo.service.LocationSimulationService$LocationWorker"), "handler");
        controller = Robolectric.buildService(LocationSimulationService.class).create();
        service = controller.get();
    }

    @After public void tearDown() throws Exception {
        if (settings != null) {
            settings.allowDisable.countDown();
            settings.allowRestore.countDown();
            settings.failRestore = false;
        }
        if (backend != null) backend.failRemove = false;
        if (service != null) {
            stop();
            settle();
            controller.destroy();
            settle();
        }
        ReflectionHelpers.setStaticField(LocationSimulationService.class, "active", null);
        ReflectionHelpers.setStaticField(LocationSimulationService.class, "publisher", null);
        ReflectionHelpers.setStaticField(LocationSimulationService.class, "developerOptions", null);
        ReflectionHelpers.setStaticField(RootModeManager.class, "instance", null);
        resetStatus();
    }

    @Test public void rootSessionClosesDeveloperOptionsAndRestoresAfterStop() throws Exception {
        start(true);
        assertState(LocationSimulationService.State.RUNNING);
        assertEquals("0", settings.value);
        assertEquals(Collections.singletonList("0"), settings.writes);
        assertEquals("1", saved);
        stop();
        settle();
        assertState(LocationSimulationService.State.IDLE);
        assertEquals("1", settings.value);
        assertEquals(Arrays.asList("0", "1"), settings.writes);
        assertNull(saved);
    }

    @Test public void ordinaryModeDoesNotReadOrWriteDeveloperOptions() throws Exception {
        start(false);
        assertState(LocationSimulationService.State.RUNNING);
        stop();
        settle();
        assertState(LocationSimulationService.State.IDLE);
        assertEquals(0, settings.reads.get());
        assertTrue(settings.writes.isEmpty());
        assertEquals("1", settings.value);
    }

    @Test public void missingModuleRejectsRootSimulationBeforeChangingDeveloperOptions() throws Exception {
        selectRoot(true, RootMockLocationClient.Status.UNAVAILABLE);
        service.onStartCommand(place(), 0, 1);
        settle();
        assertState(LocationSimulationService.State.FAILED);
        assertTrue(LocationSimulationService.lastFailureReason().contains("LSPosed"));
        assertEquals(0, settings.reads.get());
        assertTrue(settings.writes.isEmpty());
    }

    @Test public void losingTheModuleWhileRunningStopsAndRestoresDeveloperOptions() throws Exception {
        start(true);
        assertState(LocationSimulationService.State.RUNNING);
        selectRoot(true, RootMockLocationClient.Status.ERROR);
        settle();
        assertState(LocationSimulationService.State.FAILED);
        assertEquals("1", settings.value);
        assertNull(saved);
    }

    @Test public void unconfirmedDisableStopsSimulationAndBlocksNormalModeUntilRetrySucceeds() throws Exception {
        start(true);
        selectRoot(false, RootMockLocationClient.Status.DISABLE_FAILED);
        settle();
        assertState(LocationSimulationService.State.FAILED);
        assertEquals("1", settings.value);
        service.onStartCommand(place(), 0, 1);
        settle();
        assertState(LocationSimulationService.State.FAILED);
        assertTrue(LocationSimulationService.lastFailureReason().contains("尚未确认"));
        start(false);
        assertState(LocationSimulationService.State.RUNNING);
    }

    @Test public void disabledPhoneSwitchLeavesDeveloperOptionsAloneInRootMode() throws Exception {
        selectRoot(true);
        modes.setCloseDeveloperOptions(false);
        service.onStartCommand(place(), 0, 1);
        settle();
        assertState(LocationSimulationService.State.RUNNING);
        stop();
        settle();
        assertState(LocationSimulationService.State.IDLE);
        assertEquals(0, settings.reads.get());
        assertTrue(settings.writes.isEmpty());
        assertNull(saved);
    }

    @Test public void phoneSwitchRestoresAndReappliesDuringSameSimulation() throws Exception {
        start(true);
        long request = LocationSimulationService.requestId();
        modes.setCloseDeveloperOptions(false);
        settle();
        assertState(LocationSimulationService.State.RUNNING);
        assertEquals("1", settings.value);
        assertNull(saved);

        modes.setCloseDeveloperOptions(true);
        settle();
        assertState(LocationSimulationService.State.RUNNING);
        assertEquals(request, LocationSimulationService.requestId());
        assertEquals("0", settings.value);
        assertEquals("1", saved);
        stop();
        settle();
        assertState(LocationSimulationService.State.IDLE);
        assertEquals(Arrays.asList("0", "1", "0", "1"), settings.writes);
        assertNull(saved);
    }

    @Test public void replacingPositionDoesNotReplaceTheOriginalDeveloperState() throws Exception {
        start(true);
        LocationSimulationService.SimulationBinder binder =
                (LocationSimulationService.SimulationBinder) service.onBind(new Intent());
        binder.setPosition(117, 40, 25);
        settle();
        assertState(LocationSimulationService.State.RUNNING);
        assertEquals("1", saved);
        assertEquals(Collections.singletonList("0"), settings.writes);
        stop();
        settle();
        assertEquals("1", settings.value);
        assertNull(saved);
    }

    @Test public void publicationFailureRestoresDeveloperOptionsBeforeReportingFailure() throws Exception {
        backend.failSend = true;
        start(true);
        assertState(LocationSimulationService.State.FAILED);
        assertEquals(Arrays.asList("0", "1"), settings.writes);
        assertEquals("1", settings.value);
        assertNull(saved);
    }

    @Test public void stoppingWhileRootWriteIsPendingStillRestoresIt() throws Exception {
        settings.blockDisable = true;
        selectRoot(true);
        service.onStartCommand(place(), 0, 1);
        assertTrue(settings.disableEntered.await(3, TimeUnit.SECONDS));
        try {
            assertState(LocationSimulationService.State.STARTING);
            stop();
            assertState(LocationSimulationService.State.STOPPING);
        } finally {
            settings.allowDisable.countDown();
        }
        settle();
        assertState(LocationSimulationService.State.IDLE);
        assertEquals(Arrays.asList("0", "1"), settings.writes);
        assertEquals(0, backend.sent.get());
        assertNull(saved);
    }

    @Test public void failedRestorationRetainsRecoveryStateAndCanBeRetried() throws Exception {
        start(true);
        settings.failRestore = true;
        stop();
        settle();
        assertState(LocationSimulationService.State.CLEANUP_FAILED);
        assertEquals("0", settings.value);
        assertEquals("1", saved);
        settings.failRestore = false;
        stop();
        settle();
        assertState(LocationSimulationService.State.IDLE);
        assertEquals("1", settings.value);
        assertNull(saved);
    }

    @Test public void developerStateIsRestoredEvenIfProviderCleanupFails() throws Exception {
        start(true);
        backend.failRemove = true;
        stop();
        settle();
        assertState(LocationSimulationService.State.CLEANUP_FAILED);
        assertEquals("1", settings.value);
        assertNull(saved);
        backend.failRemove = false;
        stop();
        settle();
        assertState(LocationSimulationService.State.IDLE);
        assertEquals(Arrays.asList("0", "1"), settings.writes);
    }

    @Test public void switchingToOrdinaryModeRestoresWithoutStoppingLocation() throws Exception {
        start(true);
        modes.useNormalMode();
        settle();
        assertState(LocationSimulationService.State.RUNNING);
        assertEquals("1", settings.value);
        assertNull(saved);
        stop();
        settle();
        assertEquals(Arrays.asList("0", "1"), settings.writes);
    }

    @Test public void destroyingAnActiveServiceRestoresDeveloperOptions() throws Exception {
        start(true);
        controller.destroy();
        service = null;
        settle();
        assertState(LocationSimulationService.State.FAILED);
        assertEquals("1", settings.value);
        assertNull(saved);
    }

    @Test public void delayedModeRestoreFailureCannotStopANewerLocationRequest() throws Exception {
        start(true);
        settings.blockNextRestore = true;
        modes.useNormalMode();
        assertTrue(settings.restoreEntered.await(3, TimeUnit.SECONDS));
        long nextRequest;
        try {
            service.onStartCommand(place().putExtra("LNG_VALUE", 117.0), 0, 2);
            nextRequest = LocationSimulationService.requestId();
        } finally {
            settings.allowRestore.countDown();
        }
        settle();
        assertState(LocationSimulationService.State.RUNNING);
        assertEquals(nextRequest, LocationSimulationService.requestId());
        assertEquals(117.0, LocationSimulationService.currentPosition().longitude, 0.000001);
        assertEquals("1", settings.value);
        assertNull(saved);
    }

    private void start(boolean root) throws Exception {
        selectRoot(root);
        service.onStartCommand(place(), 0, 1);
        settle();
    }

    private Intent place() {
        return new Intent(service, LocationSimulationService.class)
                .putExtra("LNG_VALUE", 116.397).putExtra("LAT_VALUE", 39.908).putExtra("ALT_VALUE", 55.0);
    }

    private void stop() {
        service.onStartCommand(new Intent(service, LocationSimulationService.class)
                .setAction(LocationSimulationService.ACTION_STOP), 0, 2);
    }

    private void selectRoot(boolean selected) throws Exception {
        selectRoot(selected, selected ? RootMockLocationClient.Status.ACTIVE : RootMockLocationClient.Status.INACTIVE);
    }

    private void selectRoot(boolean selected, RootMockLocationClient.Status mockStatus) throws Exception {
        Constructor<RootModeManager.State> constructor = RootModeManager.State.class
                .getDeclaredConstructor(boolean.class, boolean.class, RootAccessProbe.Result.class, boolean.class,
                        RootMockLocationClient.Status.class);
        constructor.setAccessible(true);
        MutableLiveData<RootModeManager.State> state = ReflectionHelpers.getField(modes, "state");
        state.setValue(constructor.newInstance(selected, false, selected ? RootAccessProbe.Result.GRANTED : null,
                modes.state().getValue().closeDeveloperOptions, mockStatus));
    }

    private void settle() throws Exception {
        // 起停失败会经过 worker -> main -> worker -> main，逐轮同步且不推进周期帧时钟。
        for (int round = 0; round < 3; round++) {
            CountDownLatch reached = new CountDownLatch(1);
            assertTrue(worker.post(reached::countDown));
            assertTrue("Location worker did not settle", reached.await(3, TimeUnit.SECONDS));
            shadowOf(Looper.getMainLooper()).idle();
        }
    }

    private void assertState(LocationSimulationService.State expected) {
        assertEquals(LocationSimulationService.status(), expected, LocationSimulationService.state());
    }

    private void resetStatus() throws Exception {
        Class<?> status = Class.forName("com.chuansuo.service.LocationSimulationService$Status");
        Constructor<?> constructor = status.getDeclaredConstructor(long.class,
                LocationSimulationService.State.class, Coordinate.class, String.class);
        constructor.setAccessible(true);
        ReflectionHelpers.setStaticField(LocationSimulationService.class, "published",
                constructor.newInstance(0L, LocationSimulationService.State.IDLE, null, ""));
    }

    private DeveloperOptionsSession createSession() throws Exception {
        Class<?> accessType = Class.forName("com.chuansuo.root.DeveloperOptionsSession$SettingsAccess");
        Class<?> journalType = Class.forName("com.chuansuo.root.DeveloperOptionsSession$Journal");
        Object access = Proxy.newProxyInstance(accessType.getClassLoader(), new Class<?>[]{accessType},
                (proxy, method, arguments) -> {
                    if ("read".equals(method.getName())) {
                        settings.reads.incrementAndGet();
                        return settings.value;
                    }
                    if ("write".equals(method.getName())) {
                        settings.write((String) arguments[0]);
                        return null;
                    }
                    throw new AssertionError(method.getName());
                });
        Object journal = Proxy.newProxyInstance(journalType.getClassLoader(), new Class<?>[]{journalType},
                (proxy, method, arguments) -> {
                    switch (method.getName()) {
                        case "load": return saved;
                        case "save": saved = (String) arguments[0]; return null;
                        case "clear": saved = null; return null;
                        default: throw new AssertionError(method.getName());
                    }
                });
        Constructor<DeveloperOptionsSession> constructor = DeveloperOptionsSession.class
                .getDeclaredConstructor(accessType, journalType);
        constructor.setAccessible(true);
        return constructor.newInstance(access, journal);
    }

    private static final class FakeSettings {
        volatile String value = "1";
        volatile boolean failRestore;
        volatile boolean blockDisable;
        volatile boolean blockNextRestore;
        final AtomicInteger reads = new AtomicInteger();
        final List<String> writes = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch disableEntered = new CountDownLatch(1);
        final CountDownLatch allowDisable = new CountDownLatch(1);
        final CountDownLatch restoreEntered = new CountDownLatch(1);
        final CountDownLatch allowRestore = new CountDownLatch(1);

        void write(String value) throws IOException {
            if (blockNextRestore && "1".equals(value)) {
                blockNextRestore = false;
                restoreEntered.countDown();
                awaitRelease(allowRestore);
                throw new IOException("First restore failed after a newer request started");
            }
            if (failRestore && "1".equals(value)) throw new IOException("Root authorization lost");
            this.value = value;
            writes.add(value);
            if (blockDisable && "0".equals(value)) {
                disableEntered.countDown();
                awaitRelease(allowDisable);
            }
        }

        private void awaitRelease(CountDownLatch latch) throws IOException {
            try {
                if (!latch.await(3, TimeUnit.SECONDS)) throw new IOException("Test did not release write");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
        }
    }

    private static final class FakeBackend implements LocationPublisher.Backend<Object> {
        volatile boolean failSend;
        volatile boolean failRemove;
        final AtomicInteger sent = new AtomicInteger();

        @Override public void register(LocationPublisher.Provider provider) {}
        @Override public void enable(LocationPublisher.Provider provider) {}
        @Override public void send(LocationPublisher.Provider provider, Object frame) {
            if (failSend) throw new IllegalStateException("Location unavailable");
            sent.incrementAndGet();
        }
        @Override public void remove(LocationPublisher.Provider provider) {
            if (failRemove) throw new SecurityException("Mock permission revoked");
        }
        @Override public void reportFailure(LocationPublisher.Provider provider, String operation, RuntimeException failure) {}
    }
}
