package com.flutterlocationtracking;

/**
 * Pure Java GPS filtering, fix-age/clock guards, speed-consistency checks,
 * 1-fix boomerang spike confirmation, adaptive speed-based elasticity,
 * heading-angle triggering, and exponential backoff math (100% JVM unit-testable).
 */
public final class PositionFilter {
    private static final double EARTH_RADIUS_M = 6_371_000.0;
    public static final int DEFAULT_MAX_FIX_AGE_S = 15;
    public static final double ZERO_DELTA_MAX_JUMP_M = 30.0;
    public static final double MAX_PRE_SESSION_SKEW_MS = 2_000L;

    private PositionFilter() {}

    public static final class Params {
        public final int movingIntervalS;
        public final double movingDistanceM;
        public final double angleChangeDeg;
        public final int stationaryIntervalS;
        public final double normalMaxAccuracyM;
        public final double fallbackMaxAccuracyM;
        public final double extendedFallbackMaxAccuracyM;
        public final double maxSpeedMps;
        public final double minMoveSpeedMps;
        public final double minMoveDistanceM;
        public final double elasticityMultiplier;
        public final boolean disableElasticity;
        public final int maxFixAgeS;

        public Params(
                int movingIntervalS,
                double movingDistanceM,
                double angleChangeDeg,
                int stationaryIntervalS,
                double normalMaxAccuracyM,
                double fallbackMaxAccuracyM,
                double extendedFallbackMaxAccuracyM,
                double maxSpeedMps,
                double minMoveSpeedMps,
                double minMoveDistanceM
        ) {
            this(
                    movingIntervalS, movingDistanceM, angleChangeDeg, stationaryIntervalS,
                    normalMaxAccuracyM, fallbackMaxAccuracyM, extendedFallbackMaxAccuracyM,
                    maxSpeedMps, minMoveSpeedMps, minMoveDistanceM, 1.0, false, DEFAULT_MAX_FIX_AGE_S
            );
        }

        public Params(
                int movingIntervalS,
                double movingDistanceM,
                double angleChangeDeg,
                int stationaryIntervalS,
                double normalMaxAccuracyM,
                double fallbackMaxAccuracyM,
                double extendedFallbackMaxAccuracyM,
                double maxSpeedMps,
                double minMoveSpeedMps,
                double minMoveDistanceM,
                double elasticityMultiplier,
                boolean disableElasticity
        ) {
            this(
                    movingIntervalS, movingDistanceM, angleChangeDeg, stationaryIntervalS,
                    normalMaxAccuracyM, fallbackMaxAccuracyM, extendedFallbackMaxAccuracyM,
                    maxSpeedMps, minMoveSpeedMps, minMoveDistanceM,
                    elasticityMultiplier, disableElasticity, DEFAULT_MAX_FIX_AGE_S
            );
        }

        public Params(
                int movingIntervalS,
                double movingDistanceM,
                double angleChangeDeg,
                int stationaryIntervalS,
                double normalMaxAccuracyM,
                double fallbackMaxAccuracyM,
                double extendedFallbackMaxAccuracyM,
                double maxSpeedMps,
                double minMoveSpeedMps,
                double minMoveDistanceM,
                double elasticityMultiplier,
                boolean disableElasticity,
                int maxFixAgeS
        ) {
            this.movingIntervalS = Math.max(1, movingIntervalS);
            this.movingDistanceM = Math.max(0.0, movingDistanceM);
            this.angleChangeDeg = Math.max(0.0, angleChangeDeg);
            this.stationaryIntervalS = Math.max(1, stationaryIntervalS);
            this.normalMaxAccuracyM = Math.max(1.0, normalMaxAccuracyM);
            this.fallbackMaxAccuracyM = Math.max(this.normalMaxAccuracyM, fallbackMaxAccuracyM);
            this.extendedFallbackMaxAccuracyM = Math.max(this.fallbackMaxAccuracyM, extendedFallbackMaxAccuracyM);
            this.maxSpeedMps = Math.max(1.0, maxSpeedMps);
            this.minMoveSpeedMps = Math.max(0.0, minMoveSpeedMps);
            this.minMoveDistanceM = Math.max(0.0, minMoveDistanceM);
            this.elasticityMultiplier = Math.max(0.5, Math.min(elasticityMultiplier, 10.0));
            this.disableElasticity = disableElasticity;
            this.maxFixAgeS = Math.max(3, maxFixAgeS);
        }

