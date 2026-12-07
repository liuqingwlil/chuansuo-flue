package com.chuansuo.service;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.function.BooleanSupplier;

/** Tracks which test providers this service has registered and which accepted the latest update. */
final class LocationPublisher<Frame> {
    enum Provider { GPS, NETWORK }

    interface Backend<Frame> {
        void register(Provider provider);
        void enable(Provider provider);
        void send(Provider provider, Frame frame);
        void remove(Provider provider);
        void reportFailure(Provider provider, String operation, RuntimeException failure);
    }

    static final class Result {
        final boolean gps;
        final boolean network;
        final boolean permissionDenied;

        Result(boolean gps, boolean network, boolean permissionDenied) {
            this.gps = gps;
            this.network = network;
            this.permissionDenied = permissionDenied;
        }

        boolean sent() {
            return gps || network;
        }
    }

    private final Backend<Frame> backend;
    private final EnumSet<Provider> registered = EnumSet.noneOf(Provider.class);
    private final EnumSet<Provider> enabled = EnumSet.noneOf(Provider.class);
    private final EnumSet<Provider> denied = EnumSet.noneOf(Provider.class);
    private final EnumMap<Provider, String> failures = new EnumMap<>(Provider.class);

    LocationPublisher(Backend<Frame> backend) {
        this.backend = backend;
    }

    void prepare(BooleanSupplier current) {
        for (Provider provider : Provider.values()) {
            if (!current.getAsBoolean()) return;
            if (!registered.contains(provider)) {
                try {
                    backend.register(provider);
                    registered.add(provider);
                } catch (RuntimeException e) {
                    report(provider, "register", e);
                    continue;
                }
            }
            if (!current.getAsBoolean()) return;
            if (!enabled.contains(provider)) {
                try {
                    backend.enable(provider);
                    enabled.add(provider);
                } catch (RuntimeException e) {
                    report(provider, "enable", e);
                }
            }
        }
    }

    Result send(Frame frame, BooleanSupplier current) {
        EnumSet<Provider> sent = EnumSet.noneOf(Provider.class);
        for (Provider provider : enabled) {
            if (!current.getAsBoolean()) break;
            try {
                backend.send(provider, frame);
                failures.remove(provider);
                denied.remove(provider);
                sent.add(provider);
            } catch (RuntimeException e) {
                report(provider, "send", e);
            }
        }
        return new Result(sent.contains(Provider.GPS), sent.contains(Provider.NETWORK), !denied.isEmpty());
    }

    boolean close() {
        enabled.clear();
        Iterator<Provider> providers = registered.iterator();
        while (providers.hasNext()) {
            Provider provider = providers.next();
            try {
                backend.remove(provider);
                providers.remove();
            } catch (RuntimeException e) {
                report(provider, "remove", e);
            }
        }
        denied.clear();
        failures.clear();
        return registered.isEmpty();
    }

    private void report(Provider provider, String operation, RuntimeException failure) {
        if (failure instanceof SecurityException) {
            denied.add(provider);
        } else {
            denied.remove(provider);
        }
        String kind = operation + " " + failure.getClass().getSimpleName();
        if (!kind.equals(failures.put(provider, kind))) {
            backend.reportFailure(provider, operation, failure);
        }
    }
}
