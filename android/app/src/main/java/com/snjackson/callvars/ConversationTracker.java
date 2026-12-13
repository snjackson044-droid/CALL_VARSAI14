package com.snjackson.callvars;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 4.4 Conversation tracker ("sit in" mode). He listens to an in-person or speakerphone conversation (with a visible
 * Listening indicator and a consent reminder), writes it down in chunks, keeps running notes (topics, claims, decisions,
 * action items, open questions), and checks factual claims against the web with sources. He stays quiet and posts to the
 * notes panel unless he calls on him ("Call Vars, what do you think?") or turns on Speak up, in which case he chimes in
 * only with a high-confidence, sourced correction or point. Each session is saved to History with a summary at the end.
 *
 * Works with OpenAI or Gemini (transcription through the same path calls use) and with Offline mode's speech model for the
 * transcript (fact-checks then wait for the internet).
 */
final class ConversationTracker {
    private static final int RATE = 16000;

    private final Activity a;
    private final Features.Host host;
    private final WebTools web;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running, speakUp;
    private Thread thread;
    private long started;
    private final StringBuilder transcript = new StringBuilder();
    private final List<String> checks = new ArrayList<>();   // fact-check results, each with sources
    private JSONObject notes = new JSONObject();
    private int chunksSinceNotes;
    private volatile boolean analyzing;
    private long lastChimeAt;
    private final java.util.concurrent.ExecutorService work = java.util.concurrent.Executors.newSingleThreadExecutor();

    private Dialog dlg;
    private TextView live, notesView, transcriptView;

    ConversationTracker(Activity a, Features.Host host, WebTools web) { this.a = a; this.host = host; this.web = web; }

    boolean running() { return running; }

    private void toast(String s) { a.runOnUiThread(() -> Toast.makeText(a, s, Toast.LENGTH_LONG).show()); }

    private String herName() { return host.prefs().getString("name", AppVoice.DEFAULT_NAME); }

    // ---------- start / stop ----------

    /** Shows the consent reminder; starts only after he confirms. */
    void start() {
        if (running) { page(); return; }
        if (!host.ai().canTranscribe()) {
            new AlertDialog.Builder(a).setTitle("Conversation tracker").setMessage("He needs an AI key (OpenAI or Gemini) or Offline mode's speech model to write down what's said.")
                    .setPositiveButton("OK", null).show();
            return;
        }
        // 4.4.3: a one-time consent notice before the first use (recording other people's voices), then the per-session reminder.
        android.content.SharedPreferences sp = a.getSharedPreferences("callvars", android.content.Context.MODE_PRIVATE);
        if (!sp.getBoolean("tracker_notice_ok", false)) {
            new AlertDialog.Builder(a).setTitle("Before you use the Conversation tracker")
                    .setMessage("The Conversation tracker records the voices of everyone near your phone, not just yours, for as long as it "
                            + "runs.\n\n\u2022 What happens to the audio: it is sent in short chunks to the AI service you chose (OpenAI or "
                            + "Google Gemini, or Offline mode's on-phone model) to write it down. The transcript and notes are saved on this "
                            + "phone in History; the audio itself is not kept.\n\u2022 You must tell everyone in the conversation and get their "
                            + "consent before you start. In many places recording people without their consent is illegal.\n\u2022 Never use it "
                            + "to secretly record anyone.\n\u2022 A \"Listening\" banner and a notification with Stop stay on the whole time.\n\n"
                            + "Do you agree to only use it with everyone's consent?")
                    .setCancelable(false)
                    .setPositiveButton("I agree", (d, w) -> { sp.edit().putBoolean("tracker_notice_ok", true).apply(); start(); })
                    .setNegativeButton("Cancel", null).show();
            return;
        }
        new AlertDialog.Builder(a).setTitle("Sit in on a conversation?")
                .setMessage("He'll listen through the microphone, write down what's said, keep notes and fact-check claims. A \"Listening\" "
                        + "banner and notification stay on the whole time.\n\nPlease tell everyone in the conversation and get their OK first. "
                        + "Recording laws differ by state and country, and many require everyone's consent.\n\nShe stays quiet unless you say "
                        + "\"" + herName() + ", what do you think?\" (or \"Call Vars, ...\"), or you turn on Speak up.")
                .setPositiveButton("Everyone agreed, start", (d, w) -> PermissionCenter.ensure(a,
                        new String[]{"android.permission.RECORD_AUDIO", "android.permission.POST_NOTIFICATIONS"}, this::begin,
                        () -> toast("The tracker needs the microphone.")))
                .setNegativeButton("Cancel", null).show();
    }

