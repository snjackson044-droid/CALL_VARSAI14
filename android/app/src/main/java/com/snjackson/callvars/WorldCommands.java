package com.snjackson.callvars;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.4.28 World mode: words and tool arguments -> world commands (plain Java, unit tested). Direction words ("ahead", "w",
 * "backwards", "strafe left") become forward / back / left / right; spoken one-liners while the world is open ("walk
 * forward 3", "turn left", "look up", "make it night") become a command the phone runs at once; drag paths written by the AI
 * ("0.2,0.8 0.5,0.5 0.8,0.3") become screen points; and the approval policy says which actions need the user's yes first.
 */
final class WorldCommands {
    static final String FORWARD = "forward", BACK = "back", LEFT = "left", RIGHT = "right";

    /** True while the World screen is open with a running world (AgentLevels routes movement words to the world). */
    static volatile boolean active;

    private WorldCommands() {}

    /** A direction word -> forward / back / left / right, or "" when it isn't one. */
    static String direction(String word) {
        String w = word == null ? "" : word.toLowerCase(Locale.ROOT).trim().replaceAll("[^a-z ]", "");
        w = w.replaceAll("^(go|walk|move|step|run|strafe|head)\\s+", "").trim();
        switch (w) {
            case "forward": case "forwards": case "ahead": case "straight": case "straight ahead": case "w": case "up": case "front": case "north":
                return FORWARD;
            case "back": case "backward": case "backwards": case "backwards up": case "s": case "down": case "behind": case "reverse": case "south":
                return BACK;
            case "left": case "a": case "west":
                return LEFT;
            case "right": case "d": case "east":
                return RIGHT;
            default: return "";
        }
    }

    /** The WASD key a direction presses (what Seed-World's keyboard input expects). */
    static String key(String direction) {
        switch (direction) {
            case FORWARD: return "w";
            case BACK: return "s";
            case LEFT: return "a";
            case RIGHT: return "d";
            default: return "";
        }
    }

    static int clampSteps(int steps) { return Math.max(1, Math.min(20, steps)); }

    /** How long a move holds its key on Seed-World: 400 ms per step, 0.4 s .. 4 s. */
    static int holdMs(int steps) { return Math.max(400, Math.min(4000, clampSteps(steps) * 400)); }

    /**
     * Degrees of turn -> Seed-World's normalized view delta (Web SDK sendViewDelta, each axis -1..1 per frame). A turn is
     * split into frames of at most 0.25 so big turns stay smooth: 180 degrees = 1.0 in total.
     */
    static double[] viewDeltas(double degrees) {
        double total = Math.max(-1, Math.min(1, degrees / 180.0));
        int n = Math.max(1, (int) Math.ceil(Math.abs(total) / 0.25));
        double[] out = new double[n];
        for (int i = 0; i < n; i++) out[i] = total / n;
        return out;
    }

    // ---------- Spoken shortcuts ----------

    /** A command the phone can run without the AI: {kind, arg1, arg2}. kind: move, look, instruct, perspective, reset, snapshot, exit, see. */
    static final class Spoken {
        final String kind, a, b;

        Spoken(String kind, String a, String b) {
            this.kind = kind;
            this.a = a;
            this.b = b;
        }

        @Override public String toString() { return kind + ":" + a + ":" + b; }
    }

    private static final Pattern MOVE = Pattern.compile("^(?:please )?(?:walk|move|go|step|run|head)\\s+(forward|forwards|ahead|straight ahead|straight|back|backward|backwards|left|right)(?:\\s+(\\d{1,2}|one|two|three|four|five|six|seven|eight|nine|ten)(?:\\s+(?:steps?|times|meters?|metres?))?)?$");
    private static final Pattern TURN = Pattern.compile("^(?:please )?(?:turn|look|spin|rotate)\\s+(left|right|around|up|down|back)(?:\\s+(\\d{1,3})\\s*(?:degrees?)?)?$");

    /** Short spoken world commands (only meaningful while the world is open). null when it's not one. */
    static Spoken spoken(String heard) {
        String h = heard == null ? "" : heard.toLowerCase(Locale.ROOT).replace("\u2019", "'")
                .replaceAll("(?i)\\b(call ?vars?|hey)\\b", "").replaceAll("[^a-z0-9' ]", " ").replaceAll("\\s+", " ").trim();
        if (h.isEmpty() || h.split(" ").length > 9) return null;
        Matcher m = MOVE.matcher(h);
        if (m.find()) return new Spoken("move", direction(m.group(1)), String.valueOf(m.group(2) == null ? 1 : number(m.group(2))));
        m = TURN.matcher(h);
        if (m.find()) {
            String w = m.group(1);
            int deg = m.group(2) == null ? (w.equals("around") || w.equals("back") ? 180 : w.equals("up") || w.equals("down") ? 20 : 45)
                    : Integer.parseInt(m.group(2));
            switch (w) {
                case "left": return new Spoken("look", String.valueOf(-deg), "0");
                case "right": case "around": case "back": return new Spoken("look", String.valueOf(deg), "0");
                case "up": return new Spoken("look", "0", String.valueOf(deg));
                default: return new Spoken("look", "0", String.valueOf(-deg));
            }
        }
        if (h.matches("^(switch to |go )?(first person|1st person)( view| mode)?$")) return new Spoken("perspective", "first", "");
        if (h.matches("^(switch to |go )?(third person|3rd person)( view| mode)?$")) return new Spoken("perspective", "third", "");
        if (h.matches("^(reset|restart) (the )?world$")) return new Spoken("reset", "", "");
        if (h.matches("^(take a )?(snapshot|screenshot|picture)( of (the )?world)?$")) return new Spoken("snapshot", "", "");
        if (h.matches("^(exit|leave|close|quit) (the )?world( mode)?$")) return new Spoken("exit", "", "");
        if (h.matches("^make it (night|nighttime|dark|darker|day|daytime|brighter|lighter|dusk|sunset|rain|rainy|snow|snowy|foggy|sunny)$"))
            return new Spoken("instruct", h, "");
        return null;
    }

    /** "open world mode", "world mode", "take me to the world": open the World screen. */
    static boolean opensWorld(String heard) {
        String h = heard == null ? "" : heard.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9 -]", " ").replaceAll("\\s+", " ").trim();
        if (h.split(" ").length > 8) return false;
        return h.matches("^(world mode|seed world|seed-world|abot world|abot-world)$")
                || h.matches(".*\\b(open|show|start|enter|launch|pull up|bring up|take me (in)?to)\\b.*\\b(world mode|the world screen|virtual world|seed-?world|abot-? ?world|your world)\\b.*");
    }

    private static int number(String w) {
        switch (w) {
            case "one": return 1;
            case "two": return 2;
            case "three": return 3;
            case "four": return 4;
            case "five": return 5;
            case "six": return 6;
            case "seven": return 7;
            case "eight": return 8;
            case "nine": return 9;
            case "ten": return 10;
            default:
                try { return clampSteps(Integer.parseInt(w)); } catch (NumberFormatException e) { return 1; }
        }
    }

    // ---------- Drag paths from the AI ----------

    /**
     * "x,y x,y ..." (0..1 screen space; also accepts ";" or "|" between points and 0..100 percentages) -> points. Bad
     * pairs are skipped; at most 64 points are kept.
     */
    static List<double[]> parsePath(String s) {
        List<double[]> out = new ArrayList<>();
        if (s == null) return out;
        Matcher m = Pattern.compile("(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)").matcher(s);
        boolean percent = false;
        List<double[]> raw = new ArrayList<>();
        while (m.find() && raw.size() < 64) {
            double x = Double.parseDouble(m.group(1)), y = Double.parseDouble(m.group(2));
            if (x > 1.0 || y > 1.0) percent = true;
            raw.add(new double[]{x, y});
        }
        for (double[] p : raw) {
            double x = percent ? p[0] / 100.0 : p[0], y = percent ? p[1] / 100.0 : p[1];
            out.add(new double[]{Math.max(0, Math.min(1, x)), Math.max(0, Math.min(1, y))});
        }
        return out;
    }

    /** Named paths the AI can use instead of coordinates: "left to right", "toward me", "away", "circle". */
    static List<double[]> namedPath(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT).trim();
        List<double[]> p = new ArrayList<>();
        if (n.contains("left to right") || n.equals("right")) { p.add(new double[]{0.2, 0.6}); p.add(new double[]{0.5, 0.6}); p.add(new double[]{0.8, 0.6}); }
        else if (n.contains("right to left") || n.equals("left")) { p.add(new double[]{0.8, 0.6}); p.add(new double[]{0.5, 0.6}); p.add(new double[]{0.2, 0.6}); }
        else if (n.contains("toward") || n.contains("closer") || n.contains("to me")) { p.add(new double[]{0.5, 0.4}); p.add(new double[]{0.5, 0.65}); p.add(new double[]{0.5, 0.85}); }
        else if (n.contains("away") || n.contains("farther") || n.contains("further")) { p.add(new double[]{0.5, 0.8}); p.add(new double[]{0.5, 0.5}); p.add(new double[]{0.5, 0.25}); }
        else if (n.contains("circle") || n.contains("around")) {
            for (int i = 0; i <= 12; i++) {
                double a = Math.PI * 2 * i / 12;
                p.add(new double[]{0.5 + 0.2 * Math.cos(a), 0.55 + 0.15 * Math.sin(a)});
            }
        }
        return p;
    }

    // ---------- Approval policy ----------

    /**
     * Whether an action needs the user's yes first. Free actions inside a world that's already running never ask. On a
     * paid provider (Seed-World bills each world build and each second of a session), creating a world and resetting it
     * (which starts a new session) need confirmed=true, which the AI only sets after the user said yes.
     */
    static boolean needsApproval(String action, boolean paidProvider) {
        if (!paidProvider) return false;
        return "create".equals(action) || "reset".equals(action);
    }
}
