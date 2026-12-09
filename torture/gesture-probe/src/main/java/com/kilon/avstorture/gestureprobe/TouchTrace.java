package com.kilon.avstorture.gestureprobe;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Window-local observations, with no Android dependencies or touch policy. */
final class TouchTrace {
    private static final int CAPACITY = 32;
    private static final long MOVE_SAMPLE_MS = 45;
    private final ArrayDeque<String> rows = new ArrayDeque<>(CAPACITY);
    private long downTime = -1;
    private long lastSample = Long.MIN_VALUE;
    private int pointerId = -1;
    private float x0, y0, maxDx, maxDy, maxDistance;
    private int moves, history;

    void start(int id, long time, float x, float y) {
        pointerId = id;
        downTime = time;
        x0 = x;
        y0 = y;
        maxDx = maxDy = maxDistance = 0;
        moves = history = 0;
        lastSample = Long.MIN_VALUE;
    }

    int primary() { return pointerId; }
    void discardPrimary() { pointerId = -1; }

    void observe(float x, float y, boolean historical) {
        float dx = Math.abs(x - x0);
        float dy = Math.abs(y - y0);
        maxDx = Math.max(maxDx, dx);
        maxDy = Math.max(maxDy, dy);
        maxDistance = Math.max(maxDistance, (float) Math.hypot(dx, dy));
        if (historical) history++;
    }

    boolean move(long time) {
        moves++;
        if (lastSample != Long.MIN_VALUE && time >= lastSample && time - lastSample < MOVE_SAMPLE_MS) return false;
        lastSample = time;
        return true;
    }

    void append(String row) {
        if (rows.size() == CAPACITY) rows.removeFirst();
        rows.addLast(row);
    }

    List<String> rows() { return Collections.unmodifiableList(new ArrayList<>(rows)); }

    void reset() {
        downTime = -1;
        discardPrimary();
        rows.clear();
        maxDx = maxDy = maxDistance = 0;
        moves = history = 0;
    }

    Summary end(long time) {
        Summary summary = downTime < 0 ? null : new Summary(
                Math.max(0, time - downTime), maxDx, maxDy, maxDistance, moves, history);
        downTime = -1;
        discardPrimary();
        return summary;
    }

    static final class Summary {
        final long duration;
        final float maxDx, maxDy, distance;
        final int moves, history;

        private Summary(long duration, float maxDx, float maxDy, float distance, int moves, int history) {
            this.duration = duration;
            this.maxDx = maxDx;
            this.maxDy = maxDy;
            this.distance = distance;
            this.moves = moves;
            this.history = history;
        }
    }
}