    /** True while a tracker session runs (Live Studio won't go live at the same time; both need the microphone). */
    static volatile boolean active;

    private void begin() {
        if (running) return;
        if (StudioService.running && !active) { toast("Live Studio is using the microphone. End the stream first."); return; }
        active = true;
        if (host.callRunning()) host.stopCall();   // one microphone user at a time
        ListenService.hold(a, "tracker", true);   // pause the wake word; "Call Vars, ..." is heard by the tracker itself
        running = true;
        started = System.currentTimeMillis();
        synchronized (transcript) { transcript.setLength(0); }
        checks.clear();
        notes = new JSONObject();
        StudioService.start(a, "Listening (conversation tracker)", "Tap Stop to end and save notes", false);
        StudioService.onStop = () -> a.runOnUiThread(this::stop);
        host.banner("tracker", "\uD83D\uDD34 Listening: conversation tracker", this::stop);
        thread = new Thread(this::loop, "tracker-mic");
        thread.start();
        page();
    }

    void stop() {
        if (!running) return;
        running = false;
        active = false;
        if (thread != null) { thread.interrupt(); thread = null; }
        ListenService.hold(a, "tracker", false);
        host.banner("tracker", null, null);
        StudioService.onStop = null;
        StudioService.stop(a);
        setLive("Stopped. Writing the summary\u2026");
        work.execute(this::finish);
    }

    // ---------- microphone: chunks cut at pauses ----------

    @SuppressLint("MissingPermission")
    private void loop() {
        AudioRecord rec = MicDoctor.callActive ? null : MicDoctor.open(MediaRecorder.AudioSource.VOICE_RECOGNITION);   // 4.4.1
        if (rec == null && !MicDoctor.callActive) {
            setLive("Microphone unavailable (another app may be using it)");
            a.runOnUiThread(this::stop);
            return;
        }
        short[] frame = new short[RATE / 50];   // 20 ms
        short[] chunk = new short[RATE * 32];
        int len = 0, quietMs = 0, voicedMs = 0;
        try {
            while (running) {
                // 4.4.1: a call owns the mic: let go of ours until it ends, then take it back.
                if (MicDoctor.callActive) {
                    if (rec != null) { MicDoctor.close(rec); rec = null; MicDoctor.log("Tracker paused its mic for a call"); setLive("Paused while you're on a call"); }
                    try { Thread.sleep(250); } catch (InterruptedException ie) { break; }
                    continue;
                }
                if (rec == null) {
                    rec = MicDoctor.open(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION);
                    if (rec == null) { try { Thread.sleep(500); } catch (InterruptedException ie) { break; } continue; }
                }
                int n = MicDoctor.read(rec, frame, 0, frame.length);   // 4.4.2: always 16 kHz mono
                if (n <= 0) continue;
                // While he's talking (called on / speak up), don't transcribe his own voice.
                if (host.herSpeaking()) { quietMs = 0; continue; }
                float lvl = StudioAudio.level(frame, n);
                boolean voiced = lvl > 0.04f;
                if (voiced) { voicedMs += 20; quietMs = 0; } else quietMs += 20;
                if (len + n <= chunk.length) { System.arraycopy(frame, 0, chunk, len, n); len += n; }
                long ms = len * 1000L / RATE;
                boolean cut = (ms >= 12000 && quietMs >= 600) || ms >= 30000;
                if (cut) {
                    if (voicedMs >= 800) {
                        short[] pcm = new short[len];
                        System.arraycopy(chunk, 0, pcm, 0, len);
                        work.execute(() -> transcribe(pcm));
                    }
                    len = 0; voicedMs = 0;
                }
                if (ms % 1000 < 20) setLive(String.format(Locale.US, "\uD83D\uDD34 Listening \u00B7 %s \u00B7 %s", elapsed(), meter(lvl)));
            }
            if (len > RATE && voicedMs >= 800) {
                short[] pcm = new short[len];
                System.arraycopy(chunk, 0, pcm, 0, len);
                work.execute(() -> transcribe(pcm));
            }
        } finally {
            MicDoctor.close(rec);
        }
    }

