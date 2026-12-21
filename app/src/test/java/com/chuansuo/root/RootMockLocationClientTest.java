package com.chuansuo.root;

import android.app.Application;
import android.location.Location;
import android.os.Bundle;
import android.os.IBinder;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, application = Application.class)
public class RootMockLocationClientTest {
    @Test public void missingModuleNeverReceivesEnableOrBlocksNormalMode() {
        List<Boolean> commands = new ArrayList<>();
        RootMockLocationClient client = new RootMockLocationClient(request ->
                commands.add(request.getBoolean(MockLocationProtocol.ENABLED)));
        assertEquals(RootMockLocationClient.Status.UNAVAILABLE, client.setEnabled(true));
        assertEquals(RootMockLocationClient.Status.INACTIVE, client.setEnabled(false));
        assertEquals(Arrays.asList(false), commands);
    }

    @Test public void validRepliesFollowTheSwitchAndShareOneProcessLifetime() {
        List<IBinder> tokens = new ArrayList<>();
        RootMockLocationClient client = new RootMockLocationClient(request -> {
            assertEquals(MockLocationProtocol.VERSION, request.getInt(MockLocationProtocol.REQUEST_VERSION));
            tokens.add(request.getBinder(MockLocationProtocol.TOKEN));
            reply(request);
        });
        assertEquals(RootMockLocationClient.Status.ACTIVE, client.setEnabled(true));
        assertEquals(RootMockLocationClient.Status.INACTIVE, client.setEnabled(false));
        assertNotNull(tokens.get(0));
        assertSame(tokens.get(0), tokens.get(1));
        assertSame(tokens.get(0), tokens.get(2));
    }

    @Test public void incompatibleRepliesAndRejectedCommandsNeverReportSuccess() {
        RootMockLocationClient wrongVersion = new RootMockLocationClient(request ->
                request.putInt(MockLocationProtocol.RESPONSE_VERSION, MockLocationProtocol.VERSION + 1));
        assertEquals(RootMockLocationClient.Status.ERROR, wrongVersion.setEnabled(true));
        RootMockLocationClient rejected = new RootMockLocationClient(request -> {
            request.putBoolean(MockLocationProtocol.ENABLED, false);
            reply(request);
        });
        assertEquals(RootMockLocationClient.Status.ERROR, rejected.setEnabled(true));
        RootMockLocationClient exception = new RootMockLocationClient(request -> {
            throw new SecurityException("blocked");
        });
        assertEquals(RootMockLocationClient.Status.ERROR, exception.setEnabled(true));
        assertEquals(RootMockLocationClient.Status.INACTIVE, exception.setEnabled(false));
    }

    @Test public void aLostEnableReplyRequiresAnAcknowledgedDisableBeforeNormalMode() {
        AtomicInteger sent = new AtomicInteger();
        RootMockLocationClient client = new RootMockLocationClient(request -> {
            int command = sent.incrementAndGet();
            if (command == 1) {
                assertFalse(request.getBoolean(MockLocationProtocol.ENABLED));
                reply(request);
            } else if (command == 2) {
                assertTrue(request.getBoolean(MockLocationProtocol.ENABLED));
                throw new IllegalStateException("Reply lost after enabling");
            }
        });
        assertEquals(RootMockLocationClient.Status.ERROR, client.setEnabled(true));
        assertEquals(RootMockLocationClient.Status.DISABLE_FAILED, client.setEnabled(false));
        assertEquals(RootMockLocationClient.Status.DISABLE_FAILED, client.setEnabled(false));
        assertEquals(4, sent.get());
    }

    @Test public void failedDisableCanBeRetriedAndTheNextEnablePreparesAgain() {
        AtomicBoolean loseDisableReply = new AtomicBoolean();
        List<Boolean> commands = new ArrayList<>();
        RootMockLocationClient client = new RootMockLocationClient(request -> {
            boolean enabled = request.getBoolean(MockLocationProtocol.ENABLED);
            commands.add(enabled);
            if (!enabled && loseDisableReply.get()) return;
            reply(request);
        });
        assertEquals(RootMockLocationClient.Status.ACTIVE, client.setEnabled(true));
        loseDisableReply.set(true);
        assertEquals(RootMockLocationClient.Status.DISABLE_FAILED, client.setEnabled(false));
        loseDisableReply.set(false);
        assertEquals(RootMockLocationClient.Status.INACTIVE, client.setEnabled(false));
        assertEquals(RootMockLocationClient.Status.INACTIVE, client.setEnabled(false));
        assertEquals(RootMockLocationClient.Status.ACTIVE, client.setEnabled(true));
        assertEquals(Arrays.asList(false, true, false, false, false, true), commands);
    }

    @Test public void rejectedOrExceptionalDisableNeverClaimsThatAnActiveModuleIsOff() {
        for (boolean exception : new boolean[]{false, true}) {
            AtomicBoolean disable = new AtomicBoolean();
            RootMockLocationClient client = new RootMockLocationClient(request -> {
                if (disable.get()) {
                    if (exception) throw new SecurityException("blocked");
                    request.putBoolean(MockLocationProtocol.ENABLED, true);
                }
                reply(request);
            });
            assertEquals(RootMockLocationClient.Status.ACTIVE, client.setEnabled(true));
            disable.set(true);
            assertEquals(RootMockLocationClient.Status.DISABLE_FAILED, client.setEnabled(false));
        }
    }

    @Test public void versionAcknowledgementWithoutAWorkingParcelProbeNeverActivatesHiding() {
        for (int failure = 0; failure < 3; failure++) {
            int kind = failure;
            RootMockLocationClient client = new RootMockLocationClient(request -> {
                reply(request);
                if (!request.getBoolean(MockLocationProtocol.ENABLED)) return;
                if (kind == 0) {
                    request.remove(MockLocationProtocol.PROBE);
                } else {
                    Location probe = request.getParcelable(MockLocationProtocol.PROBE);
                    if (kind == 1) probe.setMock(true);
                    else probe.setProvider("gps");
                }
            });
            assertEquals(RootMockLocationClient.Status.ERROR, client.setEnabled(true));
            assertEquals(RootMockLocationClient.Status.INACTIVE, client.setEnabled(false));
        }
    }

    @Test public void disableRequiresTheProbeToRegainItsMockFlag() {
        AtomicBoolean keepHidden = new AtomicBoolean();
        RootMockLocationClient client = new RootMockLocationClient(request -> {
            reply(request);
            if (keepHidden.get()) {
                Location probe = request.getParcelable(MockLocationProtocol.PROBE);
                probe.setMock(false);
            }
        });
        assertEquals(RootMockLocationClient.Status.ACTIVE, client.setEnabled(true));
        keepHidden.set(true);
        assertEquals(RootMockLocationClient.Status.DISABLE_FAILED, client.setEnabled(false));
        keepHidden.set(false);
        assertEquals(RootMockLocationClient.Status.INACTIVE, client.setEnabled(false));
    }

    private static void reply(Bundle request) {
        request.putInt(MockLocationProtocol.RESPONSE_VERSION, MockLocationProtocol.VERSION);
        Location received = new Location(MockLocationProtocol.PROBE_PROVIDER);
        received.setMock(!request.getBoolean(MockLocationProtocol.ENABLED));
        request.putParcelable(MockLocationProtocol.PROBE, received);
    }
}
