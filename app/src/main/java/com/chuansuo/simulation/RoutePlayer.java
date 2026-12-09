package com.chuansuo.simulation;

import com.chuansuo.model.Coordinate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Clock-driven playback; separate GPX segments are never joined by a fake line. */
public final class RoutePlayer {
    public enum State { RUNNING, PAUSED, FINISHED }

    public static final class Playback {
        public final List<Coordinate> points;
        public final State state;
        public final double progress;
        public final int reachedNode;

        private Playback(List<Coordinate> points, State state, double progress, int reachedNode) {
            this.points = points;
            this.state = state;
            this.progress = progress;
            this.reachedNode = reachedNode;
        }
    }

    private final List<Coordinate> points;
    private final double[] cumulative;
    private final double total;
    private final boolean loop;
    private double speed;
    private double traveled;
    private long lastMillis;
    private double bearing;
    private int reachedNode;
    private int selectedNode = -1;
    private State state = State.RUNNING;

    public RoutePlayer(List<Coordinate> source, double speed, boolean loop, long now) {
        if (source.size() < 2) throw new IllegalArgumentException("线路至少需要两个节点");
        points = Collections.unmodifiableList(new ArrayList<>(source));
        cumulative = new double[points.size()];
        for (int i = 1; i < points.size(); i++) {
            cumulative[i] = cumulative[i - 1] + (points.get(i).segment == points.get(i - 1).segment
                    ? points.get(i - 1).distanceTo(points.get(i)) : 0);
        }
        total = cumulative[cumulative.length - 1];
        if (total < 0.01) throw new IllegalArgumentException("线路长度不足");
        setSpeed(speed, now);
        this.loop = loop;
        lastMillis = now;
    }

    public synchronized Coordinate tick(long now) {
        if (now < lastMillis) now = lastMillis;
        if (state == State.RUNNING && now > lastMillis) {
            selectedNode = -1;
            traveled += speed * (now - lastMillis) / 1000.0;
            if (traveled >= total) {
                if (loop) traveled %= total;
                else { traveled = total; state = State.FINISHED; }
            }
        }
        lastMillis = now;
        if (selectedNode >= 0) {
            reachedNode = selectedNode;
            Coordinate point = points.get(selectedNode);
            int next = selectedNode + 1;
            bearing = next < points.size() && cumulative[next] > traveled ? point.bearingTo(points.get(next)) : 0;
            return point;
        }
        // The last node at a given distance is the start of the next GPX segment at a break.
        int low = 1, high = cumulative.length;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (cumulative[mid] <= traveled) low = mid + 1;
            else high = mid;
        }
        reachedNode = low - 1;
        Coordinate start = points.get(reachedNode);
        if (low == points.size()) return start;
        Coordinate end = points.get(low);
        double fraction = (traveled - cumulative[reachedNode]) / (cumulative[low] - cumulative[reachedNode]);
        Coordinate position = fraction == 0 ? start : start.interpolate(end, fraction);
        bearing = position.bearingTo(end);
        return position;
    }

    synchronized void seekProgress(double progress, long now) {
        if (!Double.isFinite(progress) || progress < 0 || progress > 1) return;
        int node = progress == 0 ? 0 : progress == 1 ? points.size() - 1 : -1;
        seek(total * progress, node, now);
    }

    synchronized void seekNode(int index, long now) {
        if (index < 0 || index >= points.size()) return;
        seek(cumulative[index], index, now);
    }

    private void seek(double distance, int node, long now) {
        traveled = distance;
        selectedNode = node;
        lastMillis = Math.max(lastMillis, now);
        if (!loop && node == points.size() - 1) state = State.FINISHED;
        else if (state == State.FINISHED) state = State.PAUSED;
    }

    public synchronized void pause(long now) { tick(now); if (state == State.RUNNING) state = State.PAUSED; }
    public synchronized void resume(long now) { if (state == State.PAUSED) { lastMillis = now; state = State.RUNNING; } }
    public synchronized void setSpeed(double value, long now) {
        if (!Double.isFinite(value) || value <= 0 || value > 100) throw new IllegalArgumentException("速度需为 0～100 米/秒（不含 0）");
        if (speed > 0) tick(now);
        speed = value;
    }
    public synchronized double progress() { return traveled / total; }
    synchronized Playback playback() { return new Playback(points, state, progress(), reachedNode); }
    synchronized double bearing() { return bearing; }
    public synchronized State state() { return state; }
    public synchronized double speed() { return speed; }
    public double lengthMeters() { return total; }
}
