package com.snjackson.callvars;

/**
 * 4.4.28 World mode: which world provider runs and which buttons work (plain Java, unit tested).
 *
 * Settings > World picks Auto (default), Preview, Seed-World or (4.4.29) Abot World (fal). Auto prefers Abot World when a
 * fal key is found, else Seed-World when its key (and a valid base URL and model id) is saved, else the offline Preview.
 * Picking Seed-World or Abot World without its key shows "Waiting for ... access": every button stays visible but
 * disabled, with the reason, and nothing crashes.
 */
final class WorldAccess {
    static final String AUTO = "auto", PREVIEW = "preview", SEED = "seed", FAL = "fal";
    static final String WAITING = "Waiting for Seed-World access";
    static final String WAITING_FAL = "Waiting for a fal key";
    static final String FAL_STATUS = "Abot World (fal, live, $0.075/min)";

    final String choice;      // what Settings says
    final String provider;    // what runs: preview or seed (or "" when nothing can run)
    final boolean ready;
    final String status;      // one line for the World screen
    final String reason;      // why buttons are disabled ("" when ready)

    private WorldAccess(String choice, String provider, boolean ready, String status, String reason) {
        this.choice = choice;
        this.provider = provider;
        this.ready = ready;
        this.status = status;
        this.reason = reason;
    }

    static String normChoice(String c) {
        if (c == null) return AUTO;
        switch (c.trim().toLowerCase(java.util.Locale.ROOT)) {
            case PREVIEW: return PREVIEW;
            case SEED: case "seed-world": case "seedworld": case "seed_world": return SEED;
            case FAL: case "abot": case "abot world": case "abot world (fal)": case "abot-world": case "abot_world": case "abotworld": case "fal.ai": case "fal-ai": return FAL;
            default: return AUTO;
        }
    }

    /** Decides from the saved settings. keySet = a Seed-World API key is saved (the key itself never comes here). */
    static WorldAccess decide(String choice, boolean keySet, String baseUrl, String modelId) {
        return decide(choice, false, keySet, baseUrl, modelId);
    }

    /** 4.4.29: falKeySet = a fal key was found (FalKey). Auto: Abot World (fal) > Seed-World > Preview. */
    static WorldAccess decide(String choice, boolean falKeySet, boolean keySet, String baseUrl, String modelId) {
        String c = normChoice(choice);
        String problem = seedProblem(keySet, baseUrl, modelId);
        if (PREVIEW.equals(c)) {
            return new WorldAccess(c, PREVIEW, true, "Preview world (offline, on this phone)", "");
        }
        if (FAL.equals(c)) {
            if (falKeySet) return new WorldAccess(c, FAL, true, FAL_STATUS, "");
            return new WorldAccess(c, "", false, WAITING_FAL, "No fal API key yet. Paste it in Settings > World (fal key)");
        }
        if (AUTO.equals(c)) {
            if (falKeySet) return new WorldAccess(c, FAL, true, FAL_STATUS, "");
            if (problem.isEmpty()) return new WorldAccess(c, SEED, true, "Seed-World 1.0 (Volcano Engine Ark)", "");
            return new WorldAccess(c, PREVIEW, true, "Preview world (offline). Abot World (fal) switches on when a fal key is saved in Settings > World", "");
        }
        if (problem.isEmpty()) return new WorldAccess(c, SEED, true, "Seed-World 1.0 (Volcano Engine Ark)", "");
        return new WorldAccess(c, "", false, WAITING, problem);
    }

    /** What's missing for Seed-World, or "" when it can run. */
    static String seedProblem(boolean keySet, String baseUrl, String modelId) {
        if (!keySet) return "No Seed-World API key yet. Seed-World 1.0 is invite-only: ask your Volcano Engine account manager for "
                + "access, then paste the Ark API key in Settings > World";
        if (!SeedWorldApi.validBaseUrl(baseUrl)) return "The Seed-World base URL in Settings > World isn't a valid https:// address";
        if (modelId == null || modelId.trim().isEmpty()) return "No Seed-World model id in Settings > World";
        return "";
    }

    /**
     * Whether one World-screen button works right now, and why not. running = a world is up; creating = a world is being
     * built. Returns "" when enabled, else the reason shown under the buttons.
     */
    String disabledReason(String button, boolean running, boolean creating) {
        return disabledReason(button, running, creating, running);
    }

    /** hasWorld = a world was built (its session may have ended): Reset can start a new session on it. */
    String disabledReason(String button, boolean running, boolean creating, boolean hasWorld) {
        if (!ready) return reason;
        switch (button) {
            case "create":
            case "pick_image":
            case "perspective":
                return creating ? "Building the world\u2026" : "";
            case "path":
                if (FAL.equals(provider)) return "Abot World has no drag paths; use Change it instead";
                if (creating) return "Building the world\u2026";
                return running ? "" : "Create a world first";
            case "exit":
                return "";
            case "reset":
                if (creating) return "Building the world\u2026";
                return running || hasWorld ? "" : "Create a world first";
            default:   // move, look, instruct, path, reset, snapshot, see
                if (creating) return "Building the world\u2026";
                return running ? "" : "Create a world first";
        }
    }

    boolean paid() { return SEED.equals(provider) || FAL.equals(provider); }

    /** The provider's short name for dialogs and tool answers. */
    String providerName() {
        return FAL.equals(provider) ? "Abot World (fal)" : SEED.equals(provider) ? "Seed-World" : "the Preview";
    }
}
