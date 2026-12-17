package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WorldCostTest {
    @Test public void billsPerSecondFromStartToStop() {
        WorldCost c = new WorldCost(FalWorldApi.USD_PER_SECOND, 5);
        assertFalse(c.started());
        assertEquals(0, c.seconds(1000));
        c.start(10_000);
        assertTrue(c.live());
        assertEquals(0, c.seconds(10_000));
        assertEquals(1, c.seconds(10_001));                   // a started second is billed
        assertEquals(60, c.seconds(70_000));
        assertEquals(0.075, c.usd(70_000), 1e-9);
        assertEquals(0.075, c.perMinute(), 1e-9);
        assertEquals("1:00 \u00B7 $0.08 \u00B7 stops at 5:00", c.line(70_000));
        c.stop(100_000);
        assertFalse(c.live());
        assertEquals(90, c.seconds(500_000));                 // frozen after stop
    }

    @Test public void capWarnsOnceThenStops() {
        WorldCost c = new WorldCost(FalWorldApi.USD_PER_SECOND, 5);
        assertEquals(300, c.capSeconds);
        assertEquals(0.375, c.capUsd(), 1e-9);
        c.start(0);
        assertFalse(c.warnNow(269_000));
        assertTrue(c.warnNow(270_000));
        assertFalse(c.warnNow(271_000));
        assertFalse(c.overCap(299_000));
        assertTrue(c.overCap(300_000));
        c.stop(300_000);
        assertFalse(c.overCap(900_000));
        assertEquals("$0.075/min; stops by itself at 5 min (about $0.38)", c.terms());
    }

    @Test public void capSetting() {
        assertEquals(5, WorldCost.parseCap(null));
        assertEquals(5, WorldCost.parseCap("abc"));
        assertEquals(7, WorldCost.parseCap(" 7 min"));
        assertEquals(30, WorldCost.parseCap("90"));
        assertEquals(1, WorldCost.parseCap("0"));
        assertEquals(5, WorldCost.parseCap("123456"));
        assertEquals(60, new WorldCost(0.00125, 0).capSeconds);
        assertEquals("12:05", WorldCost.clock(725));
    }
}
