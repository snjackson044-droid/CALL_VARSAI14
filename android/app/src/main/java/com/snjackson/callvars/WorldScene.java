package com.snjackson.callvars;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 4.4.28 World mode: the state of the offline Preview world (plain Java, unit tested). PreviewWorldProvider draws it;
 * nothing here touches Android. It keeps where the viewer stands and looks (x / z on a flat ground, yaw and pitch), the
 * perspective (first or third person), the light (day, dusk, night, brighter / darker), the weather, and a few named
 * objects. Typed instructions ("make it night", "add a red tree", "make it rain", "remove the rock") change it, drag paths
 * move an object, and describe() says what the viewer can see, which is what CallVars gets back as context when no vision
 * model is available.
 */
final class WorldScene {

    enum Light { DAY, DUSK, NIGHT }

    enum Weather { CLEAR, RAIN, SNOW, FOG }

    /** One thing standing in the world. Colors are 0xRRGGBB. */
    static final class Thing {
        final String name;
        double x, z;
        int color;
        final String shape;   // tree, rock, house, tower, ball, person

        Thing(String name, String shape, double x, double z, int color) {
            this.name = name;
            this.shape = shape;
            this.x = x;
            this.z = z;
            this.color = color;
        }
    }

    /** Where a thing shows on screen: x 0..1 left to right, distance in metres; visible=false when behind or out of view. */
    static final class OnScreen {
        final Thing thing;
        final double screenX, distance;
        final boolean visible;

        OnScreen(Thing thing, double screenX, double distance, boolean visible) {
            this.thing = thing;
            this.screenX = screenX;
            this.distance = distance;
            this.visible = visible;
        }
    }

    static final double STEP = 1.0;             // metres per move step
    static final double FOV = 70;               // horizontal field of view, degrees
    static final double MAX_PITCH = 60;
    static final int MAX_THINGS = 24;

    String prompt = "";
    boolean firstPerson = true;
    double x, z, yaw, pitch;                    // yaw 0 = looking north (+z); positive turns right
    Light light = Light.DAY;
    int brightness;                             // -3 (darker) .. +3 (brighter), on top of the light
    Weather weather = Weather.CLEAR;
    String ground = "grass";
    final List<Thing> things = new ArrayList<>();
    final List<String> events = new ArrayList<>();
    long tick;

    WorldScene() { }

    /** A fresh world from a prompt: the ground, light, weather and starting objects are picked from its words. */
    static WorldScene fromPrompt(String prompt, boolean firstPerson) {
        WorldScene s = new WorldScene();
        s.prompt = prompt == null ? "" : prompt.trim();
        s.firstPerson = firstPerson;
        s.seed();
        s.event("created" + (s.prompt.isEmpty() ? "" : ": " + Ui0.clip(s.prompt, 80)));
        return s;
    }

    /** Back to how the world started (same prompt and perspective). */
    void reset() {
        x = z = yaw = pitch = 0;
        brightness = 0;
        light = Light.DAY;
        weather = Weather.CLEAR;
        ground = "grass";
        things.clear();
        seed();
        event("reset");
    }

    private void seed() {
        String p = prompt.toLowerCase(Locale.ROOT);
        if (has(p, "beach|ocean|sea|coast|shore")) ground = "sand";
        else if (has(p, "snow|winter|arctic|ice|mountain")) ground = "snow";
        else if (has(p, "city|street|downtown|town|road")) ground = "street";
        else if (has(p, "desert|dune")) ground = "desert";
        else if (has(p, "space|moon|mars|planet")) ground = "moon";
        Light l = lightIn(p);
        if (l != null) light = l;
        Weather w = weatherIn(p);
        if (w != null) weather = w;
        // Starting objects: anything the prompt names that we can draw, else a small default scene.
        for (String[] k : KNOWN) if (has(p, k[0])) add(k[1], k[2], colorIn(p, defaultColor(k[2])));
        if (things.isEmpty()) {
            add("tree", "tree", 0x2E7D32);
            add("rock", "rock", 0x8D8D8D);
            add("house", "house", 0xB0563A);
        }
    }

    /** Words in a prompt or instruction -> {pattern, name, shape}. */
    private static final String[][] KNOWN = {
            {"trees?|forest|woods|pine", "tree", "tree"},
            {"rocks?|boulders?|stones?", "rock", "rock"},
            {"houses?|cabin|cottage|home|building", "house", "house"},
            {"towers?|lighthouse|skyscraper", "tower", "tower"},
            {"balls?|orb|sphere", "ball", "ball"},
            {"person|man|woman|friend|guy|npc|character|robot", "person", "person"},
            {"car|truck|vehicle", "car", "car"},
            {"dog|cat|animal|horse", "animal", "animal"},
    };