        public static Params defaults() {
            return new Params(
                    20, 35.0, 30.0, 180,
                    35.0, 55.0, 75.0,
                    36.0, 1.0, 12.0,
                    1.0, false, DEFAULT_MAX_FIX_AGE_S
            );
        }
    }

    /**
     * Candidate fix held briefly for 1-point boomerang spike confirmation.
     */
    public static final class FixSample {
        public final double latitude;
        public final double longitude;
        public final double accuracy;
        public final double altitude;
        public final double speed;
        public final double heading;
        public final long timestampMs;
        public final boolean mocked;
        public final String provider;

        public FixSample(
                double latitude,
                double longitude,
                double accuracy,
                double altitude,
                double speed,
                double heading,
                long timestampMs,
                boolean mocked,
                String provider
        ) {
            this.latitude = latitude;
            this.longitude = longitude;
            this.accuracy = accuracy;
            this.altitude = altitude;
            this.speed = speed;
            this.heading = heading;
            this.timestampMs = timestampMs;
            this.mocked = mocked;
            this.provider = provider != null ? provider : "";
        }
    }

    public static final class SpikeDecision {
        public final FixSample emitFirst;
        public final FixSample emitSecond;
        public final boolean holdCurrent;
        public final boolean droppedPending;

        private SpikeDecision(FixSample emitFirst, FixSample emitSecond, boolean holdCurrent, boolean droppedPending) {
            this.emitFirst = emitFirst;
            this.emitSecond = emitSecond;
            this.holdCurrent = holdCurrent;
            this.droppedPending = droppedPending;
        }
    }

    /**
     * 1-fix pending confirmation buffer that eliminates single-point boomerang
     * GPS spikes (Point A -> fake Point B -> back to Point A) while still
     * preserving genuine fast movement (Point A -> B -> C near B).
     */
    public static final class SpikeGuard {
        private FixSample pending;

        public synchronized void reset() {
            pending = null;
        }

        public synchronized boolean hasPending() {
            return pending != null;
        }

        public synchronized FixSample getPending() {
            return pending;
        }

        public synchronized SpikeDecision process(
                Params params,
                boolean hasAnchor,
                double anchorLat,
                double anchorLng,
                long anchorTsMs,
                FixSample candidate
        ) {
            if (!hasAnchor) {
                pending = null;
                return new SpikeDecision(candidate, null, false, false);
            }

            if (pending == null) {
                if (isSuspiciousJump(anchorLat, anchorLng, anchorTsMs, candidate)) {
                    pending = candidate;
                    return new SpikeDecision(null, null, true, false);
                }
                return new SpikeDecision(candidate, null, false, false);
            }

            FixSample p = pending;
            double distAP = distanceMeters(anchorLat, anchorLng, p.latitude, p.longitude);
            double distAB = distanceMeters(anchorLat, anchorLng, candidate.latitude, candidate.longitude);
            double distPB = distanceMeters(p.latitude, p.longitude, candidate.latitude, candidate.longitude);
            double dtPB = Math.max(0.0, (candidate.timestampMs - p.timestampMs) / 1000.0);
            double speedPB = dtPB > 0.0 ? distPB / dtPB : (distPB > ZERO_DELTA_MAX_JUMP_M ? Double.POSITIVE_INFINITY : 0.0);

            // Next fix snapped back toward the original anchor -> drop the fake spike!
            double returnThreshold = Math.max(35.0, distAP * 0.45);
            if (distAB <= returnThreshold) {
                pending = null;
                return new SpikeDecision(candidate, null, false, true);
            }

            // Next fix stayed near / progressed smoothly from pending -> confirm both!
            boolean realisticPB = speedPB <= params.maxSpeedMps;
            boolean consistentWithP = distPB <= Math.max(60.0, distAP * 0.9) || distAB >= distAP * 0.7;
            if (realisticPB && consistentWithP && !isSuspiciousJump(p.latitude, p.longitude, p.timestampMs, candidate)) {
                pending = null;
                return new SpikeDecision(p, candidate, false, false);
            }

            // Next fix is another unrelated jump -> drop stale pending and hold the latest.
            pending = candidate;
            return new SpikeDecision(null, null, true, true);
        }
    }

