package com.flutterlocationtracking;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MotionStateMachineTest {
    @Test
    public void transitionsToStationaryAfterDwellAndBackToMovingOnDisplacement() {
        MotionStateMachine sm = new MotionStateMachine(35.0, 120_000L, 0.8);
        assertEquals(MotionStateMachine.State.MOVING, sm.getState());

        // First fix sets anchor at t=0.
        assertFalse(sm.update(9.9916, 76.3112, 0.0, 0L).changed);

        // Still inside radius at t=60s -> stays MOVING.
        assertFalse(sm.update(9.99165, 76.31121, 0.1, 60_000L).changed);
        assertEquals(MotionStateMachine.State.MOVING, sm.getState());

        // Inside radius at t=125s -> transitions to STATIONARY.
        MotionStateMachine.Transition toStill = sm.update(9.99166, 76.31122, 0.0, 125_000L);
        assertTrue(toStill.changed);
        assertTrue(sm.isStationary());

        // Still nearby at t=180s -> stays STATIONARY.
        assertFalse(sm.update(9.99166, 76.31123, 0.0, 180_000L).changed);

        // Moves ~100m away -> transitions back to MOVING.
        MotionStateMachine.Transition toMoving = sm.update(9.9926, 76.3112, 3.0, 200_000L);
        assertTrue(toMoving.changed);
        assertEquals(MotionStateMachine.State.MOVING, sm.getState());
    }

    @Test
    public void speedSpikeBreaksStationaryStateImmediately() {
        MotionStateMachine sm = new MotionStateMachine(35.0, 60_000L, 0.8);
        sm.update(9.9916, 76.3112, 0.0, 0L);
        assertTrue(sm.update(9.9916, 76.3112, 0.0, 65_000L).changed);
        assertTrue(sm.isStationary());

        MotionStateMachine.Transition t = sm.update(9.99165, 76.3112, 2.5, 70_000L);
        assertTrue(t.changed);
        assertFalse(sm.isStationary());
    }
}
