package com.flutterlocationtracking;

/**
 * Pure Java GPS filtering, adaptive speed-based elasticity, heading-angle
 * triggering, and exponential backoff math (100% JVM unit-testable).
 */
public final class PositionFilter {
    private static final double EARTH_RADIUS_M = 6_371_000.0;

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
                    maxSpeedMps, minMoveSpeedMps, minMoveDistanceM, 1.0, false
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
        }

        public static Params defaults() {
            return new Params(10, 15.0, 25.0, 60, 45.0, 100.0, 150.0, 50.0, 0.8, 5.0, 1.0, false);
        }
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
        // Scale gently once speed exceeds ~5 m/s (18 km/h), capped at 10x base distance.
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
        if (!Double.isFinite(latitude) || !Double.isFinite(longitude)
                || latitude < -90.0 || latitude > 90.0
                || longitude < -180.0 || longitude > 180.0) {
            return Evaluation.reject("invalid_coords");
        }
        if (!Double.isFinite(accuracy) || accuracy < 0.0) {
            return Evaluation.reject("invalid_accuracy");
        }

        double safeSpeed = (Double.isFinite(speed) && speed >= 0.0) ? speed : 0.0;
        double safeHeading = Double.isFinite(heading) ? heading : 0.0;

        if (!hasLastPoint) {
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

        double maxAcc = maxAllowedAccuracy(params, staleSeconds);
        if (accuracy > maxAcc) {
            return Evaluation.reject("low_accuracy");
        }

        long rawDeltaS = Math.max(0L, (timestampMs - lastTimestampMs) / 1000L);
        int deltaSeconds = (int) Math.min(rawDeltaS, 3600L);
        double rawDist = distanceMeters(lastLat, lastLng, latitude, longitude);

        // Reject unrealistic teleport spikes.
        if (deltaSeconds > 0 && (rawDist / deltaSeconds) > params.maxSpeedMps) {
            return Evaluation.reject("teleport_spike");
        }
        // Reject large jump with zero elapsed timestamp (stale cached fix).
        if (deltaSeconds == 0 && rawDist > 200.0) {
            return Evaluation.reject("zero_delta_jump");
        }

        double angleDelta = angleDeltaDegrees(lastHeading, safeHeading);
        boolean isMoving = rawDist >= params.minMoveDistanceM || safeSpeed >= params.minMoveSpeedMps;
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