    private static int defaultColor(String shape) {
        switch (shape) {
            case "tree": return 0x2E7D32;
            case "rock": return 0x8D8D8D;
            case "house": return 0xB0563A;
            case "tower": return 0xD0D0D0;
            case "ball": return 0xE53935;
            case "car": return 0x1565C0;
            case "animal": return 0x8D6E63;
            default: return 0xFFB300;
        }
    }

    // ---------- Moving and looking ----------

    /** Moves in the facing direction: forward / back / left / right (strafe). Steps are clamped 1..20. */
    void move(String direction, int steps) {
        int n = Math.max(1, Math.min(20, steps));
        double r = Math.toRadians(yaw);
        double fx = Math.sin(r), fz = Math.cos(r);       // forward
        double rx = Math.cos(r), rz = -Math.sin(r);      // right
        double dx = 0, dz = 0;
        switch (direction) {
            case WorldCommands.FORWARD: dx = fx; dz = fz; break;
            case WorldCommands.BACK: dx = -fx; dz = -fz; break;
            case WorldCommands.LEFT: dx = -rx; dz = -rz; break;
            case WorldCommands.RIGHT: dx = rx; dz = rz; break;
            default: return;
        }
        x += dx * STEP * n;
        z += dz * STEP * n;
        x = Math.max(-200, Math.min(200, x));
        z = Math.max(-200, Math.min(200, z));
        tick++;
        event("move " + direction + " " + n);
    }

    /** Turns the view: yaw degrees right (negative = left), pitch degrees up (negative = down, clamped to +-60). */
    void look(double dYaw, double dPitch) {
        yaw = norm(yaw + dYaw);
        pitch = Math.max(-MAX_PITCH, Math.min(MAX_PITCH, pitch + dPitch));
        tick++;
        if (Math.abs(dYaw) >= 1 || Math.abs(dPitch) >= 1) event(String.format(Locale.ROOT, "look yaw %+.0f pitch %+.0f", dYaw, dPitch));
    }

    void setFirstPerson(boolean on) {
        if (firstPerson == on) return;
        firstPerson = on;
        event(on ? "first person" : "third person");
    }

    static double norm(double deg) {
        double d = deg % 360;
        if (d > 180) d -= 360;
        if (d <= -180) d += 360;
        return d;
    }

    // ---------- Instructions ----------

    /** Applies a typed instruction. Returns what changed in a few words, or "" when nothing was understood. */
    String instruct(String text) {
        String t = text == null ? "" : text.toLowerCase(Locale.ROOT).trim();
        if (t.isEmpty()) return "";
        List<String> did = new ArrayList<>();
        Light l = lightIn(t);
        if (l != null) { light = l; brightness = 0; did.add(l.name().toLowerCase(Locale.ROOT)); }
        if (has(t, "darker|dimmer|darken")) { brightness = Math.max(-3, brightness - 1); did.add("darker"); }
        if (has(t, "brighter|lighter|brighten")) { brightness = Math.min(3, brightness + 1); did.add("brighter"); }
        Weather w = weatherIn(t);
        if (w != null) { weather = w; did.add(w == Weather.CLEAR ? "clear sky" : w.name().toLowerCase(Locale.ROOT)); }
        boolean remove = has(t, "remove|delete|get rid of|take away|destroy");
        boolean add = !remove && has(t, "add|put|place|spawn|build|create|make (a|an|some)|plant|there should be|show me (a|an)");
        String recolor = null;
        Matcher m = Pattern.compile("\\b(?:make|paint|turn|color)\\s+(?:the\\s+)?(\\w+)\\s+(red|green|blue|yellow|orange|purple|pink|white|black|gray|grey|brown|gold)\\b").matcher(t);
        if (m.find()) recolor = m.group(1);
        for (String[] k : KNOWN) {
            if (!has(t, k[0])) continue;
            if (remove) {
                Thing g = nearest(k[1]);
                if (g != null) { things.remove(g); did.add("removed " + g.name); }
            } else if (recolor != null && recolor.matches(k[0])) {
                Thing g = nearest(k[1]);
                if (g != null) { g.color = colorIn(t, g.color); did.add(g.name + " recolored"); }
            } else if (add) {
                Thing g = add(k[1], k[2], colorIn(t, defaultColor(k[2])));
                if (g != null) did.add("added " + g.name);
            }
        }
        if (did.isEmpty()) {
            event("instruction (not understood by Preview): " + Ui0.clip(text, 60));
            return "";
        }
        tick++;
        String s = String.join(", ", did);
        event("instruction: " + s);
        return s;
    }

