package com.chuansuo.root.hook;

import android.app.Application;
import android.location.Location;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(application = Application.class, sdk = 35)
public class MockLocationSessionsTest {
    private static final int OWNER = 10123;
    private static final int OTHER = 10456;
    private final MockLocationSessions sessions = new MockLocationSessions();

    @Test public void onlyOutgoingCopyLosesTheMarkerAndOriginalRemainsCleanable() {
        assertTrue(sessions.setEnabled(OWNER, new Lifetime(), true));
        Location submitted = point();
        Location cached = sessions.submitted(OWNER, submitted);
        cached.setMock(true); // Android 的 MockLocationProvider 在提交后设置。
        Location outgoing = sessions.outgoing(cached);

        assertNotSame(submitted, cached);
        assertNotSame(cached, outgoing);
        assertFalse(submitted.isMock());
        assertTrue(cached.isMock());
        assertFalse(outgoing.isMock());
        assertEquals(120.1, outgoing.getLongitude(), 0);
        assertEquals(30.2, outgoing.getLatitude(), 0);
        assertEquals(3.0f, outgoing.getAccuracy(), 0);
        assertEquals(1000, outgoing.getTime());
        assertEquals("preserved", outgoing.getExtras().getString("source_note"));
        assertEquals(1, outgoing.getExtras().size());
        assertEquals(1, submitted.getExtras().size());
        Parcel parcel = Parcel.obtain();
        try {
            outgoing.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            Location received = Location.CREATOR.createFromParcel(parcel);
            assertFalse(received.isMock());
            assertEquals(outgoing.getExtras().keySet(), received.getExtras().keySet());
        } finally {
            parcel.recycle();
        }
    }

    @Test public void anotherUidCannotReuseAnAuthorizedSourcesInternalTag() {
        sessions.setEnabled(OWNER, new Lifetime(), true);
        Location authorized = sessions.submitted(OWNER, point());
        authorized.setMock(true);
        Location unrelated = sessions.submitted(OTHER, authorized);
        assertTrue(unrelated.isMock());
        assertEquals(1, unrelated.getExtras().size());
        assertNull(sessions.outgoing(unrelated));
        assertSame(unrelated, sessions.submitted(OTHER, unrelated));
        assertFalse(sessions.outgoing(authorized).isMock());
    }

    @Test public void disablingRestoresMockFlagEvenForPreviouslyCachedPositions() {
        sessions.setEnabled(OWNER, new Lifetime(), true);
        Location cached = sessions.submitted(OWNER, point());
        cached.setMock(true);
        assertFalse(sessions.outgoing(cached).isMock());
        assertFalse(sessions.setEnabled(OWNER, null, false));
        Location restored = sessions.outgoing(cached);
        assertTrue(restored.isMock());
        assertEquals(1, restored.getExtras().size());
        assertTrue(cached.isMock());
        sessions.setEnabled(OWNER, new Lifetime(), true);
        assertTrue("重新开启不能把上次会话缓存重新视为新位置", sessions.outgoing(cached).isMock());
    }

    @Test public void deathClearsOnlyTheAffectedSessionAndLateDeathCannotClearReplacement() {
        Lifetime old = new Lifetime();
        Lifetime replacement = new Lifetime();
        Lifetime other = new Lifetime();
        sessions.setEnabled(OWNER, old, true);
        IBinder.DeathRecipient lateDeath = old.listeners.get(0);
        sessions.setEnabled(OTHER, other, true);
        sessions.setEnabled(OWNER, replacement, true);
        lateDeath.binderDied();
        Location cached = sessions.submitted(OWNER, point());
        cached.setMock(true);
        assertFalse(sessions.outgoing(cached).isMock());
        replacement.die();
        assertTrue(sessions.outgoing(cached).isMock());
        Location otherLocation = sessions.submitted(OTHER, point());
        otherLocation.setMock(true);
        assertFalse(sessions.outgoing(otherLocation).isMock());
    }