    public static boolean isSuspiciousJump(
            double prevLat,
            double prevLng,
            long prevTsMs,
            FixSample candidate
    ) {
        double dist = distanceMeters(prevLat, prevLng, candidate.latitude, candidate.longitude);
        if (dist < 40.0) return false;
        double dtS = Math.max(0.0, (candidate.timestampMs - prevTsMs) / 1000.0);
        if (dtS <= 0.0) return true;
        double impliedSpeed = dist / dtS;
        double chipSpeed = (Double.isFinite(candidate.speed) && candidate.speed >= 0.0) ? candidate.speed : 0.0;
        // Suspicious when implied speed strongly exceeds reported chip speed,
        // or when a coarse fix jumps a long distance quickly.
        if (impliedSpeed > Math.max(chipSpeed * 2.5, 10.0)) return true;
        if (dist >= 75.0 && chipSpeed < 1.0) return true;
        if (candidate.accuracy > 25.0 && dist >= 55.0) return true;
        return false;
    }

    public static final class Evaluation {
        public final boolean accepted;
        public final String rejectReason;
        public final double distanceFromPrevM;
        public final double speedMps;
        public final double headingDeg;
        public final boolean isMoving;
        public final int deltaSeconds;
        public final double angleDeltaDeg;
        public final double effectiveDistanceFilterM;

        private Evaluation(
                boolean accepted,
                String rejectReason,
                double distanceFromPrevM,
                double speedMps,
                double headingDeg,
                boolean isMoving,
                int deltaSeconds,
                double angleDeltaDeg,
                double effectiveDistanceFilterM
        ) {
            this.accepted = accepted;
            this.rejectReason = rejectReason;
            this.distanceFromPrevM = distanceFromPrevM;
            this.speedMps = speedMps;
            this.headingDeg = headingDeg;
            this.isMoving = isMoving;
            this.deltaSeconds = deltaSeconds;
            this.angleDeltaDeg = angleDeltaDeg;
            this.effectiveDistanceFilterM = effectiveDistanceFilterM;
        }

        static Evaluation reject(String reason) {
            return new Evaluation(false, reason, 0, 0, 0, false, 0, 0, 0);
        }

        static Evaluation accept(
                double distanceFromPrevM,
                double speedMps,
                double headingDeg,
                boolean isMoving,
                int deltaSeconds,
                double angleDeltaDeg,
                double effectiveDistanceFilterM
        ) {
            return new Evaluation(
                    true, null, distanceFromPrevM, speedMps, headingDeg,
                    isMoving, deltaSeconds, angleDeltaDeg, effectiveDistanceFilterM
            );
        }
    }

