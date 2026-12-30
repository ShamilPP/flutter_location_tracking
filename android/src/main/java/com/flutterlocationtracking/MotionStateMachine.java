package com.flutterlocationtracking;

/**
 * Pure Java motion state machine tracking MOVING vs STATIONARY transitions
 * using an anchor coordinate, stationary radius, speed, and stop dwell timeout.
 */
public final class MotionStateMachine {
    public enum State {
        MOVING,
        STATIONARY
    }

    public static final class Transition {
        public final State state;
        public final boolean changed;

        Transition(State state, boolean changed) {
            this.state = state;
            this.changed = changed;
        }
    }

    private final double stationaryRadiusM;
    private final long stopTimeoutMs;
    private final double minMoveSpeedMps;

    private State state = State.MOVING;
    private boolean hasAnchor = false;
    private double anchorLat = 0.0;
    private double anchorLng = 0.0;
    private long anchorSinceMs = 0L;

    public MotionStateMachine(double stationaryRadiusM, long stopTimeoutMs, double minMoveSpeedMps) {
        this.stationaryRadiusM = Math.max(5.0, stationaryRadiusM);
        this.stopTimeoutMs = Math.max(10_000L, stopTimeoutMs);
        this.minMoveSpeedMps = Math.max(0.0, minMoveSpeedMps);
    }

    public synchronized State getState() {
        return state;
    }

    public synchronized boolean isStationary() {
        return state == State.STATIONARY;
    }

    public synchronized void reset() {
        state = State.MOVING;
        hasAnchor = false;
        anchorSinceMs = 0L;
    }

    public synchronized Transition update(double lat, double lng, double speedMps, long timestampMs) {
        if (!hasAnchor) {
            hasAnchor = true;
            anchorLat = lat;
            anchorLng = lng;
            anchorSinceMs = timestampMs;
            return new Transition(state, false);
        }

        double distFromAnchor = PositionFilter.distanceMeters(anchorLat, anchorLng, lat, lng);
        boolean outsideAnchor = distFromAnchor >= stationaryRadiusM;
        boolean fastEnough = Double.isFinite(speedMps) && speedMps >= Math.max(minMoveSpeedMps, 1.2);

        if (outsideAnchor || fastEnough) {
            anchorLat = lat;
            anchorLng = lng;
            anchorSinceMs = timestampMs;
            if (state == State.STATIONARY) {
                state = State.MOVING;
                return new Transition(state, true);
            }
            return new Transition(state, false);
        }

        if (state == State.MOVING && (timestampMs - anchorSinceMs) >= stopTimeoutMs) {
            state = State.STATIONARY;
            return new Transition(state, true);
        }

        return new Transition(state, false);
    }
}