    /** Places a new thing a few metres ahead of the viewer, a little to the side so it doesn't cover others. */
    Thing add(String name, String shape, int color) {
        if (things.size() >= MAX_THINGS) return null;
        int n = 0;
        for (Thing t : things) if (t.name.startsWith(name)) n++;
        String nm = n == 0 ? name : name + " " + (n + 1);
        int k = things.size() % 5;                               // ahead, then right / left, then further right / left
        double off = k == 0 ? 0 : (k % 2 == 1 ? 1 : -1) * ((k + 1) / 2) * 14;
        double r = Math.toRadians(yaw + off);
        double d = 10 + (things.size() % 3) * 5;
        Thing g = new Thing(nm, shape, x + Math.sin(r) * d, z + Math.cos(r) * d, color);
        things.add(g);
        return g;
    }

    Thing find(String name) {
        if (name == null || name.trim().isEmpty()) return null;
        String n = name.toLowerCase(Locale.ROOT).replaceAll("^(the|a|an)\\s+", "").trim();
        for (Thing t : things) if (t.name.equals(n)) return t;
        for (Thing t : things) if (t.name.startsWith(n) || n.startsWith(t.name) || t.shape.equals(n)) return t;
        return null;
    }

    private Thing nearest(String name) {
        Thing best = null;
        double bd = Double.MAX_VALUE;
        for (Thing t : things) {
            if (!t.name.startsWith(name) && !t.shape.equals(name)) continue;
            double d = Math.hypot(t.x - x, t.z - z);
            if (d < bd) { bd = d; best = t; }
        }
        return best;
    }

    // ---------- Drag paths ----------

    /**
     * Guides a thing along a path drawn on screen: points are {x 0..1, y 0..1} in screen space; y 0 is the top (far
     * away) and 1 the bottom (close). The thing ends where the path ends. With no name, the visible thing closest to the
     * path's first point is moved. Returns the moved thing's name, or null.
     */
    String guide(String name, List<double[]> path) {
        if (path == null || path.isEmpty()) return null;
        Thing g = find(name);
        if (g == null) g = closestTo(path.get(0)[0]);
        if (g == null) return null;
        double[] end = path.get(path.size() - 1);
        double[] w = screenToGround(end[0], end[1]);
        g.x = w[0];
        g.z = w[1];
        tick++;
        event("guide " + g.name + " along " + path.size() + " points");
        return g.name;
    }

    private Thing closestTo(double sx) {
        Thing best = null;
        double bd = Double.MAX_VALUE;
        for (OnScreen o : view()) {
            if (!o.visible) continue;
            double d = Math.abs(o.screenX - sx);
            if (d < bd) { bd = d; best = o.thing; }
        }
        return best;
    }

    /** A screen point to a spot on the ground in front of the viewer (bottom of the screen ~2 m, top ~30 m). */
    double[] screenToGround(double sx, double sy) {
        double y = Math.max(0, Math.min(1, sy));
        double dist = 2 + (1 - y) * 28;
        double ang = Math.toRadians(yaw + (Math.max(0, Math.min(1, sx)) - 0.5) * FOV);
        return new double[]{x + Math.sin(ang) * dist, z + Math.cos(ang) * dist};
    }

    // ---------- What the viewer sees ----------

    /** Every thing with its place on screen, nearest last (so drawing in order paints near things on top). */
    List<OnScreen> view() {
        List<OnScreen> out = new ArrayList<>();
        for (Thing t : things) {
            double dx = t.x - x, dz = t.z - z;
            double dist = Math.hypot(dx, dz);
            double bearing = Math.toDegrees(Math.atan2(dx, dz));
            double rel = norm(bearing - yaw);
            boolean vis = Math.abs(rel) <= FOV / 2 + 4 && dist > 0.3 && dist < 80;
            out.add(new OnScreen(t, 0.5 + rel / FOV, dist, vis));
        }
        Collections.sort(out, (a, b) -> Double.compare(b.distance, a.distance));
        return out;
    }

    /** Light level 0..1 for drawing (day ~1, dusk ~0.55, night ~0.2, plus brighter / darker). */
    double lightLevel() {
        double base = light == Light.DAY ? 1.0 : light == Light.DUSK ? 0.55 : 0.2;
        return Math.max(0.05, Math.min(1.0, base + brightness * 0.12));
    }

    String facing() {
        String[] dirs = {"north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest"};
        double d = yaw < 0 ? yaw + 360 : yaw;
        return dirs[(int) Math.round(d / 45.0) % 8];
    }