    public static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2.0) * Math.sin(dLng / 2.0);
        double c = 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
        return EARTH_RADIUS_M * c;
    }

    /**
     * Shortest angular delta between two headings in degrees [0, 180].
     */
    public static double angleDeltaDegrees(double h1, double h2) {
        if (!Double.isFinite(h1) || !Double.isFinite(h2)) return 0.0;
        double diff = Math.abs(h1 - h2) % 360.0;
        return diff > 180.0 ? 360.0 - diff : diff;
    }

    public static double maxAllowedAccuracy(Params params, int staleSeconds) {
        if (staleSeconds >= 60) return params.extendedFallbackMaxAccuracyM;
        if (staleSeconds >= 30) return params.fallbackMaxAccuracyM;
        return params.normalMaxAccuracyM;
    }

    /**
     * Speed-based distance elasticity: scales the effective distance threshold
     * upward at highway speeds while keeping base precision at walking speed.
     */
    public static double computeEffectiveDistanceM(Params params, double speedMps) {
        if (params.disableElasticity || params.movingDistanceM <= 0.0) {
            return params.movingDistanceM;
        }
        double safeSpeed = (Double.isFinite(speedMps) && speedMps > 0.0) ? speedMps : 0.0;
        if (safeSpeed <= 5.0) {
            return params.movingDistanceM;
        }
        double speedSteps = Math.floor(safeSpeed / 5.0);
        double factor = 1.0 + (speedSteps * 0.5 * params.elasticityMultiplier);
        double scaled = params.movingDistanceM * factor;
        return Math.min(scaled, params.movingDistanceM * 10.0);
    }

    public static long computeBackoffMs(int attempt, long initialBackoffMs, long maxBackoffMs) {
        int clamped = Math.max(0, Math.min(attempt, 16));
        long delay = initialBackoffMs * (1L << clamped);
        if (delay <= 0L || delay > maxBackoffMs) return maxBackoffMs;
        return delay;
    }

    public static long clampTimestampMs(long rawTimeMs, long nowWallMs) {
        if (rawTimeMs <= 0L) return nowWallMs;
        // Reject wildly ancient timestamps (>10m behind) and future clock skew (>5s ahead).
        if (rawTimeMs < nowWallMs - (10 * 60_000L)) return nowWallMs;
        if (rawTimeMs > nowWallMs + 5_000L) return nowWallMs;
        return rawTimeMs;
    }

    public static Evaluation evaluate(
            Params params,
            boolean hasLastPoint,
            double lastLat,
            double lastLng,
            double lastHeading,
            long lastTimestampMs,
            double latitude,
            double longitude,
            double accuracy,
            double speed,
            double heading,
            long timestampMs,
            int staleSeconds,
            boolean currentlyStationary
    ) {
        return evaluate(
                params, hasLastPoint, lastLat, lastLng, lastHeading, lastTimestampMs,
                latitude, longitude, accuracy, speed, heading, timestampMs,
                staleSeconds, currentlyStationary, -1L, 0L
        );
    }

    public static Evaluation evaluate(
            Params params,
            boolean hasLastPoint,
            double lastLat,
            double lastLng,
            double lastHeading,
            long lastTimestampMs,
            double latitude,
            double longitude,
            double accuracy,
            double speed,
            double heading,
            long timestampMs,
            int staleSeconds,
            boolean currentlyStationary,
            long fixAgeMs,
            long sessionStartMs
    ) {
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || latitude < -90.0 || latitude > 90.0
                || longitude < -180.0 || longitude > 180.0) {
            return Evaluation.reject("invalid_coords");
        }
        if (!Double.isFinite(accuracy) || accuracy < 0.0) {
            return Evaluation.reject("invalid_accuracy");
        }
        // Reject stale cached OS fixes when hardware fix age is known.
        if (fixAgeMs >= 0L && fixAgeMs > params.maxFixAgeS * 1000L) {
            return Evaluation.reject("stale_fix");
        }
        // Reject cached fixes recorded prior to session start.
        if (sessionStartMs > 0L && timestampMs < sessionStartMs - MAX_PRE_SESSION_SKEW_MS) {
            return Evaluation.reject("pre_session_fix");
        }

        double safeSpeed = (Double.isFinite(speed) && speed >= 0.0) ? speed : 0.0;
        double safeHeading = Double.isFinite(heading) ? heading : 0.0;
        double maxAcc = maxAllowedAccuracy(params, staleSeconds);

        if (!hasLastPoint) {
            // Never seed the route anchor with a coarse cell-tower fix.
            double firstMaxAcc = staleSeconds >= 30
                    ? params.fallbackMaxAccuracyM
                    : params.normalMaxAccuracyM;
            if (accuracy > firstMaxAcc) {
                return Evaluation.reject("low_accuracy");
            }
            return Evaluation.accept(
                    0.0,
                    safeSpeed,
                    safeHeading,
                    safeSpeed >= params.minMoveSpeedMps,
                    0,
                    0.0,
                    params.movingDistanceM
            );
        }

        if (accuracy > maxAcc) {
            return Evaluation.reject("low_accuracy");
        }

        // Reject out-of-order fixes arriving after a newer timestamp.
        if (timestampMs < lastTimestampMs) {
            return Evaluation.reject("out_of_order");
        }

        long rawDeltaMs = timestampMs - lastTimestampMs;
        double exactDeltaS = rawDeltaMs / 1000.0;
        int deltaSeconds = (int) Math.min(rawDeltaMs / 1000L, 3600L);
        double rawDist = distanceMeters(lastLat, lastLng, latitude, longitude);

        // Reject large jump with zero/near-zero elapsed time (stale cached fix).
        if (exactDeltaS < 1.0 && rawDist > ZERO_DELTA_MAX_JUMP_M) {
            return Evaluation.reject("zero_delta_jump");
        }

        double impliedSpeed = exactDeltaS >= 1.0 ? (rawDist / exactDeltaS) : 0.0;

        // Reject unrealistic teleport spikes.
        if (exactDeltaS >= 1.0 && impliedSpeed > params.maxSpeedMps) {
            return Evaluation.reject("teleport_spike");
        }

        // Reject jumps where implied coordinate speed severely contradicts chip speed.
        if (exactDeltaS >= 1.0 && impliedSpeed > 12.0 && safeSpeed < 2.0) {
            return Evaluation.reject("speed_mismatch");
        }
        if (exactDeltaS >= 1.0 && exactDeltaS <= 30.0 && rawDist >= 60.0
                && impliedSpeed > Math.max(safeSpeed * 3.5, 12.0)) {
            return Evaluation.reject("speed_ratio_spike");
        }

        // Reject indoor/network static drift (fast displacement with zero chip speed & coarse accuracy),
        // while allowing slow real walking (<= 3.0 m/s) even if a device omits Doppler speed.
        if (rawDist > 35.0 && safeSpeed < 0.2 && accuracy > 12.0
                && (exactDeltaS < 1.0 || impliedSpeed > 3.0)) {
            return Evaluation.reject("static_drift");
        }

        double angleDelta = angleDeltaDegrees(lastHeading, safeHeading);
        // Guard against GPS circle jitter inflating distance when stationary.
        double noiseFloorM = Math.max(params.minMoveDistanceM, Math.min(accuracy * 0.75, 20.0));
        boolean isMoving = rawDist >= noiseFloorM || safeSpeed >= params.minMoveSpeedMps;
        double effectiveDistM = computeEffectiveDistanceM(params, safeSpeed);

        // Adaptive OR-based sampling gate.
        if (currentlyStationary && !isMoving) {
            if (deltaSeconds < params.stationaryIntervalS) {
                return Evaluation.reject("stationary_throttled");
            }
        } else if (isMoving) {
            boolean timeDue = deltaSeconds >= params.movingIntervalS;
            boolean distDue = effectiveDistM > 0.0 && rawDist >= effectiveDistM;
            boolean angleDue = params.angleChangeDeg > 0.0
                    && safeSpeed >= params.minMoveSpeedMps
                    && angleDelta >= params.angleChangeDeg;
            if (!timeDue && !distDue && !angleDue) {
                return Evaluation.reject("moving_throttled");
            }
        } else {
            if (deltaSeconds < params.movingIntervalS) {
                return Evaluation.reject("interval_throttled");
            }
        }

        return Evaluation.accept(
                isMoving ? rawDist : 0.0,
                safeSpeed,
                safeHeading,
                isMoving,
                deltaSeconds,
                angleDelta,
                effectiveDistM
        );
    }
}