    @Test public void missingDeadOrUnlinkableTokensNeverLeaveAnEarlierSessionEnabled() {
        for (Lifetime token : new Lifetime[]{null, dead(), rejected()}) {
            sessions.setEnabled(OWNER, new Lifetime(), true);
            Location cached = sessions.submitted(OWNER, point());
            cached.setMock(true);
            assertFalse(sessions.setEnabled(OWNER, token, true));
            assertTrue(sessions.outgoing(cached).isMock());
        }
    }

    @Test public void reusingTheSameLiveTokenRetainsCachedPositionsUntilExplicitlyDisabled() {
        Lifetime token = new Lifetime();
        sessions.setEnabled(OWNER, token, true);
        Location cached = sessions.submitted(OWNER, point());
        cached.setMock(true);
        assertTrue(sessions.setEnabled(OWNER, token, true));
        assertFalse(sessions.outgoing(cached).isMock());
        assertEquals(1, token.listeners.size());
        assertFalse(sessions.setEnabled(OWNER, token, false));
        assertTrue(token.listeners.isEmpty());
    }

    @Test public void coarseFixCarriesOnlyInternalSourceWithoutRestoringFineExtrasOrCoordinates() {
        sessions.setEnabled(OWNER, new Lifetime(), true);
        Location fine = sessions.submitted(OWNER, point());
        fine.setMock(true);
        Location coarse = new Location(fine);
        coarse.setLatitude(30);
        coarse.setLongitude(120);
        coarse.setAccuracy(2000);
        coarse.setExtras(null); // Android 15 LocationFudger 的隐私处理。
        Location tagged = sessions.coarse(fine, coarse);
        assertNotSame(coarse, tagged);
        assertNull(coarse.getExtras());
        assertTrue(tagged.isMock());
        Location outgoing = sessions.outgoing(tagged);
        assertFalse(outgoing.isMock());
        assertNull(outgoing.getExtras());
        assertEquals(30, outgoing.getLatitude(), 0);
        assertEquals(120, outgoing.getLongitude(), 0);
        assertEquals(2000, outgoing.getAccuracy(), 0);
        sessions.setEnabled(OWNER, null, false);
        assertTrue(sessions.outgoing(tagged).isMock());
        assertSame(coarse, sessions.coarse(fine, coarse));
    }

    @Test public void normalAndRealLocationsRetainTheirOriginalFlags() {
        Location normal = point();
        normal.setMock(true);
        assertSame(normal, sessions.submitted(OWNER, normal));
        assertNull(sessions.outgoing(normal));
        sessions.setEnabled(OWNER, new Lifetime(), true);
        Location real = point();
        assertNull(sessions.outgoing(real));
        Location taggedReal = sessions.submitted(OWNER, real);
        assertFalse(sessions.outgoing(taggedReal).isMock());
        assertFalse(real.isMock());
    }

    private static Location point() {
        Location location = new Location("gps");
        location.setLongitude(120.1);
        location.setLatitude(30.2);
        location.setAccuracy(3);
        location.setTime(1000);
        location.setElapsedRealtimeNanos(900_000_000L);
        Bundle extras = new Bundle();
        extras.putString("source_note", "preserved");
        location.setExtras(extras);
        return location;
    }

    private static Lifetime dead() {
        Lifetime token = new Lifetime();
        token.alive = false;
        return token;
    }

    private static Lifetime rejected() {
        Lifetime token = new Lifetime();
        token.reject = true;
        return token;
    }

    private static class Lifetime extends Binder {
        final List<IBinder.DeathRecipient> listeners = new ArrayList<>();
        boolean alive = true;
        boolean reject;

        @Override public boolean isBinderAlive() { return alive; }
        @Override public void linkToDeath(IBinder.DeathRecipient recipient, int flags) {
            if (reject) throw new IllegalStateException("Death listener unavailable");
            listeners.add(recipient);
        }
        @Override public boolean unlinkToDeath(IBinder.DeathRecipient recipient, int flags) {
            return listeners.remove(recipient);
        }
        void die() {
            alive = false;
            for (IBinder.DeathRecipient listener : new ArrayList<>(listeners)) listener.binderDied();
        }
    }
}