    /** What the viewer sees, in plain words (CallVars' context when no vision model looks at the frame). */
    String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append(firstPerson ? "First person" : "Third person (CallVars is standing in view)");
        sb.append(", facing ").append(facing());
        if (pitch > 15) sb.append(", looking up"); else if (pitch < -15) sb.append(", looking down");
        sb.append(". ");
        sb.append(lightWords()).append(", ").append(weatherWords()).append(", ").append(ground).append(" underfoot. ");
        List<String> seen = new ArrayList<>();
        List<OnScreen> v = view();
        for (int i = v.size() - 1; i >= 0; i--) {
            OnScreen o = v.get(i);
            if (!o.visible) continue;
            String side = o.screenX < 0.38 ? "to the left" : o.screenX > 0.62 ? "to the right" : "ahead";
            seen.add(colorName(o.thing.color) + " " + o.thing.name + " " + side + " about " + Math.round(o.distance) + " m away");
        }
        if (seen.isEmpty()) sb.append("Nothing in view but open ").append(ground).append('.');
        else sb.append("In view: ").append(String.join("; ", seen)).append('.');
        int behind = 0;
        for (OnScreen o : v) if (!o.visible) behind++;
        if (behind > 0) sb.append(' ').append(behind).append(behind == 1 ? " thing is" : " things are").append(" out of view.");
        return sb.toString();
    }

    /** What you'd hear (the Preview has no real audio; Seed-World streams synchronized audio with the video). */
    String soundscape() {
        List<String> s = new ArrayList<>();
        if (weather == Weather.RAIN) s.add("rain");
        if (weather == Weather.SNOW) s.add("muffled quiet of snow");
        if (light == Light.NIGHT) s.add("crickets");
        if ("street".equals(ground)) s.add("distant traffic");
        if ("sand".equals(ground)) s.add("waves");
        if (s.isEmpty()) s.add("a light breeze");
        return String.join(", ", s);
    }

    private String lightWords() {
        String b = brightness < 0 ? " (darker)" : brightness > 0 ? " (brighter)" : "";
        return (light == Light.DAY ? "Daytime" : light == Light.DUSK ? "Dusk" : "Night") + b;
    }

    private String weatherWords() {
        switch (weather) {
            case RAIN: return "raining";
            case SNOW: return "snowing";
            case FOG: return "foggy";
            default: return "clear sky";
        }
    }

    // ---------- Event log ----------

    void event(String e) {
        events.add(e);
        if (events.size() > 40) events.remove(0);
    }

    List<String> recentEvents(int n) {
        int from = Math.max(0, events.size() - n);
        return new ArrayList<>(events.subList(from, events.size()));
    }

    // ---------- Word helpers ----------

    static boolean has(String text, String alternatives) {
        return Pattern.compile("\\b(" + alternatives + ")\\b").matcher(text).find();
    }

    static Light lightIn(String t) {
        if (has(t, "night|nighttime|midnight|moonlight|dark sky")) return Light.NIGHT;
        if (has(t, "dusk|sunset|sundown|evening|twilight|golden hour|dawn|sunrise")) return Light.DUSK;
        if (has(t, "daytime|midday|noon|morning|sunny|daylight|make it day")) return Light.DAY;
        return null;
    }

    static Weather weatherIn(String t) {
        if (has(t, "stop (the )?(rain|snow)|clear (the )?sky|clear weather|no (rain|snow|fog)")) return Weather.CLEAR;
        if (has(t, "rain|raining|rainy|storm|stormy|downpour")) return Weather.RAIN;
        if (has(t, "snow|snowing|snowy|blizzard")) return Weather.SNOW;
        if (has(t, "fog|foggy|mist|misty|haze")) return Weather.FOG;
        return null;
    }

    private static final String[][] COLORS = {
            {"red", "E53935"}, {"green", "43A047"}, {"blue", "1E88E5"}, {"yellow", "FDD835"}, {"orange", "FB8C00"},
            {"purple", "8E24AA"}, {"pink", "EC407A"}, {"white", "F5F5F5"}, {"black", "212121"}, {"gray", "8D8D8D"},
            {"grey", "8D8D8D"}, {"brown", "6D4C41"}, {"gold", "FFC107"},
    };

    static int colorIn(String t, int fallback) {
        for (String[] c : COLORS) if (has(t, c[0])) return Integer.parseInt(c[1], 16);
        return fallback;
    }

    static String colorName(int color) {
        String best = "";
        long bd = Long.MAX_VALUE;
        int r = (color >> 16) & 255, g = (color >> 8) & 255, b = color & 255;
        for (String[] c : COLORS) {
            int v = Integer.parseInt(c[1], 16);
            long d = sq(((v >> 16) & 255) - r) + sq(((v >> 8) & 255) - g) + sq((v & 255) - b);
            if (d < bd) { bd = d; best = c[0]; }
        }
        return best.equals("grey") ? "gray" : best;
    }

    private static long sq(int v) { return (long) v * v; }

    /** Tiny plain-Java helpers (Ui needs Android). */
    static final class Ui0 {
        static String clip(String s, int max) {
            if (s == null) return "";
            return s.length() <= max ? s : s.substring(0, Math.max(0, max - 1)) + "\u2026";
        }
    }
}
