package com.chuansuo.app;

import com.chuansuo.model.Coordinate;
import com.chuansuo.simulation.RoutePlayer;
import com.chuansuo.simulation.SimulationEngine;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class SimulationEngineTest {
    @Test
    public void irregularTicksPreserveEffectiveJoystickSpeedAndDistance() {
        SimulationEngine engine = new SimulationEngine();
        Coordinate start = new Coordinate(116.397, 39.908, 31);
        engine.setPosition(start);
        engine.setJoystickInput(true, 1.2 * 0.5, 90, 500);
        engine.sample(520);
        engine.sample(6300);
        SimulationEngine.Sample result = engine.sample(10500);
        assertEquals(6, start.distanceTo(result.position), 0.001);
        assertEquals(0.6f, result.speed, 0);
        assertEquals(90f, result.bearing, 0);
        assertEquals(31, result.position.altitude, 0);
        assertEquals(10500, result.elapsedRealtimeMillis);
    }

    @Test
    public void directionAndSpeedChangesSettlePastTimeBeforeTakingEffect() {
        SimulationEngine engine = new SimulationEngine();
        Coordinate start = new Coordinate(0, 0, 0);
        engine.setPosition(start);
        engine.setJoystickInput(true, 1, 90, 0);
        engine.setJoystickInput(true, 2, 0, 1000);
        engine.setJoystickInput(false, 0, 0, 2500);
        SimulationEngine.Sample stopped = engine.sample(2500);
        Coordinate expected = start.destination(1, 90).destination(3, 0);
        assertEquals(0, expected.distanceTo(stopped.position), 0.001);
        assertEquals(0, stopped.speed, 0);
        assertSame(stopped.position, engine.sample(9000).position);
    }

    @Test
    public void singleStepWrapsDateLineAndStopsAtDestination() {
        SimulationEngine engine = new SimulationEngine();
        Coordinate start = new Coordinate(179.99999, 0, -20);
        engine.setPosition(start);
        engine.setJoystickInput(false, 2, 90, 300);
        SimulationEngine.Sample stepped = engine.sample(300);
        assertTrue(stepped.position.longitude < -179.99);
        assertEquals(2, start.distanceTo(stepped.position), 0.001);
        assertEquals(-20, stepped.position.altitude, 0);
        assertEquals(0, stepped.speed, 0);
        assertSame(stepped.position, engine.sample(1300).position);
    }

    @Test
    public void staleTimestampDoesNotMoveBackwardOrCountTimeTwice() {
        SimulationEngine engine = new SimulationEngine();
        Coordinate start = new Coordinate(0, 0, 0);
        engine.setPosition(start);
        engine.setJoystickInput(true, 1, 0, 1000);
        SimulationEngine.Sample later = engine.sample(2000);
        SimulationEngine.Sample stale = engine.sample(1700);
        assertSame(later.position, stale.position);
        assertEquals(2000, stale.elapsedRealtimeMillis);
        assertEquals(2, start.distanceTo(engine.sample(3000).position), 0.001);
    }

    @Test
    public void smallMovementNearThePoleRetainsItsDistance() {
        Coordinate pole = new Coordinate(0, 90, 0);
        Coordinate position = pole.destination(0.05, 180);
        assertTrue(position.latitude < 90);
        assertEquals(0.05, pole.distanceTo(position), 0.000001);
    }

    @Test
    public void routeBearingFollowsTheActiveSegmentAcrossGap() {
        Coordinate a = new Coordinate(0, 0, 0, null, 0, "");
        Coordinate b = new Coordinate(0.001, 0, 0, null, 0, "");
        Coordinate c = new Coordinate(50, 10, 0, null, 1, "");
        Coordinate d = new Coordinate(50, 10.001, 0, null, 1, "");
        SimulationEngine engine = new SimulationEngine();
        engine.startRoute(new RoutePlayer(Arrays.asList(a, b, c, d), 10, false, 0));
        assertEquals(90f, engine.sample(10000).bearing, 0.001f);
        SimulationEngine.Sample afterGap = engine.sample(12000);
        assertEquals(50, afterGap.position.longitude, 1e-9);
        assertEquals(0f, afterGap.bearing, 0.001f);
        assertEquals(10f, afterGap.speed, 0);
    }
}
