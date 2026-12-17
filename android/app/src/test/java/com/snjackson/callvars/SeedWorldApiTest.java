package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

public class SeedWorldApiTest {
    @Test public void urls() {
        assertEquals("https://ark.cn-beijing.volces.com/api/v3/seed_world/worlds", SeedWorldApi.worldsUrl(""));
        assertEquals("https://h.example/v3/seed_world/worlds/w-123", SeedWorldApi.worldUrl("https://h.example/v3/", "w-123"));
        assertEquals("https://h.example/v3/seed_world/sessions/s_9", SeedWorldApi.sessionUrl("https://h.example/v3", "s_9"));
        try { SeedWorldApi.worldUrl("", "../x"); fail(); } catch (IllegalArgumentException expected) { }
        assertTrue(SeedWorldApi.validBaseUrl("https://ark.cn-beijing.volces.com/api/v3"));
        assertFalse(SeedWorldApi.validBaseUrl("http://ark.cn-beijing.volces.com/api/v3"));
        assertFalse(SeedWorldApi.validBaseUrl("https://bad host"));
        assertFalse(SeedWorldApi.validBaseUrl(null));
    }

    @Test public void createWorldBodyMatchesTheDocs() {
        String b = SeedWorldApi.createWorldBody("", "A misty \"forest\"\nat dawn", null, true);
        assertEquals("{\"model\":\"doubao-seed-world-1-0-preview-261215\",\"content\":[{\"type\":\"text\",\"text\":\"A misty \\\"forest\\\"\\nat dawn\"}],"
                + "\"perspective\":\"first_person\"}", b);
        String both = SeedWorldApi.createWorldBody("ep-1", "go", "data:image/jpeg;base64,AAA", false);
        assertTrue(both.contains("{\"type\":\"image_url\",\"role\":\"first_frame\",\"image_url\":{\"url\":\"data:image/jpeg;base64,AAA\"}}"));
        assertTrue(both.contains("\"model\":\"ep-1\""));
        assertTrue(both.endsWith("\"perspective\":\"third_person\"}"));
        String img = SeedWorldApi.createWorldBody(null, "", "https://x/y.png", true);
        assertFalse(img.contains("\"type\":\"text\""));
        try { SeedWorldApi.createWorldBody(null, " ", null, true); fail(); } catch (IllegalArgumentException expected) { }
    }

    @Test public void sessionBodyStatusesAndTokens() {
        assertEquals("{\"world_id\":\"w1\",\"resolution\":\"720p\",\"max_duration\":60,\"watermark\":false}",
                SeedWorldApi.createSessionBody("w1", 500, false));
        assertTrue(SeedWorldApi.createSessionBody("w1", 1, true).contains("\"max_duration\":5"));
        assertTrue(SeedWorldApi.worldDone("succeeded"));
        assertTrue(SeedWorldApi.worldDone("FAILED"));
        assertFalse(SeedWorldApi.worldDone("running"));
        assertFalse(SeedWorldApi.sessionDone("in_progress"));
        assertTrue(SeedWorldApi.worldStatusWords("queued").startsWith("Queued"));
        assertTrue(SeedWorldApi.tokenUsable(1_000_100, 1_000_000_000L));
        assertFalse(SeedWorldApi.tokenUsable(1_000_005, 1_000_000_000L));
        assertFalse(SeedWorldApi.tokenUsable(0, 1L));
    }

    @Test public void errorsNeverCarryKeys() {
        String e = SeedWorldApi.errorWords(403, "{\"error\":{\"message\":\"no access for Bearer abcdefghijklmnop\"}}");
        assertTrue(e, e.contains("invite-only"));
        assertFalse(e, e.contains("abcdefghijklmnop"));
        assertTrue(SeedWorldApi.errorWords(429, "").contains("busy"));
        assertEquals("api_key=***", SeedWorldApi.redact("api_key=sk-1234567890abcdef"));
        assertEquals("x *** y", SeedWorldApi.redact("x 0a1b2c3d-1111-2222-3333-444455556666 y"));
        assertEquals("\"a\\\\b\\t\"", SeedWorldApi.quote("a\\b\t"));
    }
}
