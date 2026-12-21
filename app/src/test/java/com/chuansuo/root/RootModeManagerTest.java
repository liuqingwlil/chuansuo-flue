package com.chuansuo.root;

import static com.chuansuo.root.RootAccessProbe.Result.*;
import static com.chuansuo.root.RootCompatibility.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class RootModeManagerTest {
    private final BlockingQueue<Thread> requests = new LinkedBlockingQueue<>();
    private SharedPreferences preferences;
    private RootModeManager manager;
    private RootAccessProbe.Result reply;

    @Before public void setUp() {
        preferences = RuntimeEnvironment.getApplication().getSharedPreferences("modes", Context.MODE_PRIVATE);
        manager = create(SUPPORTED);
    }

    private RootModeManager create(RootCompatibility compatibility) {
        return new RootModeManager(preferences, compatibility, () -> {
            requests.add(Thread.currentThread());
            return reply;
        });
    }

    private void awaitCheck() throws InterruptedException {
        Thread worker = requests.poll(3, TimeUnit.SECONDS);
        assertNotNull(worker);
        assertNotSame(Thread.currentThread(), worker);
        worker.join(3000);
        assertFalse(worker.isAlive());
    }

    private RootModeManager.State state() {
        return manager.state().getValue();
    }

    private void check(RootAccessProbe.Result result) throws InterruptedException {
        reply = result;
        manager.requestAccess();
        assertTrue(state().checking);
        awaitCheck();
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(state().checking);
        assertEquals(result, state().lastResult);
    }

    @Test public void modeSurvivesRestartButGrantIsNeverRestoredOrRequestedOnStartup() throws Exception {
        assertFalse(state().rootSelected);
        assertNull(state().lastResult);
        check(GRANTED);
        assertTrue(state().rootSelected);
        manager = create(SUPPORTED);
        assertTrue(state().rootSelected);
        assertNull(state().lastResult);
        assertFalse(state().checking);
        manager.useNormalMode();
        manager = create(SUPPORTED);
        assertFalse(state().rootSelected);
        assertTrue(requests.isEmpty());
    }

    @Test public void onlyVerifiedRootCanChangeTheSavedDeveloperOptionsPreference() throws Exception {
        assertTrue(state().closeDeveloperOptions);
        manager.setCloseDeveloperOptions(false);
        assertTrue(state().closeDeveloperOptions);
        check(GRANTED);
        manager.setCloseDeveloperOptions(false);
        assertTrue(state().isVerified());
        assertFalse(state().closeDeveloperOptions);

        manager = create(SUPPORTED);
        assertFalse(state().isVerified());
        assertFalse(state().closeDeveloperOptions);
        manager.setCloseDeveloperOptions(true);
        assertFalse(state().closeDeveloperOptions);
        check(GRANTED);
        assertFalse(state().closeDeveloperOptions);
        manager.useNormalMode();
        manager.setCloseDeveloperOptions(true);
        assertFalse(create(SUPPORTED).state().getValue().closeDeveloperOptions);
        check(GRANTED);
        manager.setCloseDeveloperOptions(true);
        assertTrue(create(SUPPORTED).state().getValue().closeDeveloperOptions);
    }

    @Test public void failureClearsPreviousSelectionAndAllowsExplicitRetry() throws Exception {
        for (RootAccessProbe.Result failure : new RootAccessProbe.Result[]{DENIED, UNAVAILABLE, TIMEOUT, ERROR}) {
            check(GRANTED);
            assertTrue(state().rootSelected);
            check(failure);
            assertFalse(state().rootSelected);
            assertFalse(create(SUPPORTED).state().getValue().rootSelected);
        }
    }

    @Test public void verifiedRootControlsTheModuleAndNormalModeTurnsItOff() throws Exception {
        List<Boolean> switches = new ArrayList<>();
        manager = new RootModeManager(preferences, SUPPORTED, () -> {
            requests.add(Thread.currentThread());
            return reply;
        }, enabled -> {
            switches.add(enabled);
            return enabled ? RootMockLocationClient.Status.ACTIVE : RootMockLocationClient.Status.INACTIVE;
        });
        assertTrue(switches.isEmpty());
        check(GRANTED);
        assertTrue(state().isMockMarkerHidden());
        manager.setCloseDeveloperOptions(false);
        assertTrue(state().isMockMarkerHidden());
        manager.useNormalMode();
        assertFalse(state().isMockMarkerHidden());
        check(GRANTED);
        check(DENIED);
        assertFalse(state().isMockMarkerHidden());
        assertEquals(Arrays.asList(true, false, true, false), switches);
    }

    @Test public void rootGrantAloneDoesNotClaimToHideMockMarkers() throws Exception {
        check(GRANTED);
        assertTrue(state().isVerified());
        assertEquals(RootMockLocationClient.Status.UNAVAILABLE, state().mockStatus);
        assertFalse(state().isMockMarkerHidden());
        manager = create(SUPPORTED);
        assertEquals(RootMockLocationClient.Status.INACTIVE, state().mockStatus);
        assertFalse(state().isMockMarkerHidden());
    }

    @Test public void failedDisableRequiresExplicitCleanupBeforeAnotherAuthorization() throws Exception {
        AtomicBoolean rejectDisable = new AtomicBoolean(true);
        manager = new RootModeManager(preferences, SUPPORTED, () -> {
            requests.add(Thread.currentThread());
            return reply;
        }, enabled -> enabled ? RootMockLocationClient.Status.ACTIVE
                : rejectDisable.get() ? RootMockLocationClient.Status.DISABLE_FAILED
                : RootMockLocationClient.Status.INACTIVE);
        check(GRANTED);
        manager.useNormalMode();
        assertFalse(state().rootSelected);
        assertTrue(state().needsMockCleanup());
        manager.requestAccess();
        assertTrue(requests.isEmpty());
        assertFalse(state().checking);
        assertTrue(state().needsMockCleanup());
        rejectDisable.set(false);
        manager.useNormalMode();
        assertFalse(state().needsMockCleanup());
        check(GRANTED);
        assertTrue(state().isMockMarkerHidden());
    }

    @Test public void staleGrantCannotOverrideCancellationOrAnotherRequest() throws Exception {
        reply = GRANTED;
        manager.requestAccess();
        manager.requestAccess();
        awaitCheck();
        assertTrue(requests.isEmpty());
        manager.useNormalMode();
        assertFalse(state().checking);
        check(DENIED);
        assertFalse(state().rootSelected);
    }

    @Test public void cancellingAnActiveRequestInterruptsItAndIgnoresLateSuccess() throws Exception {
        CountDownLatch interrupted = new CountDownLatch(1);
        manager = new RootModeManager(preferences, SUPPORTED, () -> {
            requests.add(Thread.currentThread());
            try {
                new CountDownLatch(1).await(3, TimeUnit.SECONDS);
            } catch (InterruptedException cancelled) {
                interrupted.countDown();
            }
            return GRANTED;
        });
        manager.requestAccess();
        Thread worker = requests.poll(3, TimeUnit.SECONDS);
        assertNotNull(worker);
        manager.useNormalMode();
        assertTrue(interrupted.await(3, TimeUnit.SECONDS));
        worker.join(3000);
        assertFalse(worker.isAlive());
        shadowOf(Looper.getMainLooper()).idle();
        assertFalse(state().checking);
        assertFalse(state().rootSelected);
        assertNull(state().lastResult);
    }

    @Test public void deviceChangeClearsSelectionAndNeverLaunchesProbe() throws Exception {
        check(GRANTED);
        manager = create(OTHER_ANDROID);
        manager.requestAccess();
        assertFalse(state().checking);
        assertFalse(state().rootSelected);
        assertFalse(create(SUPPORTED).state().getValue().rootSelected);
        assertTrue(requests.isEmpty());
    }

    @Test public void onlyTargetK60OnAndroid15WithArm64Matches() {
        String[] arm64 = {"arm64-v8a"};
        assertEquals(SUPPORTED, evaluate("23013RK75C", "mondrian", 35, arm64));
        assertEquals(OTHER_MODEL, evaluate("23013PC75G", "mondrian", 35, arm64));
        assertEquals(OTHER_MODEL, evaluate("23013RK75C", "socrates", 35, arm64));
        assertEquals(OTHER_ANDROID, evaluate("23013RK75C", "mondrian", 34, arm64));
        assertEquals(OTHER_ANDROID, evaluate("23013RK75C", "mondrian", 36, arm64));
        assertEquals(OTHER_ABI, evaluate("23013RK75C", "mondrian", 35, new String[0]));
    }
}
