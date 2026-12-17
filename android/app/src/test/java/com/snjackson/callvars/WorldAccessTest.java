package com.snjackson.callvars;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class WorldAccessTest {
    private static final String BASE = SeedWorldApi.DEFAULT_BASE_URL, MODEL = SeedWorldApi.DEFAULT_MODEL;

    @Test public void autoUsesPreviewUntilAKeyIsSaved() {
        WorldAccess a = WorldAccess.decide(null, false, BASE, MODEL);
        assertEquals(WorldAccess.AUTO, a.choice);
        assertEquals(WorldAccess.PREVIEW, a.provider);
        assertTrue(a.ready);
        assertFalse(a.paid());
        WorldAccess b = WorldAccess.decide("auto", true, BASE, MODEL);
        assertEquals(WorldAccess.SEED, b.provider);
        assertTrue(b.paid());
        // A key with a broken base URL stays on Preview in Auto.
        assertEquals(WorldAccess.PREVIEW, WorldAccess.decide("auto", true, "http://bad", MODEL).provider);
    }

    @Test public void seedOnlyWithoutAccessWaitsWithButtonsDisabled() {
        WorldAccess a = WorldAccess.decide("Seed-World", false, BASE, MODEL);
        assertFalse(a.ready);
        assertEquals("", a.provider);
        assertEquals(WorldAccess.WAITING, a.status);
        assertTrue(a.reason.contains("invite-only"));
        for (String b : new String[]{"create", "pick_image", "perspective", "move", "look", "instruct", "path", "reset", "snapshot", "see"})
            assertEquals(b, a.reason, a.disabledReason(b, false, false));
        assertTrue(WorldAccess.decide("seed", true, "https://x.example/api/v3", " ").reason.contains("model id"));
        assertTrue(WorldAccess.decide("seed", true, "ftp://x", MODEL).reason.contains("base URL"));
        assertTrue(WorldAccess.decide("seed", true, BASE, MODEL).ready);
    }

    @Test public void buttonsFollowTheWorldsState() {
        WorldAccess a = WorldAccess.decide("preview", false, "", "");
        assertEquals("", a.disabledReason("create", false, false));
        assertEquals("Create a world first", a.disabledReason("move", false, false));
        assertEquals("", a.disabledReason("move", true, false));
        assertTrue(a.disabledReason("instruct", true, true).startsWith("Building"));
        assertEquals("", a.disabledReason("exit", false, true));
        assertEquals("Create a world first", a.disabledReason("reset", false, false, false));
        assertEquals("", a.disabledReason("reset", false, false, true));   // session ended, world kept: Reset starts a new one
        assertEquals(WorldAccess.SEED, WorldAccess.normChoice("seedworld"));
        assertEquals(WorldAccess.AUTO, WorldAccess.normChoice("whatever"));
    }

    @Test public void autoPrefersAbotWorldThenSeedThenPreview() {
        WorldAccess a = WorldAccess.decide("auto", true, true, BASE, MODEL);
        assertEquals(WorldAccess.FAL, a.provider);
        assertTrue(a.paid());
        assertEquals("Abot World (fal)", a.providerName());
        assertEquals(WorldAccess.SEED, WorldAccess.decide("auto", false, true, BASE, MODEL).provider);
        assertEquals(WorldAccess.PREVIEW, WorldAccess.decide("auto", false, false, BASE, MODEL).provider);
        assertEquals(WorldAccess.FAL, WorldAccess.decide(null, true, false, "", "").provider);
        // The old 4-argument call is "no fal key".
        assertEquals(WorldAccess.SEED, WorldAccess.decide("auto", true, BASE, MODEL).provider);
        // Explicit picks still win.
        assertEquals(WorldAccess.PREVIEW, WorldAccess.decide("preview", true, true, BASE, MODEL).provider);
        assertEquals(WorldAccess.SEED, WorldAccess.decide("seed", true, true, BASE, MODEL).provider);
    }

    @Test public void abotOnlyWaitsForAFalKey() {
        WorldAccess a = WorldAccess.decide("Abot World", false, true, BASE, MODEL);
        assertEquals(WorldAccess.FAL, a.choice);
        assertFalse(a.ready);
        assertEquals(WorldAccess.WAITING_FAL, a.status);
        assertTrue(a.reason.contains("fal API key"));
        assertEquals(a.reason, a.disabledReason("create", false, false));
        WorldAccess b = WorldAccess.decide("fal", true, false, "", "");
        assertTrue(b.ready);
        assertEquals("", b.disabledReason("move", true, false));
        assertTrue(b.disabledReason("path", true, false).contains("no drag paths"));
        assertEquals("", WorldAccess.decide("preview", false, false, "", "").disabledReason("path", true, false));
        assertTrue(WorldCommands.needsApproval("create", b.paid()));
        assertTrue(WorldCommands.needsApproval("reset", b.paid()));
        assertFalse(WorldCommands.needsApproval("move", b.paid()));
        assertTrue(WorldCommands.opensWorld("open abot world"));
    }
}
