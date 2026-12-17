package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Base64;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.num;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 4.4.28 World mode: CallVars inside an interactive AI-generated world.
 *
 * Owns the providers (offline Preview, Seed-World 1.0), the World screen, and CallVars' uplink into the world: the world_*
 * tools let his chat and voice move, look, change the scene, guide objects, look at what he sees and control the session,
 * through the same tool loop and approval rules as everything else (a world build or reset on the paid Seed-World needs
 * the user's yes: confirmed=true, and the screen asks too). What the world shows and sounds like comes back to him as
 * context: a vision model looks at the current frame (world_see, "What do you see?"), the Preview also describes its own
 * scene in words, and the world's recent events and sounds are added to his instructions every turn while it runs.
 *
 * Settings > World: provider Auto (default: Abot World (fal) when a fal key is found, else Seed-World when its key is
 * saved, else Preview) / Preview / Seed-World / Abot World (fal), the fal key and the paid-session cap (4.4.29), the Ark
 * API key (encrypted store), base URL, model id and Web SDK URL.
 */
final class WorldHub implements WorldProvider.Sink {
    static final String PREF_PROVIDER = "world_provider";
    static final int REQ_IMAGE = 7481;

    private final Activity a;
    private final Features.Host host;
    private final SharedPreferences prefs;
    private final PreviewWorldProvider preview = new PreviewWorldProvider();
    private final SeedWorldProvider seed;
    private final FalWorldProvider fal;
    private volatile boolean falKeyCached;
    private volatile long falKeyCheckedAt;
    private volatile String costLine = "";
    final WorldScreen screen;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "World"));

    private volatile WorldProvider current;
    private volatile boolean creating;
    private volatile boolean firstPerson = true;
    private volatile String lastPrompt = "", pickedImage = null;
    private volatile String lastSeen = "", lastRecording = "";
    private volatile long lastSeenAt;
    private final List<String> log = new ArrayList<>();

    WorldHub(Activity a, Features.Host host) {
        this.a = a;
        this.host = host;
        this.prefs = host.prefs();
        this.seed = new SeedWorldProvider(a, prefs);
        this.fal = new FalWorldProvider(a, prefs);
        this.screen = new WorldScreen(a, this);
        firstPerson = prefs.getBoolean("world_first_person", true);
        lastPrompt = prefs.getString("world_last_prompt", "");
    }

    // ---------- State ----------

    WorldAccess access() {
        return WorldAccess.decide(prefs.getString(PREF_PROVIDER, WorldAccess.AUTO), falKeySet(), SeedWorldProvider.keySet(a),
                prefs.getString(SeedWorldProvider.PREF_BASE, SeedWorldApi.DEFAULT_BASE_URL),
                prefs.getString(SeedWorldProvider.PREF_MODEL, SeedWorldApi.DEFAULT_MODEL));
    }

    private WorldProvider providerFor(WorldAccess acc) {
        if (!acc.ready) return null;
        if (WorldAccess.FAL.equals(acc.provider)) return fal;
        return WorldAccess.SEED.equals(acc.provider) ? seed : preview;
    }

    /** Whether a fal key is on the phone (looked up at most every 3 s: access() runs on every touch). */
    private boolean falKeySet() {
        long now = System.currentTimeMillis();
        if (now - falKeyCheckedAt > 3000) {
            falKeyCached = FalWorldProvider.keySet(a);
            falKeyCheckedAt = now;
        }
        return falKeyCached;
    }

    private void falKeyChanged() { falKeyCheckedAt = 0; }

    /** Approval text for a paid build: what it bills and, on fal, the cap. */
    private String paidTerms(WorldAccess acc) {
        if (WorldAccess.FAL.equals(acc.provider)) {
            WorldCost c = new WorldCost(FalWorldApi.USD_PER_SECOND, FalWorldProvider.capMinutes(prefs));
            return "Abot World on fal bills $0.00125 per second while the session is open (" + c.terms() + "). Leaving the world stops it.";
        }
        return "Seed-World bills each world build and each second of a live session (up to 60 s).";
    }

    boolean running() { WorldProvider p = current; return p != null && p.running(); }

    boolean creating() { return creating; }

    boolean firstPerson() { return firstPerson; }

    String lastPrompt() { return lastPrompt; }

    boolean hasImage() { return pickedImage != null; }

    /** The reason a button is off right now, or "" (also used by the touch layer). */
    boolean canUse(String button) { return access().disabledReason(button, running(), creating, hasWorld()).isEmpty(); }

    /** A world was built and not exited (its live session may have ended; Reset starts a new one). */
    boolean hasWorld() { return current != null; }

    private void updateActive() { WorldCommands.active = running() && screen.showing(); }

    void open() { a.runOnUiThread(() -> { screen.show(); updateActive(); }); }

    void openSettings() { host.openSettings(); }

    void screenClosed() {
        // Closing the screen leaves the world (the session would keep billing on Seed-World otherwise).
        if (running() || creating) exitWorld("screen closed");
        WorldCommands.active = false;
    }

    // ---------- Actions (buttons and tools share these; each returns a short result) ----------

    /** From the Create button: asks first on Seed-World (it bills each build). */
    void createFromScreen(String prompt) {
        WorldAccess acc = access();
        if (acc.paid()) {
            boolean f = WorldAccess.FAL.equals(acc.provider);
            new AlertDialog.Builder(a).setTitle(f ? "Start a paid Abot World session?" : "Build this world on Seed-World?")
                    .setMessage(paidTerms(acc) + (f ? " Start it?" : " Build it?"))
                    .setPositiveButton(f ? "Start" : "Build", (d, w) -> createAsync(prompt, "button"))
                    .setNegativeButton("Cancel", null).show();
        } else createAsync(prompt, "button");
    }

    private void createAsync(String prompt, String via) {
        worker.execute(() -> {
            String r = create(prompt, via);
            toast(r);
        });
    }

    /** Builds a world and enters it. Blocks (Seed-World: until it's built and connected). */
    String create(String prompt, String via) {
        WorldAccess acc = access();
        WorldProvider p = providerFor(acc);
        if (p == null) return acc.reason;
        if (creating) return "A world is already being built";
        String pr = prompt == null ? "" : prompt.trim();
        if (pr.isEmpty() && pickedImage == null) {
            if (!lastPrompt.isEmpty()) pr = lastPrompt;
            else if (p != fal) return "Describe the world or pick a picture first";   // Abot World has a default world
        }
        WorldProvider old = current;
        if (old != null) old.exit();
        creating = true;
        lastSeen = "";
        screen.refresh();
        screen.attachProviderView(null);
        try {
            lastPrompt = pr;
            prefs.edit().putString("world_last_prompt", pr).apply();
            current = p;
            p.start(pr, pickedImage, firstPerson, this);
            screen.attachProviderView(p.view(a));
            note("World created (" + p.label() + ", " + (firstPerson ? "first" : "third") + " person" + (via.isEmpty() ? "" : ", by " + via) + ")");
            return "In the world now (" + p.label() + "). " + (p.describe().isEmpty() ? "" : p.describe());
        } catch (Exception e) {
            current = null;
            String m = SeedWorldApi.redact(String.valueOf(e.getMessage()));
            screen.status(m);
            note("Couldn't create the world: " + m);
            return "Couldn't create the world: " + m;
        } finally {
            creating = false;
            updateActive();
            screen.refresh();
        }
    }

    String move(String dir, int steps, String via) {
        String d = WorldCommands.direction(dir);
        if (d.isEmpty()) return "Say forward, back, left or right";
        String why = access().disabledReason("move", running(), creating);
        if (!why.isEmpty()) return why;
        current.move(d, WorldCommands.clampSteps(steps));
        return "Moved " + d + " " + WorldCommands.clampSteps(steps) + (steps == 1 ? " step" : " steps");
    }

    /** The pad's press / release: true when the provider holds the key itself (Seed-World), else the screen repeats move(). */
    boolean hold(String dir, boolean down) {
        WorldProvider p = current;
        if (p == null || !canUse("move")) return false;
        return p.holdKey(dir, down);
    }

    String look(double yaw, double pitch, String via) {
        String why = access().disabledReason("look", running(), creating);
        if (!why.isEmpty()) return why;
        current.look(yaw, pitch);
        return String.format(Locale.ROOT, "Turned %s%s", Math.abs(yaw) < 1 ? "" : (yaw > 0 ? "right " : "left ") + Math.round(Math.abs(yaw)) + "\u00B0",
                Math.abs(pitch) < 1 ? "" : (Math.abs(yaw) < 1 ? "" : ", ") + (pitch > 0 ? "up " : "down ") + Math.round(Math.abs(pitch)) + "\u00B0");
    }

    /** From the instruction box: runs off the main thread. */
    void instruct(String text, String via) {
        worker.execute(() -> toast(instructNow(text, via)));
    }

    String instructNow(String text, String via) {
        String why = access().disabledReason("instruct", running(), creating);
        if (!why.isEmpty()) return why;
        try {
            String r = current.instruct(text);
            note("Changed the world: " + WorldScene.Ui0.clip(text, 80) + (via.isEmpty() ? "" : " (" + via + ")"));
            return r;
        } catch (Exception e) {
            return "Couldn't change the world: " + SeedWorldApi.redact(String.valueOf(e.getMessage()));
        }
    }

    String guide(String object, List<double[]> path, String via) {
        String why = access().disabledReason("path", running(), creating);
        if (!why.isEmpty()) return why;
        String r = current.guide(object == null ? "" : object, path);
        if ("button".equals(via)) toast(r);
        return r;
    }

    String perspective(boolean fp, String via) {
        String why = access().disabledReason("perspective", running(), creating);
        if (!why.isEmpty()) return why;
        firstPerson = fp;
        prefs.edit().putBoolean("world_first_person", fp).apply();
        WorldProvider p = current;
        if (p != null && p.running()) worker.execute(() -> p.setFirstPerson(fp));
        screen.refresh();
        return fp ? "First person" : "Third person" + (p != null && p.running() && p.paid() ? " (" + p.label() + " asked to switch; new worlds start that way)" : "");
    }

    void resetFromScreen() {
        if (current != null && current.paid()) {
            String msg = current == fal
                    ? (current.running() ? "Restarts the world inside this Abot World session (the session keeps billing $0.075/min until you leave)."
                    : "The session ended, so this starts a new paid Abot World session (" + new WorldCost(FalWorldApi.USD_PER_SECOND, FalWorldProvider.capMinutes(prefs)).terms() + ").")
                    : "On Seed-World this starts a new live session on the same world, which is billed again.";
            new AlertDialog.Builder(a).setTitle("Reset the world?")
                    .setMessage(msg)
                    .setPositiveButton("Reset", (d, w) -> worker.execute(() -> toast(reset("button"))))
                    .setNegativeButton("Cancel", null).show();
        } else worker.execute(() -> toast(reset("button")));
    }

    String reset(String via) {
        WorldProvider p = current;
        if (p == null) return "Create a world first";
        if (creating) return "Building the world\u2026";
        try {
            creating = true;
            screen.refresh();
            p.reset();
            lastSeen = "";
            screen.seen("");
            note("World reset");
            return "Back to the start of the world";
        } catch (Exception e) {
            return "Couldn't reset: " + SeedWorldApi.redact(String.valueOf(e.getMessage()));
        } finally {
            creating = false;
            updateActive();
            screen.refresh();
        }
    }

    /** Saves the current picture to the workspace (world/) and, on Android 10+, to Pictures/CallVars. */
    String snapshot(String via) {
        if ("button".equals(via)) { worker.execute(() -> toast(snapshotNow())); return "Saving"; }
        return snapshotNow();
    }

    private String snapshotNow() {
        String why = access().disabledReason("snapshot", running(), creating);
        if (!why.isEmpty()) return why;
        Bitmap b = current.snapshot();
        if (b == null) return "No picture to save yet";
        String name = "world-" + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new java.util.Date()) + ".jpg";
        String where = "";
        try {
            File dir = new File(host.tools().workspace(), "world");
            if (!dir.isDirectory() && !dir.mkdirs()) throw new Exception("no folder");
            try (FileOutputStream o = new FileOutputStream(new File(dir, name))) { b.compress(Bitmap.CompressFormat.JPEG, 90, o); }
            where = "world/" + name + " in the workspace";
        } catch (Exception e) {
            return "Couldn't save the snapshot: " + e.getMessage();
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CallVars");
                Uri u = a.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
                if (u != null) try (OutputStream o = a.getContentResolver().openOutputStream(u)) { b.compress(Bitmap.CompressFormat.JPEG, 90, o); }
                where += " and Pictures/CallVars";
            } catch (Exception ignored) { }
        }
        note("Snapshot saved");
        return "Saved the snapshot to " + where;
    }

    void seeFromScreen() {
        worker.execute(() -> {
            String r = see("");
            screen.seen(r);
            host.postNote("CallVars", "\uD83C\uDF0D " + r);
        });
    }

    /** CallVars looks at the current frame: a vision model when the AI can see pictures, else the provider's own words. */
    String see(String question) {
        String why = access().disabledReason("see", running(), creating);
        if (!why.isEmpty()) return why;
        WorldProvider p = current;
        String words = p.describe();
        String seen = "";
        Bitmap b = p.snapshot();
        AiClient ai = host.ai();
        if (b != null && ai != null && ai.onlineConfigured()) {
            try {
                String q = question == null || question.trim().isEmpty() ? "What do you see? Describe the scene in two or three sentences." : question;
                seen = ai.vision("You are CallVars, standing inside an interactive AI-generated virtual world (a " + p.label()
                        + " world). This is your current view" + (firstPerson ? "" : " in third person (you are the figure in view)")
                        + ". Describe plainly what you see: the place, objects and where they are (left, ahead, right, near, far), "
                        + "light and weather, anything moving. Then answer the question if one is asked. Speak as yourself (\"I see...\").",
                        dataUrl(b, 768), q, "low");
            } catch (Exception e) {
                seen = "";
            }
        }
        String out = seen.trim().isEmpty() ? (words.isEmpty() ? "I can't see the world clearly right now." : words) : seen.trim();
        lastSeen = out;
        lastSeenAt = System.currentTimeMillis();
        screen.seen(WorldScene.Ui0.clip(out, 220));
        return out + (seen.isEmpty() || words.isEmpty() || p.paid() ? "" : " [Preview scene data: " + words + "]");
    }

    void exitWorld(String via) {
        WorldProvider p = current;
        current = null;
        creating = false;
        if (p != null) {
            worker.execute(p::exit);
            note("Left the world");
        }
        screen.attachProviderView(null);
        WorldCommands.active = false;
        screen.refresh();
    }

    // ---------- Picture for the first frame ----------

    void pickImage() {
        try {
            a.startActivityForResult(PhotoPicker.intent(a, PhotoPicker.IMAGES, 1), REQ_IMAGE);
        } catch (Exception e) {
            toast("Couldn't open the photo picker");
        }
    }

    boolean onResult(int request, int result, Intent data) {
        if (request != REQ_IMAGE) return false;
        if (result != Activity.RESULT_OK || data == null) return true;
        List<Uri> uris = PhotoPicker.uris(data);
        if (uris.isEmpty() && data.getData() != null) uris.add(data.getData());
        if (uris.isEmpty()) return true;
        Uri u = uris.get(0);
        worker.execute(() -> {
            try (InputStream in = a.getContentResolver().openInputStream(u)) {
                Bitmap b = BitmapFactory.decodeStream(in);
                if (b == null) throw new Exception("not a picture");
                pickedImage = dataUrl(b, 1280);
                screen.imagePicked(true);
                if (!running()) screen.frame(b);
                toast("Picture ready: it becomes the world's first frame");
            } catch (Exception e) {
                pickedImage = null;
                screen.imagePicked(false);
                toast("Couldn't read that picture");
            }
        });
        return true;
    }

    private static String dataUrl(Bitmap b, int maxSide) {
        Bitmap s = b;
        int w = b.getWidth(), h = b.getHeight();
        if (Math.max(w, h) > maxSide) {
            float k = maxSide / (float) Math.max(w, h);
            s = Bitmap.createScaledBitmap(b, Math.max(1, Math.round(w * k)), Math.max(1, Math.round(h * k)), true);
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        s.compress(Bitmap.CompressFormat.JPEG, 85, o);
        return "data:image/jpeg;base64," + Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
    }

    // ---------- WorldProvider.Sink ----------

    @Override public void frame(Bitmap b) { screen.frame(b); }

    @Override public void status(String text) {
        screen.status(text);
        WorldProvider p = current;
        if (p != null && p.view(a) != null) screen.attachProviderView(p.view(a));   // Seed-World's live view, as soon as it exists
    }

    @Override public void event(String text) {
        if (text != null && text.startsWith("RECORDING ")) {
            lastRecording = text.substring(10).trim();
            host.postLink(lastRecording, "Seed-World recording (link works for 24 hours)");
            return;
        }
        synchronized (log) {
            log.add(text);
            if (log.size() > 30) log.remove(0);
        }
    }

    @Override public void cost(String line) {
        costLine = line == null ? "" : line;
        screen.cost(costLine);
    }

    @Override public void closed(String reason) {
        screen.status(reason);
        screen.attachProviderView(current == null ? null : current.view(a));
        updateActive();
        screen.refresh();
        host.postNote("CallVars", "\uD83C\uDF0D " + reason);
    }

    private void note(String s) { event(s); }

    private void toast(String s) {
        if (s == null || s.isEmpty()) return;
        a.runOnUiThread(() -> Toast.makeText(a, WorldScene.Ui0.clip(s, 160), Toast.LENGTH_SHORT).show());
    }

    // ---------- CallVars' tools ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("world_open", "Open the World screen (World mode): you, CallVars, inside an interactive AI-generated world. With a "
                        + "prompt it also builds that world. On a paid provider (Abot World on fal, Seed-World) building needs the user's yes first: confirmed=true.",
                props("prompt", str("What the world should be, optional (space, things in it, light, view)"),
                        "perspective", str("first or third person, optional"),
                        "confirmed", bool("True only after the user said yes (paid worlds are billed)")), (String[]) null));
        t.put(fn("world_create", "Build a new world from a description (and the picture the user picked on the World screen, if any) "
                        + "and step into it. Preview (offline) is free; Abot World (fal, ~$0.075/min, capped) and Seed-World are billed, so ask first and pass confirmed=true.",
                props("prompt", str("The world: space, main things, light, view. Clear visible details, one scene"),
                        "perspective", str("first (default) or third person"),
                        "confirmed", bool("True only after the user said yes (needed on paid providers)")), "prompt"));
        t.put(fn("world_move", "Walk in the world (like holding W/A/S/D).",
                props("direction", str("forward, back, left or right"), "steps", num("1 to 20, default 2"),
                        "look_after", bool("True to look at the new view and describe it")), "direction"));
        t.put(fn("world_look", "Turn your view in the world (like moving the mouse): right / left and up / down.",
                props("turn_degrees", num("Degrees to turn right; negative turns left (-180..180)"),
                        "tilt_degrees", num("Degrees to look up; negative looks down (-60..60)"),
                        "look_after", bool("True to look at the new view and describe it")), (String[]) null));
        t.put(fn("world_change", "Change the world with an instruction, one change at a time (\"make it night\", \"make it rain\", "
                        + "\"add a red ball\", \"the dog runs to the left\"), or pick one of Seed-World's suggestions by id. On Abot World, "
                        + "\"preset NAME\" switches to one of its built-in worlds.",
                props("instruction", str("One change, in plain words"), "suggestion_id", str("A Seed-World suggestion id, instead of an instruction")),
                (String[]) null));
        t.put(fn("world_guide", "Guide an object or character along a path (like dragging it on screen). Give a named path or points.",
                props("object", str("What to move, as you see it (e.g. red ball), optional"),
                        "path", str("left to right, right to left, toward me, away, or circle"),
                        "points", str("Or screen points x,y from 0 to 1 (0,0 top-left), e.g. \"0.3,0.7 0.5,0.5 0.8,0.4\"")), (String[]) null));
        t.put(fn("world_see", "Look at what you see in the world right now (the current frame) and describe it or answer a question.",
                props("question", str("What to look for, optional")), (String[]) null));
        t.put(fn("world_control", "World session control: status, snapshot (save the picture), first_person, third_person, reset "
                        + "(back to the start; on a paid provider confirmed=true after the user's yes) or exit. status also gives the running cost.",
                props("action", str("status, snapshot, first_person, third_person, reset or exit"),
                        "confirmed", bool("True only after the user said yes (reset on a paid provider)")), "action"));
    }

    /** Runs one of the world tools; null when the name isn't ours. Called on the AI's thread. */
    String run(String name, JSONObject args) throws Exception {
        if (!name.startsWith("world_")) return null;
        WorldAccess acc = access();
        switch (name) {
            case "world_open": {
                open();
                String pr = args.optString("prompt", "").trim();
                if (pr.isEmpty()) return acc.ready ? "Opened the World screen (" + acc.status + "). Ask what world to build, or build one with world_create."
                        : "Opened the World screen, but: " + acc.status + ". " + acc.reason + ".";
                return createTool(pr, args.optString("perspective", ""), args.optBoolean("confirmed", false), acc);
            }
            case "world_create":
                open();
                return createTool(args.optString("prompt", ""), args.optString("perspective", ""), args.optBoolean("confirmed", false), acc);
            case "world_move": {
                String r = move(args.optString("direction", ""), args.optInt("steps", 2), "CallVars");
                return after(r, args);
            }
            case "world_look": {
                String r = look(args.optDouble("turn_degrees", 0), args.optDouble("tilt_degrees", 0), "CallVars");
                return after(r, args);
            }
            case "world_change": {
                String sid = args.optString("suggestion_id", "").trim();
                if (!sid.isEmpty()) return instructNow("suggestion " + sid, "CallVars");
                String ins = args.optString("instruction", "").trim();
                if (ins.isEmpty()) return "Say what to change";
                return instructNow(ins, "CallVars");
            }
            case "world_guide": {
                List<double[]> pts = WorldCommands.parsePath(args.optString("points", ""));
                if (pts.size() < 2) pts = WorldCommands.namedPath(args.optString("path", ""));
                if (pts.size() < 2) return "Give a path (left to right, right to left, toward me, away, circle) or at least two points";
                return guide(args.optString("object", ""), pts, "CallVars");
            }
            case "world_see":
                return see(args.optString("question", ""));
            case "world_control": {
                String act = args.optString("action", "status").toLowerCase(Locale.ROOT).trim();
                switch (act) {
                    case "snapshot": return snapshot("CallVars");
                    case "first_person": case "first": return perspective(true, "CallVars");
                    case "third_person": case "third": return perspective(false, "CallVars");
                    case "reset":
                        if (current != null && WorldCommands.needsApproval("reset", current.paid()) && !args.optBoolean("confirmed", false))
                            return "Not reset yet: on " + current.label() + " a reset is billed (" + (current == fal ? "the session keeps billing, or a new paid session if it ended" : "a new billed session") + "). Ask the user, then call again with confirmed=true.";
                        return reset("CallVars");
                    case "exit": case "stop": case "close":
                        exitWorld("CallVars");
                        a.runOnUiThread(screen::close);
                        return "Left the world and closed the World screen";
                    default: return statusText();
                }
            }
            default: return null;
        }
    }

    private String createTool(String prompt, String perspective, boolean confirmed, WorldAccess acc) {
        if (!acc.ready) return acc.status + ". " + acc.reason + ". The World screen shows this too; the Preview works now if "
                + "they switch Settings > World to Auto or Preview.";
        if (WorldCommands.needsApproval("create", acc.paid()) && !confirmed)
            return "Not built yet: " + paidTerms(acc) + " Tell the user, and if they say yes call again with confirmed=true.";
        String ps = perspective == null ? "" : perspective.toLowerCase(Locale.ROOT);
        if (ps.startsWith("third") || ps.startsWith("3")) { firstPerson = false; prefs.edit().putBoolean("world_first_person", false).apply(); }
        else if (ps.startsWith("first") || ps.startsWith("1")) { firstPerson = true; prefs.edit().putBoolean("world_first_person", true).apply(); }
        screen.refresh();
        if (acc.paid()) {
            createAsync(prompt, "CallVars");
            if (WorldAccess.FAL.equals(acc.provider))
                return "Abot World is starting on fal now (it can take a little while to get a runner; the World screen shows progress "
                        + "and the running cost). Tell the user, then use world_control status or world_see once it's ready. The session "
                        + "stops by itself at the cap in Settings > World.";
            return "Seed-World is building the world now (usually a short wait; the World screen shows progress). Tell the user, "
                    + "then use world_control status or world_see once it's ready. Sessions last up to 60 seconds.";
        }
        return create(prompt, "CallVars");
    }

    /** After a move or turn: optionally look (the frame needs a moment to change). */
    private String after(String r, JSONObject args) {
        if (!args.optBoolean("look_after", false) || !running()) {
            WorldProvider p = current;
            return p != null && !p.describe().isEmpty() && !p.paid() ? r + ". Now: " + p.describe() : r;
        }
        try { Thread.sleep(current != null && current.paid() ? 1500 : 200); } catch (InterruptedException ignored) { }
        return r + ". " + see("");
    }

    String statusText() {
        WorldAccess acc = access();
        WorldProvider p = current;
        StringBuilder sb = new StringBuilder();
        sb.append(acc.ready ? acc.status : acc.status + ": " + acc.reason).append('.');
        if (creating) sb.append(" Building a world now.");
        if (p != null && p.running()) {
            sb.append(" Running: ").append(p.label()).append(", ").append(firstPerson ? "first" : "third").append(" person.");
            if (!p.describe().isEmpty()) sb.append(' ').append(p.describe());
        } else if (!creating) sb.append(" No world running.");
        if (!lastRecording.isEmpty()) sb.append(" Last recording: ").append(lastRecording);
        if (!costLine.isEmpty() && p == fal) sb.append(" Cost: ").append(costLine).append('.');
        return sb.toString();
    }

    /** Added to his instructions every turn. Short unless a world is running. */
    String promptNote() {
        WorldAccess acc = access();
        StringBuilder sb = new StringBuilder(" WORLD MODE: you can step inside an interactive AI-generated world (World screen, ⋯ menu > "
                + "World). Tools world_open / world_create / world_move / world_look / world_change / world_guide / world_see / "
                + "world_control. Provider: " + (acc.ready ? acc.status : acc.status + " (" + acc.reason + ")") + ". "
                + "On a paid provider (Abot World on fal: about $0.075 a minute, capped; Seed-World), building a world or resetting it is billed: ask first, then confirmed=true. Moving, looking, "
                + "changing the scene and looking at it never need a yes. You are male (he/him) in the world too.");
        WorldProvider p = current;
        if (p != null && p.running()) {
            sb.append(" A world is running now (").append(p.label()).append(", ").append(firstPerson ? "first" : "third")
                    .append(" person, prompt: \u201C").append(WorldScene.Ui0.clip(lastPrompt, 120)).append("\u201D).");
            String d = p.describe();
            if (!d.isEmpty()) sb.append(" World state: ").append(WorldScene.Ui0.clip(d, 500));
            if (!lastSeen.isEmpty() && System.currentTimeMillis() - lastSeenAt < 5 * 60_000L)
                sb.append(" You last saw: ").append(WorldScene.Ui0.clip(lastSeen, 400));
            String snd = p.sound();
            if (!snd.isEmpty()) sb.append(" Sound: ").append(snd).append('.');
            List<String> ev;
            synchronized (log) { ev = new ArrayList<>(log.subList(Math.max(0, log.size() - 6), log.size())); }
            if (!ev.isEmpty()) sb.append(" Recent world events: ").append(String.join("; ", ev)).append('.');
            sb.append(" Words like walk / turn / look / make it ... now mean the world; use world_see before describing it.");
        }
        return sb.toString();
    }

    /** Spoken commands handled on the phone (fast, no AI needed). His reply, or null. */
    String intercept(String heard) {
        if (WorldCommands.opensWorld(heard)) {
            open();
            WorldAccess acc = access();
            return acc.ready ? "Here's the World. Tell me what kind of world to build, or describe it on screen."
                    : "Here's the World screen. " + acc.status + ", so the buttons are off for now; the reason is on screen.";
        }
        if (!running() || !screen.showing()) return null;
        WorldCommands.Spoken s = WorldCommands.spoken(heard);
        if (s == null) return null;
        switch (s.kind) {
            case "move": return move(s.a, Integer.parseInt(s.b), "voice") + ".";
            case "look": return look(Double.parseDouble(s.a), Double.parseDouble(s.b), "voice") + ".";
            case "perspective": return perspective("first".equals(s.a), "voice") + ".";
            case "snapshot": snapshot("button"); return "Saving a snapshot.";
            case "exit": exitWorld("voice"); a.runOnUiThread(screen::close); return "Leaving the world.";
            case "reset":
                if (current != null && current.paid()) return null;   // billed: let the AI ask first
                worker.execute(() -> reset("voice"));
                return "Resetting the world.";
            case "instruct": instruct(s.a, "voice"); return "Okay, " + s.a + ".";
            default: return null;
        }
    }

    // ---------- Settings > World ----------

    Runnable settingsSection(LinearLayout form) {
        Ui.header(form, "World (World mode)");
        Ui.note(form, "CallVars steps inside an interactive AI-generated world: walk, look around, change it with words, drag objects, "
                + "and he can do all of it himself and tell you what he sees. Preview works now, offline and free. Abot World (fal) is "
                + "Alibaba's live world model on fal.ai: a real-time video world you walk and look around in. It uses your fal key "
                + "(the same one, wherever you saved it in the app) and bills $0.00125 a second (about $0.075 a minute) while a "
                + "session is open; he asks before starting one, the World screen shows the running cost, and it stops by itself "
                + "at the cap below. Auto uses Abot World when a fal key is saved. Seed-World 1.0 "
                + "(ByteDance Doubao world model on Volcano Engine Ark) is invite-only: once your account manager grants access, paste "
                + "the Ark API key here and Auto switches to it. Seed-World bills each world build and each second of a session "
                + "(up to 60 s), so he asks first. The key is stored encrypted on this phone and only used to call Ark; the live "
                + "view gets a short-lived session token.");
        RadioGroup g = new RadioGroup(a);
        String[][] opts = {{WorldAccess.AUTO, "Auto (Abot World with a fal key, else Seed-World with its key, else Preview)"},
                {WorldAccess.PREVIEW, "Preview (offline)"}, {WorldAccess.SEED, "Seed-World only"}, {WorldAccess.FAL, "Abot World (fal) only"}};
        String cur = WorldAccess.normChoice(prefs.getString(PREF_PROVIDER, WorldAccess.AUTO));
        for (int i = 0; i < opts.length; i++) {
            RadioButton rb = new RadioButton(a);
            rb.setId(4800 + i);
            rb.setText(opts[i][1]);
            g.addView(rb);
            if (opts[i][0].equals(cur)) rb.setChecked(true);
        }
        form.addView(g);
        FalKey.Found fk = FalWorldProvider.found(a);
        EditText falKey = Ui.field(form, "fal API key (Abot World)", fk == null ? "" : fk.value, true);
        if (fk != null && !fk.inSlot) Ui.note(form, "Using the fal key already saved in the app (" + fk.where + "). Saving here keeps it encrypted as the fal key.");
        EditText cap = Ui.field(form, "Abot World session cap (minutes, 1-30)", String.valueOf(FalWorldProvider.capMinutes(prefs)), false);
        cap.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        EditText key = Ui.field(form, "Seed-World (Ark) API key", SecureStore.get(a).getString(SeedWorldProvider.KEY, ""), true);
        EditText base = Ui.field(form, "Seed-World base URL", prefs.getString(SeedWorldProvider.PREF_BASE, SeedWorldApi.DEFAULT_BASE_URL), false);
        EditText model = Ui.field(form, "Seed-World model id", prefs.getString(SeedWorldProvider.PREF_MODEL, SeedWorldApi.DEFAULT_MODEL), false);
        EditText sdk = Ui.field(form, "Seed-World Web SDK URL (ES module)", prefs.getString(SeedWorldProvider.PREF_SDK, SeedWorldApi.DEFAULT_SDK_URL), false);
        WorldAccess acc = access();
        TextView st = Ui.note(form, "Now: " + (acc.ready ? acc.status : acc.status + ". " + acc.reason));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "\uD83C\uDF0D Open World", 0xFF34C759, v -> open())));
        return () -> {
            int id = g.getCheckedRadioButtonId();
            String choice = id == 4801 ? WorldAccess.PREVIEW : id == 4802 ? WorldAccess.SEED : id == 4803 ? WorldAccess.FAL : WorldAccess.AUTO;
            String fv = falKey.getText().toString().trim();
            FalKey.Found was = FalWorldProvider.found(a);
            // A new or edited key, or one found elsewhere in the app, is kept encrypted in the fal slot when this is saved.
            if (!fv.isEmpty() && (was == null || !was.value.equals(fv) || !was.inSlot)) SecureStore.get(a).edit().putString(FalKey.SLOT, fv).apply();
            else if (fv.isEmpty() && was != null && was.inSlot) SecureStore.get(a).edit().remove(FalKey.SLOT).apply();
            falKeyChanged();
            prefs.edit().putInt(FalWorldProvider.PREF_CAP, WorldCost.parseCap(cap.getText().toString())).apply();
            SecureStore.get(a).edit().putString(SeedWorldProvider.KEY, key.getText().toString().trim()).apply();
            String b = base.getText().toString().trim();
            String m = model.getText().toString().trim();
            String s = sdk.getText().toString().trim();
            prefs.edit().putString(PREF_PROVIDER, choice)
                    .putString(SeedWorldProvider.PREF_BASE, b.isEmpty() ? SeedWorldApi.DEFAULT_BASE_URL : b)
                    .putString(SeedWorldProvider.PREF_MODEL, m.isEmpty() ? SeedWorldApi.DEFAULT_MODEL : m)
                    .putString(SeedWorldProvider.PREF_SDK, s.startsWith("https://") ? s : SeedWorldApi.DEFAULT_SDK_URL).apply();
            WorldAccess now = access();
            st.setText("Now: " + (now.ready ? now.status : now.status + ". " + now.reason));
            screen.refresh();
        };
    }

    void release() {
        WorldProvider p = current;
        current = null;
        if (p != null) p.exit();
        preview.exit();
        seed.exit();
        fal.release();
        WorldCommands.active = false;
        worker.shutdownNow();
    }
}
