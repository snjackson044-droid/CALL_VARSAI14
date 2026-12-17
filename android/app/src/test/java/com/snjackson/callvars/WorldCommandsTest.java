package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

public class WorldCommandsTest {
    @Test public void directionWordsAndKeys() {
        assertEquals(WorldCommands.FORWARD, WorldCommands.direction("ahead"));
        assertEquals(WorldCommands.FORWARD, WorldCommands.direction("walk forward"));
        assertEquals(WorldCommands.BACK, WorldCommands.direction("Backwards"));
        assertEquals(WorldCommands.LEFT, WorldCommands.direction("strafe left"));
        assertEquals(WorldCommands.RIGHT, WorldCommands.direction("d"));
        assertEquals("", WorldCommands.direction("sideways"));
        assertEquals("w", WorldCommands.key(WorldCommands.FORWARD));
        assertEquals("s", WorldCommands.key(WorldCommands.BACK));
        assertEquals("a", WorldCommands.key(WorldCommands.LEFT));
        assertEquals("d", WorldCommands.key(WorldCommands.RIGHT));
        assertEquals(400, WorldCommands.holdMs(0));
        assertEquals(4000, WorldCommands.holdMs(50));
    }

    @Test public void viewDeltasStaySmoothAndInRange() {
        double[] d = WorldCommands.viewDeltas(180);
        assertEquals(4, d.length);
        double sum = 0;
        for (double v : d) { assertTrue(Math.abs(v) <= 0.25 + 1e-9); sum += v; }
        assertEquals(1.0, sum, 1e-9);
        assertEquals(1, WorldCommands.viewDeltas(10).length);
        double[] big = WorldCommands.viewDeltas(-720);
        double s2 = 0;
        for (double v : big) s2 += v;
        assertEquals(-1.0, s2, 1e-9);
    }

    @Test public void spokenShortcuts() {
        assertEquals("move:forward:3", WorldCommands.spoken("walk forward three steps").toString());
        assertEquals("move:back:1", WorldCommands.spoken("Hey CallVars, move back").toString());
        assertEquals("look:-45:0", WorldCommands.spoken("turn left").toString());
        assertEquals("look:90:0", WorldCommands.spoken("turn right 90 degrees").toString());
        assertEquals("look:180:0", WorldCommands.spoken("turn around").toString());
        assertEquals("look:0:20", WorldCommands.spoken("look up").toString());
        assertEquals("perspective:third:", WorldCommands.spoken("switch to third person").toString());
        assertEquals("instruct:make it night:", WorldCommands.spoken("make it night").toString());
        assertEquals("exit::", WorldCommands.spoken("leave the world").toString());
        assertEquals("reset::", WorldCommands.spoken("reset the world").toString());
        assertNull(WorldCommands.spoken("what's the weather like in Flint tomorrow"));
        assertNull(WorldCommands.spoken(""));
    }

    @Test public void opensWorld() {
        assertTrue(WorldCommands.opensWorld("open world mode"));
        assertTrue(WorldCommands.opensWorld("World mode"));
        assertTrue(WorldCommands.opensWorld("take me to the virtual world"));
        assertFalse(WorldCommands.opensWorld("open the browser"));
        assertFalse(WorldCommands.opensWorld("what's the best pizza in the world"));
    }

    @Test public void pathsFromTheAi() {
        List<double[]> p = WorldCommands.parsePath("0.2,0.8 0.5,0.5; 0.8,0.3");
        assertEquals(3, p.size());
        assertEquals(0.8, p.get(2)[0], 1e-9);
        List<double[]> pct = WorldCommands.parsePath("20,80 | 50,50");
        assertEquals(0.2, pct.get(0)[0], 1e-9);
        assertEquals(0.5, pct.get(1)[1], 1e-9);
        assertEquals(0, WorldCommands.parsePath("nonsense").size());
        assertEquals(3, WorldCommands.namedPath("left to right").size());
        assertTrue(WorldCommands.namedPath("toward me").get(2)[1] > WorldCommands.namedPath("toward me").get(0)[1]);
        assertEquals(13, WorldCommands.namedPath("circle").size());
        assertEquals(0, WorldCommands.namedPath("zigzag").size());
    }

    @Test public void approvalOnlyForBilledBuildsAndResets() {
        assertTrue(WorldCommands.needsApproval("create", true));
        assertTrue(WorldCommands.needsApproval("reset", true));
        assertFalse(WorldCommands.needsApproval("move", true));
        assertFalse(WorldCommands.needsApproval("instruct", true));
        assertFalse(WorldCommands.needsApproval("create", false));
        assertFalse(WorldCommands.needsApproval("reset", false));
    }

    @Test public void worldWordsRouteToTheWorldSpecialistOnlyWhileItIsOpen() {
        try {
            WorldCommands.active = false;
            assertEquals("world", AgentLevels.domainOf("open world mode for me"));
            assertEquals("world", AgentLevels.domainOf("build a virtual world with a beach"));
            assertTrue(!"world".equals(AgentLevels.domainOf("walk forward and tell me what you see")));
            WorldCommands.active = true;
            assertEquals("world", AgentLevels.domainOf("walk forward and tell me what you see"));
            AgentLevels.Route r = AgentLevels.rules("make it night in there", "");
            assertEquals("world", r.domain);
            assertTrue(r.level >= AgentLevels.SPECIALIST);
            boolean hasWorldTool = false;
            for (String t : AgentLevels.toolsFor("world")) if (t.equals("world_")) hasWorldTool = true;
            assertTrue(hasWorldTool);
        } finally {
            WorldCommands.active = false;
        }
    }
}
