package com.chuansuo.service;

import static com.chuansuo.service.LocationPublisher.Provider.GPS;
import static com.chuansuo.service.LocationPublisher.Provider.NETWORK;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class LocationPublisherTest {
    @Test
    public void registersEnablesAndSendsTheSameFrameToBothProviders() {
        Backend backend = new Backend();
        LocationPublisher<Object> publisher = new LocationPublisher<>(backend);
        Object frame = new Object();

        publisher.prepare(() -> true);
        LocationPublisher.Result result = publisher.send(frame, () -> true);

        assertTrue(result.gps);
        assertTrue(result.network);
        assertEquals(List.of("register GPS", "enable GPS", "register NETWORK", "enable NETWORK", "send GPS", "send NETWORK"),
                backend.events);
        assertSame(frame, backend.frames.get(GPS));
        assertSame(frame, backend.frames.get(NETWORK));
    }

    @Test
    public void partialStartupOnlyRemovesProvidersRegisteredByThisSession() {
        Backend backend = new Backend();
        backend.registrationFailure = NETWORK;
        LocationPublisher<Object> publisher = new LocationPublisher<>(backend);

        publisher.prepare(() -> true);
        LocationPublisher.Result result = publisher.send(new Object(), () -> true);
        publisher.close();
        publisher.close();

        assertTrue(result.sent());
        assertTrue(result.gps);
        assertFalse(result.network);
        assertEquals(List.of("register GPS", "enable GPS", "register NETWORK", "send GPS", "remove GPS"), backend.events);
    }

    @Test
    public void registeredProviderIsCleanedUpEvenIfEnableFailed() {
        Backend backend = new Backend();
        backend.enableFailure = GPS;
        LocationPublisher<Object> publisher = new LocationPublisher<>(backend);

        publisher.prepare(() -> true);
        LocationPublisher.Result result = publisher.send(new Object(), () -> true);
        publisher.close();

        assertFalse(result.gps);
        assertTrue(result.network);
        assertEquals(List.of("register GPS", "enable GPS", "register NETWORK", "enable NETWORK", "send NETWORK",
                "remove GPS", "remove NETWORK"), backend.events);
    }

    @Test
    public void cleanupFailureStopsPublicationAndOnlyRetriesUnremovedProviders() {
        Backend backend = new Backend();
        backend.removalFailure = GPS;
        LocationPublisher<Object> publisher = new LocationPublisher<>(backend);
        publisher.prepare(() -> true);

        assertFalse(publisher.close());
        assertFalse(publisher.send(new Object(), () -> true).sent());

        backend.removalFailure = null;
        assertTrue(publisher.close());
        assertTrue(publisher.close());
        assertEquals(List.of("register GPS", "enable GPS", "register NETWORK", "enable NETWORK",
                "remove GPS", "remove NETWORK", "remove GPS"), backend.events);
    }

    @Test
    public void permissionRevocationDuringPlaybackReportsBothSourcesUnavailable() {
        Backend backend = new Backend();
        LocationPublisher<Object> publisher = new LocationPublisher<>(backend);

        publisher.prepare(() -> true);
        assertTrue(publisher.send(new Object(), () -> true).sent());
        backend.rejectSends = true;

        LocationPublisher.Result result = publisher.send(new Object(), () -> true);

        assertFalse(result.sent());
        assertTrue(result.permissionDenied);
    }

    @Test
    public void aPartiallyFailingProviderCanRecoverLaterInTheSameSession() {
        Backend backend = new Backend();
        LocationPublisher<Object> publisher = new LocationPublisher<>(backend);
        backend.sendFailure = GPS;
        publisher.prepare(() -> true);

        LocationPublisher.Result degraded = publisher.send(new Object(), () -> true);
        backend.sendFailure = null;
        LocationPublisher.Result recovered = publisher.send(new Object(), () -> true);

        assertFalse(degraded.gps);
        assertTrue(degraded.network);
        assertTrue(recovered.gps);
        assertTrue(recovered.network);
    }

    @Test
    public void stopDuringAFrameSkipsTheOtherProviderAndClearsItsRegistrationsBeforeRestart() {
        Backend backend = new Backend();
        LocationPublisher<Object> publisher = new LocationPublisher<>(backend);
        AtomicBoolean running = new AtomicBoolean(true);
        backend.onSend = () -> running.set(false);

        publisher.prepare(running::get);
        publisher.send(new Object(), running::get);
        publisher.close();
        backend.onSend = () -> {};
        running.set(true);
        publisher.prepare(running::get);
        LocationPublisher.Result next = publisher.send(new Object(), running::get);

        assertEquals(List.of("register GPS", "enable GPS", "register NETWORK", "enable NETWORK", "send GPS",
                "remove GPS", "remove NETWORK", "register GPS", "enable GPS", "register NETWORK", "enable NETWORK",
                "send GPS", "send NETWORK"), backend.events);
        assertTrue(next.gps);
        assertTrue(next.network);
    }

    private static final class Backend implements LocationPublisher.Backend<Object> {
        final List<String> events = new ArrayList<>();
        final Map<LocationPublisher.Provider, Object> frames = new EnumMap<>(LocationPublisher.Provider.class);
        LocationPublisher.Provider registrationFailure;
        LocationPublisher.Provider enableFailure;
        LocationPublisher.Provider removalFailure;
        LocationPublisher.Provider sendFailure;
        boolean rejectSends;
        Runnable onSend = () -> {};

        @Override public void register(LocationPublisher.Provider provider) {
            events.add("register " + provider);
            if (provider == registrationFailure) throw new IllegalArgumentException();
        }

        @Override public void enable(LocationPublisher.Provider provider) {
            events.add("enable " + provider);
            if (provider == enableFailure) throw new IllegalArgumentException();
        }

        @Override public void send(LocationPublisher.Provider provider, Object frame) {
            events.add("send " + provider);
            if (rejectSends) throw new SecurityException();
            if (provider == sendFailure) throw new IllegalArgumentException();
            frames.put(provider, frame);
            onSend.run();
        }

        @Override public void remove(LocationPublisher.Provider provider) {
            events.add("remove " + provider);
            if (provider == removalFailure) throw new SecurityException();
        }

        @Override public void reportFailure(LocationPublisher.Provider provider, String operation, RuntimeException failure) {}
    }
}
