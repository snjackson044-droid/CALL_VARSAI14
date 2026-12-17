package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class FalWorldApiTest {
    private static final String KEY = "0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0:0123456789abcdef0123456789abcdef";

    @Test public void signallingMatchesTheWmaContract() {
        assertEquals("https://wma.fal.run/ice", FalWorldApi.ICE_URL);
        assertEquals("https://wma.fal.run/session", FalWorldApi.SESSION_URL);
        assertEquals("https://wma.fal.run/session/heartbeat", FalWorldApi.HEARTBEAT_URL);
        assertEquals("{\"app_id\":\"alibaba/abot-world-0\"}", FalWorldApi.iceBody());
        assertEquals("{\"app_id\":\"alibaba/abot-world-0\",\"sdp\":\"v=0\\r\\no=- 1 2 IN IP4 0.0.0.0\\r\\n\",\"type\":\"offer\"}",
                FalWorldApi.sessionBody("v=0\r\no=- 1 2 IN IP4 0.0.0.0\r\n", "offer"));
        assertEquals("{\"session_id\":\"s-1\"}", FalWorldApi.heartbeatBody(" s-1 "));
        try { FalWorldApi.sessionBody("hello", "offer"); fail(); } catch (IllegalArgumentException expected) { }
        try { FalWorldApi.heartbeatBody(""); fail(); } catch (IllegalArgumentException expected) { }
        assertEquals("Key " + KEY, FalWorldApi.authHeader(" " + KEY + " "));
        try { FalWorldApi.authHeader(" "); fail(); } catch (IllegalArgumentException expected) { }
        assertEquals("{\"content_type\":\"image/jpeg\",\"file_name\":\"a.jpg\"}", FalWorldApi.uploadInitiateBody("image/jpeg", "a.jpg"));
    }

    @Test public void controlMessages() {
        assertEquals("{\"type\":\"commands\",\"active\":[\"forward\",\"look_left\"],\"activated\":[\"look_left\"]}",
                FalWorldApi.commands(Arrays.asList("look_left", "forward", "jump"), Collections.singletonList("look_left")));
        assertEquals("{\"type\":\"commands\",\"active\":[],\"activated\":[]}", FalWorldApi.releaseAll());
        assertEquals("{\"type\":\"configure\",\"prompt\":\"A beach\",\"image_url\":null,\"preset\":null}", FalWorldApi.configure(" A beach ", null, ""));
        assertEquals("{\"type\":\"configure\",\"prompt\":null,\"image_url\":\"https://v3b.fal.media/x.png\",\"preset\":null}",
                FalWorldApi.configure("", "https://v3b.fal.media/x.png", null));
        assertEquals("{\"type\":\"reset\",\"prompt\":null,\"image_url\":null,\"preset\":\"alpine\"}", FalWorldApi.reset(null, null, "alpine"));
        assertEquals("{\"type\":\"prompt\",\"prompt\":\"Make it \\\"night\\\"\"}", FalWorldApi.prompt("Make it \"night\""));
        assertEquals("{\"type\":\"stop\"}", FalWorldApi.stop());
        assertEquals("{\"type\":\"ping\",\"ts\":42}", FalWorldApi.ping(42));
        try { FalWorldApi.prompt("  "); fail(); } catch (IllegalArgumentException expected) { }
        try { FalWorldApi.configure("x", "data:image/jpeg;base64,AAA", null); fail(); } catch (IllegalArgumentException expected) { }
        StringBuilder big = new StringBuilder("https://x/");
        while (big.length() < 5000) big.append('a');
        try { FalWorldApi.configure("x", big.toString(), null); fail(); } catch (IllegalArgumentException expected) { }
        StringBuilder longPrompt = new StringBuilder();
        while (longPrompt.length() < 3000) longPrompt.append("forest ");
        String m = FalWorldApi.prompt(longPrompt.toString());
        assertTrue(m.length() <= FalWorldApi.PROMPT_MAX + 40);
    }

    @Test public void serverMessages() {
        assertEquals("configured", FalWorldApi.type("{\"type\":\"configured\"}"));
        assertEquals("configure", FalWorldApi.settles("configured"));
        assertEquals("prompt", FalWorldApi.settles("prompt_applied"));
        assertEquals("reset", FalWorldApi.settles("reset_applied"));
        assertEquals("", FalWorldApi.settles("stats"));
        assertTrue(FalWorldApi.ends(FalWorldApi.type("{\"type\": \"stream_exhausted\"}")));
        assertEquals("", FalWorldApi.type("not json"));
        assertEquals("GPU busy", FalWorldApi.errorText("{\"type\":\"error\",\"error\":\"GPU busy\",\"retryable\":true}"));
        assertTrue(FalWorldApi.retryable("{\"type\":\"error\",\"error\":\"x\",\"retryable\": true}"));
        assertFalse(FalWorldApi.retryable("{\"type\":\"error\",\"error\":\"x\"}"));
        assertEquals(Arrays.asList("Alpine village", "Desert"), FalWorldApi.presetNames(
                "{\"type\":\"session_info\",\"presets\":[{\"name\":\"Alpine village\",\"prompt\":\"p\"},{\"prompt\":\"q\",\"name\":\"Desert\"}],\"default_prompt\":\"d\",\"conflict_groups\":[[\"forward\",\"backward\"]]}"));
        assertTrue(FalWorldApi.presetNames("{\"type\":\"session_info\"}").isEmpty());
    }

    @Test public void movesAndTurnsBecomeHeldCommands() {
        assertEquals("forward", FalWorldApi.moveCommand(WorldCommands.FORWARD));
        assertEquals("backward", FalWorldApi.moveCommand(WorldCommands.BACK));
        assertEquals("", FalWorldApi.moveCommand("up"));
        List<Object[]> t = FalWorldApi.lookHolds(-45, 15);
        assertEquals(2, t.size());
        assertEquals("look_left", t.get(0)[0]);
        assertEquals(500, t.get(0)[1]);
        assertEquals("look_up", t.get(1)[0]);
        assertEquals(167, t.get(1)[1]);
        assertTrue(FalWorldApi.lookHolds(0.5, -0.5).isEmpty());
        assertEquals(2500, FalWorldApi.lookMs(720));
        assertEquals(120, FalWorldApi.lookMs(2));

        FalWorldApi.Held h = new FalWorldApi.Held();
        assertTrue(h.press("forward", 0, 400));
        assertFalse(h.press("forward", 100, 400));            // extends, not a new press
        assertTrue(h.press("look_right", 100, 200));
        assertEquals(Arrays.asList("forward", "look_right"), h.active());
        assertTrue(h.expire(300));                             // look_right ends at 300
        assertEquals(Collections.singletonList("forward"), h.active());
        assertFalse(h.expire(450));                            // forward extended to 500
        assertTrue(h.expire(500));
        assertFalse(h.any());
        assertTrue(h.press("forward", 0, 0));                  // the pad: held until released
        assertTrue(h.press("backward", 10, 0));                // opposite releases forward
        assertEquals(Collections.singletonList("backward"), h.active());
        assertFalse(h.expire(Long.MAX_VALUE - 1));
        assertTrue(h.release("backward"));
        assertFalse(h.press("jump", 0, 100));
    }

    @Test public void scenesAndPrompts() {
        assertEquals("", FalWorldApi.startPrompt("  ", true));
        assertTrue(FalWorldApi.startPrompt("A beach", true).startsWith("A beach First-person"));
        assertTrue(FalWorldApi.startPrompt("A beach", false).contains("Third-person"));
        assertEquals("Make it night.", FalWorldApi.updatedScene("", "Make it night"));
        assertEquals("A beach. Now: make it rain!", FalWorldApi.updatedScene("A beach.", "make it rain!"));
        StringBuilder sc = new StringBuilder();
        while (sc.length() < 2500) sc.append("tree ");
        String u = FalWorldApi.updatedScene(sc.toString(), "add a red ball");
        assertTrue(u.length() <= FalWorldApi.PROMPT_MAX);
        assertTrue(u.endsWith("Now: add a red ball."));
    }

    @Test public void keysNeverLeakIntoMessages() {
        assertTrue(FalWorldApi.looksLikeFalKey(KEY));
        assertFalse(FalWorldApi.looksLikeFalKey("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0"));   // an Ark-style UUID key
        assertFalse(FalWorldApi.looksLikeFalKey("sk-abc"));
        String r = FalWorldApi.redact("Authorization: Key " + KEY + " failed for " + KEY);
        assertFalse(r.contains("0123456789abcdef"));
        assertFalse(r.contains("0f1e2d3c"));
        assertFalse(SeedWorldApi.redact("x " + KEY).contains("0123456789abcdef"));
        String e = FalWorldApi.errorWords(401, "{\"error\":\"invalid key credentials\"}");
        assertTrue(e.startsWith("fal refused the API key (401)"));
        assertTrue(e.endsWith("invalid key credentials"));
        assertTrue(FalWorldApi.errorWords(503, "").contains("runner"));
    }
}
