package com.snjackson.callvars;

import java.util.ArrayList;
import java.util.List;

/**
 * 4.4.26 Agent Browser loop guard (plain Java, unit tested). Counts the operator's steps against the task budget (about 40
 * steps, fewer when Settings > Agent levels caps the levels) and spots a loop: the same action on the same page repeated
 * (period 1, three times in a row) or a cycle of two or three actions repeated three times. The first loop tells the AI to
 * try something different; the second stops and asks the user.
 */
final class LoopGuard {
    enum Verdict { OK, LOOP_WARN, ASK_USER, STEP_LIMIT }

    static final int DEFAULT_STEPS = 40;
    private final int maxSteps;
    private final List<String> recent = new ArrayList<>();
    private int steps, loops;

    LoopGuard(int maxSteps) { this.maxSteps = Math.max(1, maxSteps); }

    int steps() { return steps; }
    int loops() { return loops; }
    int maxSteps() { return maxSteps; }
    int left() { return Math.max(0, maxSteps - steps); }

    /** The step budget for a task under the Agent levels cap (Auto or Max 3+: 40; Max 2: 25; Max 1: 15). */
    static int stepBudget(int maxLevel) {
        if (maxLevel >= 3) return DEFAULT_STEPS;
        if (maxLevel == 2) return 25;
        return 15;
    }

    /** One action's signature: what it did, to which element / value, on which page state. */
    static String signature(String action, String target, String pageFingerprint) {
        return (action == null ? "" : action) + "|" + (target == null ? "" : target) + "|" + (pageFingerprint == null ? "" : pageFingerprint);
    }

    /** Records one step and says whether to go on. */
    Verdict record(String signature) {
        steps++;
        recent.add(signature == null ? "" : signature);
        if (recent.size() > 12) recent.remove(0);
        if (looping()) {
            loops++;
            recent.clear();   // a fresh repetition is needed to count again
            if (loops >= 2) return Verdict.ASK_USER;
            return steps >= maxSteps ? Verdict.STEP_LIMIT : Verdict.LOOP_WARN;
        }
        return steps >= maxSteps ? Verdict.STEP_LIMIT : Verdict.OK;
    }

    /** After the user answered (or took over), the loop count starts again. */
    void resetAfterUser() { loops = 0; recent.clear(); }

    /** Adds steps (the user granted more after the limit). */
    void extend(int more) { steps = Math.max(0, steps - Math.max(0, more)); }

    private boolean looping() {
        int n = recent.size();
        for (int p = 1; p <= 3; p++) {
            int need = p * 3;
            if (n < need) continue;
            boolean same = true;
            for (int i = n - need; i < n - p && same; i++) if (!recent.get(i).equals(recent.get(i + p))) same = false;
            if (!same) continue;
            // A period-p cycle must contain p different actions (ABAB with A==B is period 1, handled above).
            if (p > 1) {
                boolean distinct = false;
                for (int i = n - p; i < n - 1; i++) if (!recent.get(i).equals(recent.get(i + 1))) distinct = true;
                if (!distinct) continue;
            }
            return true;
        }
        return false;
    }
}
