package com.chuansuo.simulation;

import com.chuansuo.model.Coordinate;

/** Advances one position for the service, route controls and joystick. */
public final class SimulationEngine {
    public enum Mode { FIXED, JOYSTICK, ROUTE }

    public static final class Sample {
        public final Coordinate position;
        public final float speed;
        public final float bearing;
        public final long elapsedRealtimeMillis;
        public final RoutePlayer.Playback route;

        private Sample(Coordinate position, float speed, float bearing, long elapsedRealtimeMillis,
                       RoutePlayer.Playback route) {
            this.position = position;
            this.speed = speed;
            this.bearing = bearing;
            this.elapsedRealtimeMillis = elapsedRealtimeMillis;
            this.route = route;
        }
    }

    private Coordinate position = new Coordinate(117.027707, 36.667662, 55);
    private Mode mode = Mode.FIXED;
    private RoutePlayer player;
    private long lastMillis;
    private double joystickSpeed;
    private double bearing;

    public synchronized void setPosition(Coordinate point) {
        stopRoute();
        position = point;
    }

    public synchronized void startRoute(RoutePlayer route) {
        player = route;
        mode = Mode.ROUTE;
        joystickSpeed = 0;
        position = route.tick(0);
        bearing = route.bearing();
    }

    public synchronized Sample sample(long now) {
        advance(now);
        return new Sample(position, speed(), (float) bearing % 360, lastMillis,
                player == null ? null : player.playback());
    }

    public synchronized Coordinate tick(long now) {
        advance(now);
        return position;
    }

    private void advance(long now) {
        long currentMillis = Math.max(lastMillis, now);
        if (player != null) {
            position = player.tick(currentMillis);
            bearing = player.bearing();
        } else if (joystickSpeed > 0 && currentMillis > lastMillis) {
            double distance = joystickSpeed * ((currentMillis - lastMillis) / 1000.0);
            position = position.destination(distance, bearing);
        }
        lastMillis = currentMillis;
    }

    public synchronized void setJoystickInput(boolean continuous, double metersPerSecond,
                                              double bearingDegrees, long now) {
        if (!Double.isFinite(metersPerSecond) || metersPerSecond < 0
                || metersPerSecond > Float.MAX_VALUE || !Double.isFinite(bearingDegrees)) return;
        if (metersPerSecond == 0 && player != null) return;
        advance(now);
        if (metersPerSecond == 0) {
            joystickSpeed = 0;
            return;
        }

        player = null;
        mode = Mode.JOYSTICK;
        bearing = (bearingDegrees % 360 + 360) % 360;
        joystickSpeed = continuous ? metersPerSecond : 0;
        if (!continuous) {
            // A direction-button tap moves by one second's distance, then holds that point.
            position = position.destination(metersPerSecond, bearing);
        }
    }

    public synchronized void pause(long now) {
        if (player == null) return;
        advance(now);
        player.pause(lastMillis);
    }

    public synchronized void resume(long now) {
        if (player == null) return;
        advance(now);
        player.resume(lastMillis);
    }

    public synchronized void setRouteSpeed(double value, long now) {
        if (player == null) return;
        player.setSpeed(value, Math.max(lastMillis, now));
        advance(now);
    }

    public synchronized void seekRouteProgress(double progress, long now) {
        if (player != null) player.seekProgress(progress, Math.max(lastMillis, now));
    }

    public synchronized void seekRouteNode(int index, long now) {
        if (player != null) player.seekNode(index, Math.max(lastMillis, now));
    }

    public synchronized void stopRoute() {
        player = null;
        mode = Mode.FIXED;
        joystickSpeed = 0;
        bearing = 0;
    }

    public synchronized Coordinate currentPosition() { return position; }
    public synchronized Mode mode() { return mode; }
    public synchronized RoutePlayer route() { return player; }
    public synchronized float speed() {
        if (player == null) return (float) joystickSpeed;
        return player.state() == RoutePlayer.State.RUNNING ? (float) player.speed() : 0;
    }
}
