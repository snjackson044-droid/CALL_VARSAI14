package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class WorldSceneTest {
    @Test public void promptPicksGroundLightWeatherAndObjects() {
        WorldScene s = WorldScene.fromPrompt("A snowy mountain village at night with a red house and pine trees", true);
        assertEquals("snow", s.ground);
        assertEquals(WorldScene.Light.NIGHT, s.light);
        assertEquals(WorldScene.Weather.SNOW, s.weather);
        assertNotNull(s.find("house"));
        assertNotNull(s.find("tree"));
        assertEquals("red", WorldScene.colorName(s.find("house").color));
        WorldScene empty = WorldScene.fromPrompt("", false);
        assertEquals(3, empty.things.size());
        assertFalse(empty.firstPerson);
    }

    @Test public void movingFollowsTheViewAndLookingClamps() {
        WorldScene s = WorldScene.fromPrompt("open field", true);
        s.move(WorldCommands.FORWARD, 3);
        assertEquals(3.0, s.z, 1e-9);
        assertEquals(0.0, s.x, 1e-9);
        s.look(90, 0);                         // now facing east
        assertEquals("east", s.facing());
        s.move(WorldCommands.FORWARD, 2);
        assertEquals(2.0, s.x, 1e-9);
        s.move(WorldCommands.LEFT, 1);         // left of east is north
        assertEquals(4.0, s.z, 1e-9);
        s.look(0, 500);
        assertEquals(WorldScene.MAX_PITCH, s.pitch, 1e-9);
        s.look(200, 0);                        // 90 + 200 = 290 -> -70
        assertEquals(-70.0, s.yaw, 1e-9);
        s.move(WorldCommands.FORWARD, 999);    // clamped to 20 steps
        assertTrue(Math.hypot(s.x - 2, s.z - 4) <= 20.0001);
    }

    @Test public void instructionsChangeLightWeatherAndThings() {
        WorldScene s = WorldScene.fromPrompt("a park", true);
        assertTrue(s.instruct("make it night").contains("night"));
        assertEquals(WorldScene.Light.NIGHT, s.light);
        s.instruct("a bit darker please");
        assertEquals(-1, s.brightness);
        s.instruct("make it rain");
        assertEquals(WorldScene.Weather.RAIN, s.weather);
        s.instruct("stop the rain");
        assertEquals(WorldScene.Weather.CLEAR, s.weather);
        int before = s.things.size();
        assertTrue(s.instruct("add a blue ball").contains("added ball"));
        assertEquals(before + 1, s.things.size());
        assertEquals("blue", WorldScene.colorName(s.find("ball").color));
        s.instruct("make the ball yellow");
        assertEquals("yellow", WorldScene.colorName(s.find("ball").color));
        assertTrue(s.instruct("remove the ball").contains("removed ball"));
        assertNull(s.find("ball"));
        assertEquals("", s.instruct("sing me a song"));
    }

    @Test public void describeSaysWhatIsInViewAndResetRestores() {
        WorldScene s = WorldScene.fromPrompt("a tree", true);
        String d = s.describe();
        assertTrue(d, d.startsWith("First person, facing north"));
        assertTrue(d, d.contains("tree ahead"));
        s.look(180, 0);
        assertTrue(s.describe().contains("out of view"));
        s.instruct("make it night");
        s.reset();
        assertEquals(0.0, s.yaw, 1e-9);
        assertEquals(WorldScene.Light.DAY, s.light);
        assertTrue(s.describe().contains("tree"));
        assertTrue(s.soundscape().length() > 0);
        assertTrue(s.recentEvents(3).contains("reset"));
    }

    @Test public void dragPathMovesTheClosestVisibleThing() {
        WorldScene s = WorldScene.fromPrompt("a red ball", true);
        WorldScene.Thing ball = s.find("ball");
        List<double[]> path = new ArrayList<>();
        path.add(new double[]{0.5, 0.5});
        path.add(new double[]{0.9, 0.95});
        assertEquals("ball", s.guide("", path));
        double[] end = s.screenToGround(0.9, 0.95);
        assertEquals(end[0], ball.x, 1e-9);
        assertEquals(end[1], ball.z, 1e-9);
        assertTrue(ball.x > 0);                // moved to the right of the viewer
        assertNull(s.guide("ball", new ArrayList<>()));
    }

    @Test public void thingsAreCapped() {
        WorldScene s = WorldScene.fromPrompt("", true);
        for (int i = 0; i < 40; i++) s.instruct("add a rock");
        assertEquals(WorldScene.MAX_THINGS, s.things.size());
    }
}
