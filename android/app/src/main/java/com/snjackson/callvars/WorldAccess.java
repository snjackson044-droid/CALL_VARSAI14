package com.snjackson.callvars;

/**
 * 4.4.28 World mode: which world provider runs and which buttons work (plain Java, unit tested).
 *
 * Settings > World picks Auto (default), Preview or Seed-World. Auto uses Seed-World as soon as a Seed-World API key is
 * saved, and the offline Preview until then. Picking Seed-World without a key (or without a valid base URL or model id)
 * shows "Waiting for Seed-World access": every button stays visible but disabled, with the reason, and nothing crashes.
 */
final class WorldAccess {
    static final String AUTO = "auto", PREVIEW = "preview", SEED = "seed";
    static final String WAITING = "Waiting for Seed-World access";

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
            default: return AUTO;
        }
    }

    /** Decides from the saved settings. keySet = a Seed-World API key is saved (the key itself never comes here). */
    static WorldAccess decide(String choice, boolean keySet, String baseUrl, String modelId) {
        String c = normChoice(choice);
        String problem = seedProblem(keySet, baseUrl, modelId);
        if (PREVIEW.equals(c)) {
            return new WorldAccess(c, PREVIEW, true, "Preview world (offline, on this phone)", "");
        }
        if (AUTO.equals(c)) {
            if (problem.isEmpty()) return new WorldAccess(c, SEED, true, "Seed-World 1.0 (Volcano Engine Ark)", "");
            return new WorldAccess(c, PREVIEW, true, "Preview world (offline). Seed-World switches on when its key is saved in Settings > World", "");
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

    boolean paid() { return SEED.equals(provider); }
}
