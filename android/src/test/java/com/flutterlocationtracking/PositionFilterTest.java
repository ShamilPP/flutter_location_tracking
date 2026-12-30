package com.flutterlocationtracking;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PositionFilterTest {
    private static final double BASE_LAT = 9.991685;
    private static final double BASE_LNG = 76.311240;

    @Test
    public void acceptsFirstBaselinePoint() {
        PositionFilter.Evaluation e = PositionFilter.evaluate(
                PositionFilter.Params.defaults(),
                false, 0, 0, 0, 0,
                BASE_LAT, BASE_LNG, 8.0, 0.0, 0.0, 1_000_000L, 0, false
        );
        assertTrue(e.accepted);
        assertEquals(0.0, e.distanceFromPrevM, 0.001);
    }

    @Test
    public void rejectsInvalidCoordinatesAndNegativeAccuracy() {
        PositionFilter.Evaluation badCoord = PositionFilter.evaluate(
                PositionFilter.Params.defaults(),
                false, 0, 0, 0, 0,
                Double.NaN, BASE_LNG, 5.0, 0.0, 0.0, 1_000_000L, 0, false
        );
        assertFalse(badCoord.accepted);
        assertEquals("invalid_coords", badCoord.rejectReason);

        PositionFilter.Evaluation badAcc = PositionFilter.evaluate(
                PositionFilter.Params.defaults(),
                false, 0, 0, 0, 0,
                BASE_LAT, BASE_LNG, -2.0, 0.0, 0.0, 1_000_000L, 0, false
        );
        assertFalse(badAcc.accepted);
        assertEquals("invalid_accuracy", badAcc.rejectReason);
    }

    @Test
    public void relaxesAccuracyGateWhenStale() {
        PositionFilter.Params p = PositionFilter.Params.defaults();
        PositionFilter.Evaluation fresh = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_000_000L,
                BASE_LAT + 0.0003, BASE_LNG, 50.0, 2.0, 0.0, 1_015_000L, 10, false
        );
        assertFalse(fresh.accepted);
        assertEquals("low_accuracy", fresh.rejectReason);

        PositionFilter.Evaluation stale = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_000_000L,
                BASE_LAT + 0.0003, BASE_LNG, 50.0, 2.0, 0.0, 1_040_000L, 40, false
        );
        assertTrue(stale.accepted);

        // Coarse cell-tower fix (100m) must stay rejected even when stale >= 60s.
        PositionFilter.Evaluation cellTower = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_000_000L,
                BASE_LAT + 0.0003, BASE_LNG, 100.0, 0.0, 0.0, 1_070_000L, 70, false
        );
        assertFalse(cellTower.accepted);
        assertEquals("low_accuracy", cellTower.rejectReason);
    }

    @Test
    public void rejectsTeleportSpikeAndZeroDeltaJump() {
        PositionFilter.Params p = PositionFilter.Params.defaults();
        PositionFilter.Evaluation spike = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_000_000L,
                BASE_LAT + 0.05, BASE_LNG, 5.0, 5.0, 0.0, 1_005_000L, 0, false
        );
        assertFalse(spike.accepted);
        assertEquals("teleport_spike", spike.rejectReason);

        PositionFilter.Evaluation zeroDelta = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_000_000L,
                BASE_LAT + 0.005, BASE_LNG, 5.0, 0.0, 0.0, 1_000_000L, 0, false
        );
        assertFalse(zeroDelta.accepted);
        assertEquals("zero_delta_jump", zeroDelta.rejectReason);
    }

    @Test
    public void acceptsMovingOnAngleChangeEvenWithinShortTimeAndDistance() {
        PositionFilter.Params p = PositionFilter.Params.defaults();
        PositionFilter.Evaluation turn = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 10.0, 1_000_000L,
                BASE_LAT + 0.00005, BASE_LNG, 5.0, 3.0, 55.0, 1_003_000L, 0, false
        );
        assertTrue(turn.accepted);
        assertTrue(turn.isMoving);
        assertEquals(45.0, turn.angleDeltaDeg, 0.001);
    }

    @Test
    public void throttlesStationaryDuplicatesUntilHeartbeatInterval() {
        PositionFilter.Params p = PositionFilter.Params.defaults();
        PositionFilter.Evaluation tooSoon = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0.0, 1_000_000L,
                BASE_LAT + 0.00001, BASE_LNG, 5.0, 0.0, 0.0, 1_020_000L, 0, true
        );
        assertFalse(tooSoon.accepted);
        assertEquals("stationary_throttled", tooSoon.rejectReason);

        PositionFilter.Evaluation heartbeat = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0.0, 1_000_000L,
                BASE_LAT + 0.00001, BASE_LNG, 5.0, 0.0, 0.0, 1_180_000L, 0, true
        );
        assertTrue(heartbeat.accepted);
        assertFalse(heartbeat.isMoving);
        assertEquals(0.0, heartbeat.distanceFromPrevM, 0.001);
    }

    @Test
    public void computesWrapAroundHeadingDeltaCorrectly() {
        assertEquals(20.0, PositionFilter.angleDeltaDegrees(350.0, 10.0), 0.001);
        assertEquals(180.0, PositionFilter.angleDeltaDegrees(0.0, 180.0), 0.001);
    }

    @Test
    public void computesExponentialBackoffWithCap() {
        assertEquals(10_000L, PositionFilter.computeBackoffMs(0, 10_000L, 300_000L));
        assertEquals(20_000L, PositionFilter.computeBackoffMs(1, 10_000L, 300_000L));
        assertEquals(40_000L, PositionFilter.computeBackoffMs(2, 10_000L, 300_000L));
        assertEquals(300_000L, PositionFilter.computeBackoffMs(10, 10_000L, 300_000L));
    }

    @Test
    public void scalesEffectiveDistanceFilterWithSpeedElasticity() {
        PositionFilter.Params elastic = new PositionFilter.Params(
                10, 15.0, 25.0, 60, 45.0, 100.0, 150.0, 50.0, 0.8, 5.0, 1.0, false
        );
        // Walking speed (<= 5 m/s) keeps base 15m filter.
        assertEquals(15.0, PositionFilter.computeEffectiveDistanceM(elastic, 3.0), 0.001);
        // City driving (15 m/s -> 3 steps -> 1 + 1.5 = 2.5x -> 37.5m).
        assertEquals(37.5, PositionFilter.computeEffectiveDistanceM(elastic, 15.0), 0.001);
        // Disabled elasticity always returns base 15m.
        PositionFilter.Params fixed = new PositionFilter.Params(
                10, 15.0, 25.0, 60, 45.0, 100.0, 150.0, 50.0, 0.8, 5.0, 2.0, true
        );
        assertEquals(15.0, PositionFilter.computeEffectiveDistanceM(fixed, 25.0), 0.001);
    }

    @Test
    public void rejectsOutOfRangeCoordinatesAndHandlesBackwardsClockSafely() {
        PositionFilter.Params p = PositionFilter.Params.defaults();
        PositionFilter.Evaluation badLat = PositionFilter.evaluate(
                p, false, 0, 0, 0, 0,
                95.0, BASE_LNG, 5.0, 0.0, 0.0, 1_000_000L, 0, false
        );
        assertFalse(badLat.accepted);
        assertEquals("invalid_coords", badLat.rejectReason);

        PositionFilter.Evaluation badLng = PositionFilter.evaluate(
                p, false, 0, 0, 0, 0,
                BASE_LAT, -185.0, 5.0, 0.0, 0.0, 1_000_000L, 0, false
        );
        assertFalse(badLng.accepted);
        assertEquals("invalid_coords", badLng.rejectReason);

        // Timestamp going backwards by 5s must be rejected as out_of_order.
        PositionFilter.Evaluation backwards = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_010_000L,
                BASE_LAT, BASE_LNG, 5.0, 0.0, 0.0, 1_005_000L, 0, false
        );
        assertFalse(backwards.accepted);
        assertEquals("out_of_order", backwards.rejectReason);
    }

    @Test
    public void rejectsCoarseFirstPointStaleFixAndPreSessionFix() {
        PositionFilter.Params p = PositionFilter.Params.defaults();
        PositionFilter.Evaluation coarseFirst = PositionFilter.evaluate(
                p, false, 0, 0, 0, 0,
                BASE_LAT, BASE_LNG, 100.0, 0.0, 0.0, 1_000_000L, 0, false
        );
        assertFalse(coarseFirst.accepted);
        assertEquals("low_accuracy", coarseFirst.rejectReason);

        PositionFilter.Evaluation staleFix = PositionFilter.evaluate(
                p, false, 0, 0, 0, 0,
                BASE_LAT, BASE_LNG, 5.0, 0.0, 0.0, 1_000_000L, 0, false,
                25_000L, 990_000L
        );
        assertFalse(staleFix.accepted);
        assertEquals("stale_fix", staleFix.rejectReason);

        PositionFilter.Evaluation preSession = PositionFilter.evaluate(
                p, false, 0, 0, 0, 0,
                BASE_LAT, BASE_LNG, 5.0, 0.0, 0.0, 990_000L, 0, false,
                1_000L, 1_000_000L
        );
        assertFalse(preSession.accepted);
        assertEquals("pre_session_fix", preSession.rejectReason);
    }

    @Test
    public void rejectsSpeedMismatchRatioSpikeAndStaticDriftWithoutDeadlockingSlowWalk() {
        PositionFilter.Params p = PositionFilter.Params.defaults();
        // Millennium Road-like spike: ~161m in 7.9s (~20.4 m/s implied vs 0 m/s chip).
        PositionFilter.Evaluation mismatch = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_000_000L,
                BASE_LAT + 0.00145, BASE_LNG, 20.0, 0.0, 0.0, 1_007_900L, 0, false
        );
        assertFalse(mismatch.accepted);
        assertEquals("speed_mismatch", mismatch.rejectReason);

        // Shamil rn36-like spike: ~177m in 5s (~35.4 m/s implied vs 5.5 m/s chip).
        PositionFilter.Evaluation ratioSpike = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_000_000L,
                BASE_LAT + 0.00160, BASE_LNG, 6.4, 5.5, 0.0, 1_005_000L, 0, false
        );
        assertFalse(ratioSpike.accepted);
        assertEquals("speed_ratio_spike", ratioSpike.rejectReason);

        // Fast network drift (~44m in 7s = 6.3 m/s, chip 0, acc 15m) -> rejected.
        PositionFilter.Evaluation drift = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_000_000L,
                BASE_LAT + 0.00040, BASE_LNG, 15.0, 0.0, 0.0, 1_007_000L, 0, false
        );
        assertFalse(drift.accepted);
        assertEquals("static_drift", drift.rejectReason);

        // Slow real walking with missing Doppler speed (~44m in 30s = 1.48 m/s) -> allowed.
        PositionFilter.Evaluation slowWalk = PositionFilter.evaluate(
                p, true, BASE_LAT, BASE_LNG, 0, 1_000_000L,
                BASE_LAT + 0.00040, BASE_LNG, 15.0, 0.0, 0.0, 1_030_000L, 0, false
        );
        assertTrue(slowWalk.accepted);
    }

    @Test
    public void spikeGuardDropsBoomerangAndConfirmsRealMovement() {
        PositionFilter.Params p = PositionFilter.Params.defaults();
        PositionFilter.SpikeGuard guard = new PositionFilter.SpikeGuard();

        // Real jump ~120m away with low chip speed -> held for confirmation.
        PositionFilter.FixSample spikeB = new PositionFilter.FixSample(
                BASE_LAT + 0.00108, BASE_LNG, 8.6, 0.0, 0.96, 0.0, 1_012_000L, false, "fused"
        );
        PositionFilter.SpikeDecision hold = guard.process(p, true, BASE_LAT, BASE_LNG, 1_000_000L, spikeB);
        assertTrue(hold.holdCurrent);
        assertTrue(guard.hasPending());

        // Next fix snaps back near A -> drops spike B!
        PositionFilter.FixSample backNearA = new PositionFilter.FixSample(
                BASE_LAT + 0.00005, BASE_LNG, 5.0, 0.0, 0.5, 0.0, 1_017_000L, false, "fused"
        );
        PositionFilter.SpikeDecision boomerang = guard.process(p, true, BASE_LAT, BASE_LNG, 1_000_000L, backNearA);
        assertFalse(boomerang.holdCurrent);
        assertTrue(boomerang.droppedPending);
        assertEquals(backNearA, boomerang.emitFirst);
        assertFalse(guard.hasPending());

        // Genuine tunnel exit: P is far from A, next fix C stays near P -> emit BOTH!
        PositionFilter.SpikeDecision hold2 = guard.process(p, true, BASE_LAT, BASE_LNG, 1_000_000L, spikeB);
        assertTrue(hold2.holdCurrent);
        PositionFilter.FixSample confirmC = new PositionFilter.FixSample(
                BASE_LAT + 0.00112, BASE_LNG, 5.0, 0.0, 2.0, 0.0, 1_018_000L, false, "fused"
        );
        PositionFilter.SpikeDecision confirmed = guard.process(p, true, BASE_LAT, BASE_LNG, 1_000_000L, confirmC);
        assertFalse(confirmed.holdCurrent);
        assertFalse(confirmed.droppedPending);
        assertEquals(spikeB, confirmed.emitFirst);
        assertEquals(confirmC, confirmed.emitSecond);
    }

    @Test
    public void clampTimestampFixesFutureAndAncientClockSkew() {
        long now = 1_700_000_000_000L;
        assertEquals(now, PositionFilter.clampTimestampMs(now + 20_000L, now));
        assertEquals(now, PositionFilter.clampTimestampMs(now - 20 * 60_000L, now));
        assertEquals(now - 5_000L, PositionFilter.clampTimestampMs(now - 5_000L, now));
    }
}