    private String elapsed() {
        long s = (System.currentTimeMillis() - started) / 1000;
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
    }

    private static String meter(float l) {
        int n = Math.round(Math.min(1f, l * 3) * 10);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 10; i++) b.append(i < n ? '\u2588' : '\u2591');
        return b.toString();
    }

    // ---------- transcribe, notes, fact-checks ----------

    private void transcribe(short[] pcm) {
        String text;
        try { text = host.ai().transcribe(SttAudio.wav(SttAudio.prepare(pcm).pcm, SttAudio.RATE, 1)).trim(); }   // 4.4.2: level-fixed
        catch (Exception e) { setLive("Couldn't transcribe a chunk: " + e.getMessage()); return; }
        if (text.isEmpty() || Phantom.isPhantom(text, pcm)) return;
        String stamp = elapsed();
        synchronized (transcript) { transcript.append("[").append(stamp).append("] ").append(text).append("\n"); }
        a.runOnUiThread(this::render);
        if (calledOn(text)) { respond(text, true); return; }
        chunksSinceNotes++;
        if (chunksSinceNotes >= 2 || text.length() > 600) { chunksSinceNotes = 0; analyze(); }
    }

    private boolean calledOn(String text) {
        String l = text.toLowerCase(Locale.ROOT);
        String n = herName().toLowerCase(Locale.ROOT);
        boolean named = l.contains("call vars") || l.contains("callvars") || l.contains("call var") || l.matches(".*\\b" + java.util.regex.Pattern.quote(n) + "\\b.*");
        return named && l.matches(".*\\b(what do you think|what's your take|whats your take|your opinion|is that (true|right|correct)|fact.?check|can you check|weigh in|thoughts|chime in|help us|settle this|who's right|whos right)\\b.*");
    }

    private String recent(int chars) {
        synchronized (transcript) {
            int s = Math.max(0, transcript.length() - chars);
            return transcript.substring(s);
        }
    }

    private static final String NOTES_SYS = "You keep running notes for a live conversation that the user asked you to sit in on. "
            + "Given the notes so far and the newest transcript, return ONLY JSON: {\"topics\":[...],\"claims\":[{\"claim\":\"...\","
            + "\"who\":\"speaker if clear, else ''\",\"checkable\":true|false}],\"decisions\":[...],\"action_items\":[{\"task\":\"...\","
            + "\"owner\":\"...\",\"due\":\"...\"}],\"open_questions\":[...],\"to_check\":[\"up to 2 NEW specific factual claims worth "
            + "verifying on the web (numbers, dates, laws, prices, history, science); [] if none\"]}. Merge with the existing notes "
            + "(keep earlier items, update them, no duplicates). Short phrases. Never record passwords, card numbers or other secrets; "
            + "don't guess speakers' identities.";

    private void analyze() {
        if (analyzing || !host.ai().onlineConfigured()) return;
        analyzing = true;
        try {
            String raw = host.ai().complete(NOTES_SYS, "Notes so far:\n" + notes.toString() + "\n\nNewest transcript:\n" + recent(6000));
            JSONObject j = LiveStudio.parseJson(raw);
            if (j.length() > 0) { JSONArray tc = j.optJSONArray("to_check"); j.remove("to_check"); notes = j; a.runOnUiThread(this::render); if (tc != null) for (int i = 0; i < tc.length() && i < 2; i++) factCheck(tc.optString(i)); }
        } catch (Exception e) {
            setLive("Notes paused: " + e.getMessage());
        } finally {
            analyzing = false;
        }
    }

    private final java.util.Set<String> checked = new java.util.HashSet<>();

    /** Looks a claim up on the web, reads the best sources, and records a sourced verdict. Speaks only if allowed and sure. */
    private void factCheck(String claim) {
        if (claim == null || claim.trim().length() < 8 || !checked.add(claim.trim().toLowerCase(Locale.ROOT))) return;
        try {
            List<WebTools.Result> rs = web.search(claim, 5);
            StringBuilder ev = new StringBuilder();
            int read = 0;
            for (WebTools.Result r : rs) {
                ev.append("SOURCE: ").append(r.url).append("\nTitle: ").append(r.title).append("\nSnippet: ").append(r.snippet).append("\n");
                if (read < 2) {
                    try { ev.append("Page text: ").append(Ui.clip(web.read(r.url, 3500).text, 3500)).append("\n"); read++; } catch (Exception ignored) { }
                }
                ev.append("\n");
            }
            String raw = host.ai().complete("You fact-check one claim from a conversation using ONLY the sources given. Return ONLY JSON: "
                    + "{\"verdict\":\"true|false|misleading|unclear\",\"confidence\":0-100,\"correction\":\"one or two plain sentences: what the "
                    + "sources say\",\"sources\":[\"the URLs you relied on\"]}. If the sources don't settle it, verdict unclear and confidence "
                    + "under 50. Never invent a URL.", "Claim: " + claim + "\n\n" + Ui.clip(ev.toString(), 14000));
            JSONObject j = LiveStudio.parseJson(raw);
            String verdict = j.optString("verdict", "unclear");
            int conf = j.optInt("confidence", 0);
            JSONArray src = j.optJSONArray("sources");
            StringBuilder line = new StringBuilder("\u2022 \"" + claim + "\": " + verdict.toUpperCase(Locale.ROOT) + " (" + conf + "%) " + j.optString("correction", ""));
            List<String> urls = new ArrayList<>();
            if (src != null) for (int i = 0; i < src.length() && i < 3; i++) { String u = src.optString(i); if (u.startsWith("http")) { urls.add(u); line.append("\n   ").append(u); } }
            synchronized (checks) { checks.add(line.toString()); }
            a.runOnUiThread(this::render);
            boolean wrong = verdict.equals("false") || verdict.equals("misleading");
            if (speakUp && wrong && conf >= 80 && !urls.isEmpty() && System.currentTimeMillis() - lastChimeAt > 90000) {
                lastChimeAt = System.currentTimeMillis();
                String host0 = "";
                try { host0 = new java.net.URL(urls.get(0)).getHost().replaceFirst("^www\\.", ""); } catch (Exception ignored) { }
                String say = "Quick note: " + j.optString("correction", "") + (host0.isEmpty() ? "" : " That's according to " + host0 + ".");
                a.runOnUiThread(() -> host.announce(ChatLinks.speakable(say), false));
            }
        } catch (Exception e) {
            synchronized (checks) { checks.add("\u2022 \"" + claim + "\": couldn't check (" + e.getMessage() + ")"); }
        }
    }

    /** He called on him: a short, well-founded answer out loud, with a source when he used one. */
    private void respond(String question, boolean aloud) {
        try {
            String raw = host.ai().complete("You are " + herName() + ", sitting in on a conversation the user asked you to listen to. You were just "
                    + "called on. Using the transcript, notes and fact-checks, give a brief, well-founded answer (2 to 4 spoken sentences). If "
                    + "a claim needs checking and no fact-check covers it, say what you'd need to check instead of guessing. Name the source "
                    + "website when you use a fact-check. No lists, no URLs, no medical/legal/financial promises. Be fair to everyone in the "
                    + "room.", "Notes: " + notes + "\n\nFact-checks:\n" + String.join("\n", snapshotChecks()) + "\n\nRecent transcript:\n"
                    + recent(5000) + "\n\nWhat they asked you: " + question);
            String say = ChatLinks.speakable(raw).trim();
            if (say.isEmpty()) return;
            synchronized (transcript) { transcript.append("[").append(elapsed()).append("] ").append(herName()).append(": ").append(say).append("\n"); }
            a.runOnUiThread(() -> { render(); if (aloud) host.announce(say, false); });
        } catch (Exception e) {
            setLive("Couldn't answer: " + e.getMessage());
        }
    }

    private List<String> snapshotChecks() { synchronized (checks) { return new ArrayList<>(checks); } }

    /** End of session: summary, saved to History (and the chat). */
    private void finish() {
        String text;
        synchronized (transcript) { text = transcript.toString(); }
        if (text.trim().isEmpty()) { setLive("Nothing was transcribed, so nothing was saved."); return; }
        String summary = "";
        try {
            if (host.ai().onlineConfigured()) {
                analyze();
                summary = host.ai().complete("Summarize this conversation the user asked you to sit in on. Plain text with short headed sections: "
                        + "Summary (3-5 sentences), Decisions, Action items (owner, due), Open questions, Fact-checks (verdict + source link). "
                        + "Only what was actually said; never invent sources.", "Notes: " + notes + "\n\nFact-checks:\n"
                        + String.join("\n", snapshotChecks()) + "\n\nTranscript:\n" + Ui.clip(text, 30000));
            }
        } catch (Exception e) {
            summary = "(Summary failed: " + e.getMessage() + ")";
        }
        String title = "Conversation notes " + new SimpleDateFormat("MMM d, h:mm a", Locale.US).format(new Date(started));
        String body = (summary.isEmpty() ? "" : summary + "\n\n") + "NOTES\n" + notesText() + "\n\nFACT-CHECKS\n"
                + (checks.isEmpty() ? "(none)" : String.join("\n", snapshotChecks())) + "\n\nTRANSCRIPT\n" + text;
        try { HistoryDb.get(a).session("tracker", title, body, "conversation,notes"); } catch (Exception ignored) { }
        String sum = summary;
        setLive("Saved to History as \"" + title + "\".");
        a.runOnUiThread(() -> {
            if (notesView != null) notesView.setText((sum.isEmpty() ? "" : sum + "\n\n") + notesText());
            Toast.makeText(a, "Conversation notes saved to History", Toast.LENGTH_LONG).show();
        });
    }

    private String notesText() {
        StringBuilder sb = new StringBuilder();
        section(sb, "Topics", notes.optJSONArray("topics"), null);
        section(sb, "Claims", notes.optJSONArray("claims"), "claim");
        section(sb, "Decisions", notes.optJSONArray("decisions"), null);
        section(sb, "Action items", notes.optJSONArray("action_items"), "task");
        section(sb, "Open questions", notes.optJSONArray("open_questions"), null);
        return sb.length() == 0 ? "(Notes appear after a minute or so of talking.)" : sb.toString().trim();
    }

    private static void section(StringBuilder sb, String title, JSONArray arr, String key) {
        if (arr == null || arr.length() == 0) return;
        sb.append(title.toUpperCase(Locale.ROOT)).append("\n");
        for (int i = 0; i < arr.length(); i++) {
            Object o = arr.opt(i);
            if (o instanceof JSONObject) {
                JSONObject j = (JSONObject) o;
                sb.append("\u2022 ").append(j.optString(key, j.toString()));
                if (!j.optString("who").isEmpty()) sb.append(" (").append(j.optString("who")).append(")");
                if (!j.optString("owner").isEmpty()) sb.append(" \u2014 ").append(j.optString("owner"));
                if (!j.optString("due").isEmpty()) sb.append(", due ").append(j.optString("due"));
                sb.append("\n");
            } else sb.append("\u2022 ").append(String.valueOf(o)).append("\n");
        }
        sb.append("\n");
    }

    // ---------- panel ----------

    private void setLive(String s) { a.runOnUiThread(() -> { if (live != null) live.setText(s); }); }

    void page() {
        if (dlg != null && dlg.isShowing()) return;
        Dialog[] out = new Dialog[1];
        LinearLayout form = Ui.page(a, "Conversation tracker", out);
        dlg = out[0];
        live = Ui.label(a, running ? "\uD83D\uDD34 Listening" : "Not listening", 15, 0xFFFF3B30);
        live.setPadding(0, Ui.dp(a, 12), 0, Ui.dp(a, 4));
        form.addView(live);
        Ui.note(form, "Reminder: everyone in the conversation should know he's listening and agree. Recording laws differ by state.");
        Switch su = new Switch(a);
        su.setText("Speak up (he chimes in only with a high-confidence, sourced correction)");
        su.setChecked(speakUp);
        su.setOnCheckedChangeListener((b, on) -> speakUp = on);
        form.addView(su);
        Button stopBtn = Ui.pill(a, running ? "Stop & summarize" : "Start listening", running ? 0xFFFF3B30 : 0xFF34C759, null);
        stopBtn.setOnClickListener(v -> { if (running) { stop(); stopBtn.setText("Stopped"); } else { if (dlg != null) dlg.dismiss(); start(); } });
        form.addView(Ui.buttonRow(a, stopBtn, Ui.pill(a, "Ask him now", 0xFF2D7FF9, v -> work.execute(() -> respond("What do you think so far?", true)))));
        Ui.header(form, "Notes");
        notesView = Ui.label(a, notesText(), 14, 0xFF222222);
        notesView.setTextIsSelectable(true);
        form.addView(notesView);
        Ui.header(form, "Fact-checks (with sources)");
        TextView fc = Ui.label(a, "", 13, 0xFF222222);
        fc.setTextIsSelectable(true);
        fc.setTag("checks");
        form.addView(fc);
        Ui.header(form, "Transcript");
        transcriptView = Ui.label(a, "", 13, 0xFF444444);
        transcriptView.setTextIsSelectable(true);
        form.addView(transcriptView);
        dlg.setOnDismissListener(x -> { dlg = null; live = null; notesView = null; transcriptView = null; checksView = null; });
        checksView = fc;
        render();
    }

    private TextView checksView;

    private void render() {
        if (notesView != null && running) notesView.setText(notesText());
        if (checksView != null) { List<String> c = snapshotChecks(); checksView.setText(c.isEmpty() ? "(Checkable claims get looked up on the web here.)" : String.join("\n\n", c)); }
        if (transcriptView != null) transcriptView.setText(recent(8000));
    }

    // ---------- tools, prompt, voice ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("conversation_tracker", "Sit in on an in-person or speakerphone conversation: transcribe it, keep notes, fact-check claims with "
                        + "sources. action start (the user confirms on screen after a consent reminder), stop (summary saved to History), "
                        + "notes (read the current notes and fact-checks), or speak_up (value true/false).",
                props("action", str("start, stop, notes or speak_up"), "value", bool("For speak_up")), "action"));
    }

    String run(String name, JSONObject in) {
        if (!"conversation_tracker".equals(name)) return null;
        switch (in.optString("action", "notes")) {
            case "start": a.runOnUiThread(this::start); return "The phone shows a consent reminder; he starts listening when the user confirms.";
            case "stop": a.runOnUiThread(this::stop); return "Stopped; the summary is being saved to History.";
            case "speak_up": speakUp = in.optBoolean("value", true); return speakUp ? "Speak up is on." : "Speak up is off; notes only.";
            default: return running ? Ui.clip("NOTES\n" + notesText() + "\n\nFACT-CHECKS\n" + String.join("\n", snapshotChecks()), 8000) : "The tracker isn't running.";
        }
    }

    String promptNote() {
        return " Conversation tracker (4.4): with conversation_tracker you can sit in on an in-person or speakerphone conversation "
                + "(consent reminder first; recording laws differ by state), keep notes and fact-check claims with sources."
                + (running ? " IT IS RUNNING NOW: stay quiet unless called on." : "");
    }

    String intercept(String h) {
        if (h.matches(".*\\b(start|begin|turn on)\\b.*\\b(sit in|sit-in|conversation tracker|tracking (the|this) conversation|taking notes)\\b.*")
                || h.matches(".*\\bsit in (on|with) (this|our|the) (conversation|meeting|call)\\b.*")) {
            a.runOnUiThread(this::start);
            return "Okay. Make sure everyone's okay with me listening, then confirm on the screen.";
        }
        if (running && h.matches(".*\\b(stop|end)\\b.*\\b(sit in|sitting in|tracker|listening|taking notes)\\b.*")) {
            a.runOnUiThread(this::stop);
            return "Stopping. I'll save the notes and a summary to History.";
        }
        return null;
    }

    void release() {
        if (running) { running = false; active = false; ListenService.hold(a, "tracker", false); host.banner("tracker", null, null); StudioService.stop(a); }
        work.shutdown();
    }
}
