package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.mediapipe.tasks.genai.llminference.LlmInference;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * 4.3 Offline mode. A small language model runs on the phone with MediaPipe LLM Inference (downloaded once over
 * Wi-Fi, or imported as a .task file), calls are written down offline with the Vosk speech model the wake word already
 * uses (or the phone's recognizer with "prefer offline"), and he speaks with the phone voice. Auto switches to it when
 * there's no internet. Anything that needs the web (email, GitHub, weather, search, pictures...) waits in a queue and
 * runs, with his telling the user, as soon as the phone is back online.
 */
final class Offline {
    static final String BLOCKED = "Offline mode is on, so I can't use the online AI for that right now. "
            + "I can still chat with the on-device brain, and web tasks wait until we're back online.";
    static final String AUTO = "auto", ALWAYS = "always", NEVER = "never";
    static final int REQ_IMPORT = 7431;

    /** Built-in model choices: label, URL, approximate size. Hugging Face pages checked 2026-12-05. */
    static final String[][] MODELS = {
            {"Qwen2.5 1.5B Instruct (8-bit, about 1.6 GB) \u2013 best answers, free, no account",
                    "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
                    "1.6 GB"},
            {"Qwen2.5 0.5B Instruct (8-bit, about 550 MB) \u2013 fastest, simpler answers, free, no account",
                    "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/Qwen2.5-0.5B-Instruct_multi-prefill-seq_q8_ekv1280.task",
                    "550 MB"},
            {"Gemma 3 1B (4-bit, about 555 MB) \u2013 needs a free Hugging Face token after you accept Google's Gemma license",
                    "https://huggingface.co/litert-community/Gemma3-1B-IT/resolve/main/gemma3-1b-it-int4.task",
                    "555 MB"},
    };

    private static final java.util.regex.Pattern WEB_TASK = java.util.regex.Pattern.compile(
            "\\b(e-?mails?|inbox|github|repos?|repository|pull requests?|commit|weather|forecast|rain|search|look (it )?up|google|"
            + "news|headlines|stocks?|price of|send|post|upload|tweet|draw|image|picture of|make (a|me) (song|video)|song|video|calendar|"
            + "schedule|remind|meeting|order|buy|website|web ?page|browse|browser|link|investigate|scam|background|online|internet|directions|traffic|scores?|camera|wyze|store|shopify)\\b");

    private final Activity a;
    private final Features.Host host;
    private final SharedPreferences prefs;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private LlmInference llm;
    private String llmPath;
    private ConnectivityManager.NetworkCallback netCallback;
    private volatile boolean flushing;
    private volatile long lastFlush;

    Offline(Activity a, Features.Host host) {
        this.a = a;
        this.host = host;
        this.prefs = host.prefs();
        watchNetwork();
        worker.execute(this::checkDownload);
    }

    // ---------- State ----------

    String mode() { return prefs.getString("offline_mode", AUTO); }

    File modelFile() {
        String p = prefs.getString("offline_model_path", "");
        return p.isEmpty() ? null : new File(p);
    }

    boolean modelReady() {
        File f = modelFile();
        return f != null && f.isFile() && f.length() > 1_000_000;
    }

    /** Whether the on-device brain answers right now. */
    boolean active() {
        String m = mode();
        if (NEVER.equals(m) || !modelReady()) return false;
        return ALWAYS.equals(m) || !online();
    }

    boolean canTranscribe() { return VoskModels.haveSpeech(a); }

    /** The phone has a working internet connection (Android has validated it). */
    boolean online() {
        try {
            ConnectivityManager cm = (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            return c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Exception e) {
            return true;   // can't tell: assume online so nothing gets stuck
        }
    }

    String describe() {
        String m = mode();
        StringBuilder sb = new StringBuilder("Offline mode: ")
                .append(AUTO.equals(m) ? "Auto (switches when there's no internet)" : ALWAYS.equals(m) ? "Always offline" : "Never");
        sb.append(". Internet: ").append(online() ? "connected" : "not connected");
        sb.append(". On-device model: ").append(modelReady() ? modelFile().getName() : "not installed");
        sb.append(". Offline speech for calls: ").append(canTranscribe() ? "ready (Vosk)" : "phone recognizer (prefer offline)");
        sb.append(". Using it right now: ").append(active() ? "yes" : "no");
        int q = queue().length();
        sb.append(". Waiting web tasks: ").append(q).append('.');
        return sb.toString();
    }

    // ---------- Network watch: back online -> run the queue ----------

    private void watchNetwork() {
        try {
            ConnectivityManager cm = (ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE);
            netCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) main.postDelayed(Offline.this::maybeFlush, 3000);
                }
                @Override public void onLost(Network network) {
                    main.postDelayed(() -> {
                        if (AUTO.equals(mode()) && modelReady() && !online()) host.status("No internet: switched to Offline mode");
                    }, 1500);
                }
            };
            cm.registerDefaultNetworkCallback(netCallback);
        } catch (Exception ignored) {
        }
    }

    void release() {
        try {
            if (netCallback != null)
                ((ConnectivityManager) a.getSystemService(Context.CONNECTIVITY_SERVICE)).unregisterNetworkCallback(netCallback);
        } catch (Exception ignored) {
        }
        worker.execute(() -> {
            synchronized (Offline.this) {
                if (llm != null) try { llm.close(); } catch (Exception ignored) { }
                llm = null;
            }
        });
        worker.shutdown();
    }

    // ---------- The on-device brain ----------

    private synchronized LlmInference engine() throws Exception {
        File f = modelFile();
        if (f == null || !f.isFile()) throw new Exception("No on-device model is installed. Open Offline mode in Settings to download one over Wi-Fi.");
        if (llm != null && f.getAbsolutePath().equals(llmPath)) return llm;
        if (llm != null) try { llm.close(); } catch (Exception ignored) { }
        llm = null;
        LlmInference.LlmInferenceOptions o = LlmInference.LlmInferenceOptions.builder()
                .setModelPath(f.getAbsolutePath())
                .setMaxTokens(1280)
                .setMaxTopK(40)
                .build();
        llm = LlmInference.createFromOptions(a, o);
        llmPath = f.getAbsolutePath();
        return llm;
    }

    private String template() {
        File f = modelFile();
        String n = f == null ? "" : f.getName().toLowerCase(Locale.ROOT);
        return n.contains("gemma") ? "gemma" : "chatml";
    }

    /** Builds the prompt in the model's own chat format. past = {role, text}, oldest first. */
    String prompt(String system, List<String[]> past, String user) {
        String sys = "You are " + prefs.getString("name", AppVoice.DEFAULT_NAME) + ", a friendly voice assistant running fully offline on the "
                + "user's phone, with no internet. Answer in one to three short spoken sentences, plain words, no lists or markdown. "
                + "If something needs the internet or an account (email, GitHub, weather, search, news, pictures), say it's saved "
                + "for when you're back online. Never make up facts you aren't sure of; say you're not sure.";
        if (system != null && !system.isEmpty()) {
            String persona = system.length() > 500 ? system.substring(0, 500) : system;
            sys += " About you and the user: " + persona;
        }
        StringBuilder p = new StringBuilder();
        boolean gemma = "gemma".equals(template());
        if (gemma) p.append("<start_of_turn>user\n").append(sys).append("<end_of_turn>\n<start_of_turn>model\nOkay.<end_of_turn>\n");
        else p.append("<|im_start|>system\n").append(sys).append("<|im_end|>\n");
        int start = Math.max(0, past.size() - 6);
        for (int i = start; i < past.size(); i++) {
            String role = past.get(i)[0];
            String t = past.get(i)[1];
            if (t.length() > 400) t = t.substring(0, 400);
            if (gemma) p.append("<start_of_turn>").append("user".equals(role) ? "user" : "model").append('\n').append(t).append("<end_of_turn>\n");
            else p.append("<|im_start|>").append("user".equals(role) ? "user" : "assistant").append('\n').append(t).append("<|im_end|>\n");
        }
        if (gemma) p.append("<start_of_turn>user\n").append(user).append("<end_of_turn>\n<start_of_turn>model\n");
        else p.append("<|im_start|>user\n").append(user).append("<|im_end|>\n<|im_start|>assistant\n");
        return p.toString();
    }

    private static String clean(String s) {
        if (s == null) return "";
        return s.replace("<end_of_turn>", "").replace("<|im_end|>", "").replace("<|endoftext|>", "")
                .replaceAll("[*#`]", "").trim();
    }

    /** One offline turn. Web tasks go in the queue; everything else goes to the on-device model. */
    String ask(String system, List<String[]> past, String user, int images, java.util.function.Consumer<String> onText) throws Exception {
        String low = user.toLowerCase(Locale.ROOT);
        if (WEB_TASK.matcher(low).find()) {
            enqueue(user);
            String r = "I'm offline right now, so I saved that and I'll do it as soon as we're back online. I'll tell you when it's done.";
            if (onText != null) onText.accept(r);
            return r;
        }
        String note = images > 0 ? " (The user shared " + images + " picture(s), but you can't see pictures offline; say so.)" : "";
        String prompt = prompt(system, past, user + note);
        LlmInference e = engine();
        StringBuilder sb = new StringBuilder();
        String full;
        if (onText != null) {
            com.google.common.util.concurrent.ListenableFuture<String> f = e.generateResponseAsync(prompt, (partial, done) -> {
                if (partial != null && !partial.isEmpty()) {
                    sb.append(partial);
                    String c = partial.replace("<end_of_turn>", "").replace("<|im_end|>", "").replace("<|endoftext|>", "");
                    if (!c.isEmpty()) onText.accept(c.replaceAll("[*#`]", ""));
                }
            });
            String r = f.get(180, TimeUnit.SECONDS);
            full = clean(sb.length() > 0 ? sb.toString() : r);
        } else {
            full = clean(e.generateResponse(prompt));
        }
        return full.isEmpty() ? "Sorry, I couldn't think of an answer offline." : full;
    }

    /** Writes down a call turn offline with the Vosk speech model (16 kHz mono WAV from AiClient.wav). */
    String transcribe(byte[] wav) throws Exception {
        org.vosk.Model m = VoskModels.speech(a);
        if (m == null) throw new Exception("Offline speech needs the free speech model. Open Offline mode in Settings and tap Get offline speech.");
        // 4.4.2: read the real WAV header (rate, channels, where the data starts) instead of assuming 44 bytes of 16 kHz mono.
        short[] pcm = SttAudio.pcm16kOf(wav);
        if (pcm == null) throw new Exception("Offline speech needs 16-bit PCM audio");
        org.vosk.Recognizer r = new org.vosk.Recognizer(m, (float) SttAudio.RATE);
        try {
            int chunk = SttAudio.RATE / 4;
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < pcm.length; i += chunk) {
                int len = Math.min(chunk, pcm.length - i);
                short[] part = java.util.Arrays.copyOfRange(pcm, i, i + len);
                if (r.acceptWaveForm(part, len)) append(text, r.getResult());
            }
            append(text, r.getFinalResult());
            return text.toString().trim();
        } finally {
            try { r.close(); } catch (Exception ignored) { }
        }
    }

    private static void append(StringBuilder sb, String json) {
        try {
            String t = new JSONObject(json).optString("text", "").trim();
            if (!t.isEmpty()) sb.append(sb.length() > 0 ? " " : "").append(t);
        } catch (Exception ignored) {
        }
    }

    // ---------- Queue of web tasks ----------

    JSONArray queue() {
        try { return new JSONArray(prefs.getString("offline_queue", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    private synchronized void saveQueue(JSONArray q) { prefs.edit().putString("offline_queue", q.toString()).apply(); }

    synchronized void enqueue(String text) {
        try {
            JSONArray q = queue();
            q.put(new JSONObject().put("text", text).put("at", System.currentTimeMillis()));
            saveQueue(q);
        } catch (Exception ignored) {
        }
        host.status("Saved for when you're back online");
    }

    String queueText() {
        JSONArray q = queue();
        if (q.length() == 0) return "No web tasks are waiting.";
        StringBuilder sb = new StringBuilder();
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("EEE h:mm a", Locale.US);
        for (int i = 0; i < q.length(); i++) {
            JSONObject o = q.optJSONObject(i);
            if (o == null) continue;
            sb.append(i + 1).append(". ").append(o.optString("text")).append(" (asked ")
                    .append(f.format(new java.util.Date(o.optLong("at")))).append(")\n");
        }
        return sb.toString().trim();
    }

    void clearQueue() { saveQueue(new JSONArray()); }

    /** Back online: run what waited, unless Always offline is on or there's no online AI key. */
    void maybeFlush() {
        if (flushing || ALWAYS.equals(mode()) || queue().length() == 0 || !online()) return;
        if (System.currentTimeMillis() - lastFlush < 20000) return;
        AiClient ai = host.ai();
        if (ai == null || !ai.onlineConfigured()) return;
        flush();
    }

    /** Runs each waiting task through the online AI and tells the user what happened. */
    void flush() {
        if (flushing) return;
        flushing = true;
        lastFlush = System.currentTimeMillis();
        new Thread(() -> {
            try {
                JSONArray q = queue();
                if (q.length() == 0) return;
                host.announce("We're back online. I'm doing the " + (q.length() == 1 ? "task" : q.length() + " tasks")
                        + " you asked for while we were offline.", false);
                JSONArray left = new JSONArray();
                java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("h:mm a", Locale.US);
                for (int i = 0; i < q.length(); i++) {
                    JSONObject o = q.optJSONObject(i);
                    if (o == null) continue;
                    String when = f.format(new java.util.Date(o.optLong("at")));
                    try {
                        String r = host.ai().ask("While we were offline (at " + when + ") I asked you: \"" + o.optString("text") + "\". "
                                + "We're back online, so do it now. Anything that needs my yes first (sending email, adding calendar "
                                + "events, GitHub changes, purchases, posting, controlling machines) must NOT be done yet: say exactly "
                                + "what you would do and ask me. Start your answer with what the task was.");
                        host.announce(r, false);
                        Thread.sleep(1500);
                    } catch (Exception e) {
                        left.put(o);
                    }
                }
                synchronized (Offline.this) {
                    // Keep anything that failed, plus anything queued while this ran.
                    JSONArray now = queue();
                    JSONArray keep = new JSONArray();
                    for (int i = 0; i < left.length(); i++) keep.put(left.opt(i));
                    for (int i = q.length(); i < now.length(); i++) keep.put(now.opt(i));
                    saveQueue(keep);
                }
            } finally {
                flushing = false;
            }
        }, "offline-flush").start();
    }

    // ---------- Model download / import ----------

    private DownloadManager dm() { return (DownloadManager) a.getSystemService(Context.DOWNLOAD_SERVICE); }

    /** Starts a Wi-Fi-only download of a .task model into the app's own storage. */
    String download(String url, String hfToken) {
        try {
            if (url == null || !url.trim().startsWith("https://")) return "Use an https:// link to a .task model file.";
            url = url.trim();
            File dir = a.getExternalFilesDir("models");
            if (dir == null) return "The phone's storage isn't available.";
            dir.mkdirs();
            String name = Uri.parse(url).getLastPathSegment();
            if (name == null || !name.endsWith(".task")) name = "model-" + System.currentTimeMillis() + ".task";
            File dest = new File(dir, name);
            if (dest.exists()) dest.delete();
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url))
                    .setTitle("Call_Vars offline brain")
                    .setDescription(name)
                    .setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI)
                    .setAllowedOverMetered(false)
                    .setAllowedOverRoaming(false)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalFilesDir(a, "models", name);
            if (hfToken != null && !hfToken.trim().isEmpty() && url.contains("huggingface.co"))
                r.addRequestHeader("Authorization", "Bearer " + hfToken.trim());
            long id = dm().enqueue(r);
            prefs.edit().putLong("offline_dl_id", id).putString("offline_dl_path", dest.getAbsolutePath()).apply();
            return "Downloading " + name + " over Wi-Fi only. It keeps going in the background; the notification shows progress.";
        } catch (Exception e) {
            return "Couldn't start the download: " + e.getMessage();
        }
    }

    /** Checks the running download; installs the model when it finished. Returns a status line. */
    String checkDownload() {
        long id = prefs.getLong("offline_dl_id", -1);
        if (id < 0) return "";
        try (Cursor c = dm().query(new DownloadManager.Query().setFilterById(id))) {
            if (c == null || !c.moveToFirst()) { prefs.edit().remove("offline_dl_id").apply(); return ""; }
            int status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
            long done = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR));
            long total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES));
            int reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON));
            String mb = (done / 1_000_000) + (total > 0 ? " of " + (total / 1_000_000) : "") + " MB";
            switch (status) {
                case DownloadManager.STATUS_SUCCESSFUL: {
                    String path = prefs.getString("offline_dl_path", "");
                    File f = new File(path);
                    prefs.edit().remove("offline_dl_id").apply();
                    if (f.isFile() && f.length() > 1_000_000) {
                        prefs.edit().putString("offline_model_path", path).apply();
                        return "Downloaded and installed: " + f.getName();
                    }
                    return "The download finished but the file is missing or too small. If it was a Gemma model, check the Hugging Face token and that you accepted the license.";
                }
                case DownloadManager.STATUS_FAILED:
                    prefs.edit().remove("offline_dl_id").apply();
                    return "The download failed (" + (reason == 401 || reason == 403 ? "the site wants a login: use a Hugging Face token, or import the file" : "reason " + reason) + ").";
                case DownloadManager.STATUS_PAUSED:
                    return "Paused (" + mb + "). It continues on Wi-Fi.";
                case DownloadManager.STATUS_PENDING:
                    return "Waiting for Wi-Fi to start the download.";
                default:
                    return "Downloading: " + mb + (total > 0 ? " (" + (done * 100 / total) + "%)" : "");
            }
        } catch (Exception e) {
            return "";
        }
    }

    void pickFile() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        a.startActivityForResult(i, REQ_IMPORT);
    }

    boolean onResult(int request, int result, Intent data) {
        if (request != REQ_IMPORT) return false;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        Uri uri = data.getData();
        host.status("Importing the model...");
        new Thread(() -> {
            try {
                File dir = a.getExternalFilesDir("models");
                if (dir == null) dir = new File(a.getFilesDir(), "models");
                dir.mkdirs();
                String name = "imported-" + System.currentTimeMillis() + ".task";
                String last = uri.getLastPathSegment();
                if (last != null && last.toLowerCase(Locale.ROOT).contains("gemma")) name = "imported-gemma-" + System.currentTimeMillis() + ".task";
                File out = new File(dir, name);
                long n = 0;
                try (InputStream in = a.getContentResolver().openInputStream(uri); OutputStream o = new FileOutputStream(out)) {
                    if (in == null) throw new Exception("Couldn't open the file");
                    byte[] buf = new byte[1 << 20];
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        o.write(buf, 0, r);
                        n += r;
                        if ((n >> 20) % 100 == 0) host.status("Importing the model: " + (n >> 20) + " MB");
                    }
                }
                if (n < 1_000_000) { out.delete(); host.status("That file is too small to be a model."); return; }
                prefs.edit().putString("offline_model_path", out.getAbsolutePath()).apply();
                host.status("Offline model imported (" + (n >> 20) + " MB)");
            } catch (Exception e) {
                host.status("Import failed: " + e.getMessage());
            }
        }, "model-import").start();
        return true;
    }

    // ---------- Page ----------

    void page() {
        Dialog[] dlg = new Dialog[1];
        LinearLayout form = Ui.page(a, "Offline mode", dlg);
        TextView state = Ui.note(form, describe());
        Ui.header(form, "When to use it");
        String m = mode();
        android.widget.RadioGroup rg = new android.widget.RadioGroup(a);
        String[][] modes = {{AUTO, "Auto: switch when there's no internet"}, {ALWAYS, "Always offline (private; web tasks wait)"}, {NEVER, "Never"}};
        for (int i = 0; i < modes.length; i++) {
            android.widget.RadioButton rb = new android.widget.RadioButton(a);
            rb.setId(1000 + i);
            rb.setText(modes[i][1]);
            rb.setChecked(modes[i][0].equals(m));
            rg.addView(rb);
        }
        rg.setOnCheckedChangeListener((g, id) -> {
            int i = id - 1000;
            if (i >= 0 && i < modes.length) prefs.edit().putString("offline_mode", modes[i][0]).apply();
            state.setText(describe());
            if (i >= 0 && i < modes.length && !ALWAYS.equals(modes[i][0])) maybeFlush();
        });
        form.addView(rg);

        Ui.header(form, "On-device brain (one-time download)");
        Ui.note(form, "Runs on the phone with Google's MediaPipe. Small models are much simpler than the online AI: fine for chat, "
                + "quick facts and help, weaker at hard questions, and they can't see pictures or use tools. A 1-2 GB download "
                + "over Wi-Fi, stored in the app. Answers can take a few seconds on older phones.");
        android.widget.Spinner pick = new android.widget.Spinner(a);
        java.util.List<String> labels = new java.util.ArrayList<>();
        for (String[] mm : MODELS) labels.add(mm[0]);
        labels.add("A link I paste below");
        pick.setAdapter(new android.widget.ArrayAdapter<>(a, android.R.layout.simple_spinner_dropdown_item, labels));
        form.addView(pick);
        EditText url = Ui.field(form, "Model link (.task file, https)", prefs.getString("offline_custom_url", ""), false);
        EditText token = Ui.field(form, "Hugging Face token (only for gated models like Gemma)", SecureStore.get(a).getString("hf_token", ""), true);
        TextView dl = Ui.note(form, checkDownload());
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Download over Wi-Fi", 0xFF2D7FF9, v -> {
                    int i = pick.getSelectedItemPosition();
                    String u = i < MODELS.length ? MODELS[i][1] : url.getText().toString().trim();
                    prefs.edit().putString("offline_custom_url", url.getText().toString().trim()).apply();
                    SecureStore.get(a).edit().putString("hf_token", token.getText().toString().trim()).apply();
                    String size = i < MODELS.length ? MODELS[i][2] : "the file";
                    new AlertDialog.Builder(a).setTitle("Download " + size + "?")
                            .setMessage("It downloads only on Wi-Fi (never on mobile data), in the background, into this app's storage.")
                            .setPositiveButton("Download", (d, w) -> dl.setText(download(u, token.getText().toString())))
                            .setNegativeButton("Cancel", null).show();
                }),
                Ui.pill(a, "Import .task file", 0xFF8E8E93, v -> pickFile())));
        Ui.note(form, "If a model needs a login to download, sign in on huggingface.co in your browser, download the .task file "
                + "to the phone, then tap Import .task file.");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Check download", 0xFF8E8E93, v -> { dl.setText(checkDownload()); state.setText(describe()); }),
                Ui.pill(a, "Test brain", 0xFF34C759, v -> test(dl)),
                Ui.pill(a, "Delete model", 0xFFFF3B30, v -> new AlertDialog.Builder(a).setMessage("Delete the on-device model?")
                        .setPositiveButton("Delete", (d, w) -> {
                            File f = modelFile();
                            worker.execute(() -> {
                                synchronized (Offline.this) { if (llm != null) try { llm.close(); } catch (Exception ignored) { } llm = null; }
                                if (f != null) f.delete();
                            });
                            prefs.edit().remove("offline_model_path").apply();
                            state.setText(describe());
                        }).setNegativeButton("Keep", null).show())));

        Ui.header(form, "Offline speech for calls");
        Ui.note(form, VoskModels.haveSpeech(a)
                ? "Ready: calls are written down on the phone with the free Vosk speech model (English)."
                : "Get the free Vosk speech model (about 40 MB, English) so calls work offline with full back-and-forth. Without it, "
                  + "offline calls take turns using the phone's own recognizer, which works offline only if your phone has offline speech installed.");
        TextView vs = Ui.note(form, "");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Get offline speech", 0xFF2D7FF9, v -> new Thread(() -> {
            String err = VoskModels.ensure(a, false, t -> a.runOnUiThread(() -> vs.setText(t)));
            a.runOnUiThread(() -> { vs.setText(err == null ? "Offline speech is ready." : "Couldn't download: " + err); state.setText(describe()); });
        }).start())));

        Ui.header(form, "Waiting web tasks");
        TextView q = Ui.note(form, queueText());
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Run them now", 0xFF34C759, v -> {
                    if (!online()) { q.setText("Still offline. They'll run when the internet is back.\n\n" + queueText()); return; }
                    if (!host.ai().onlineConfigured()) { q.setText("Add an AI key in Settings first."); return; }
                    flush();
                    q.setText("Running them now; he'll tell you how each one went.");
                }),
                Ui.pill(a, "Clear", 0xFFFF3B30, v -> { clearQueue(); q.setText(queueText()); })));

        // Keep the download line fresh while the page is open.
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (dlg[0] == null || !dlg[0].isShowing()) return;
            String s = checkDownload();
            if (!s.isEmpty()) dl.setText(s);
            state.setText(describe());
            main.postDelayed(tick[0], 3000);
        };
        main.postDelayed(tick[0], 3000);
    }

    private void test(TextView out) {
        if (!modelReady()) { out.setText("No model installed yet."); return; }
        out.setText("Loading the model and thinking (the first time can take a while)...");
        worker.execute(() -> {
            long t0 = System.currentTimeMillis();
            String r;
            try {
                r = clean(engine().generateResponse(prompt("", new java.util.ArrayList<>(), "Say hello and tell me one fun fact, in two sentences.")));
                r = "\u201C" + r + "\u201D\n(" + ((System.currentTimeMillis() - t0) / 100) / 10.0 + " s, on the phone)";
            } catch (Throwable e) {
                r = "The model didn't load: " + e.getMessage() + ". Try the other model, or a .task file made for MediaPipe LLM Inference.";
            }
            String s = r;
            a.runOnUiThread(() -> out.setText(s));
        });
    }

    // ---------- AI tool ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("offline_mode", "Offline mode (on-device brain, offline speech, web tasks queued until back online). Actions: status, "
                        + "set (mode auto, always or never), queue (list waiting web tasks), run_queue (run them now if online), clear_queue, "
                        + "open (the Offline mode page).",
                props("action", str("status, set, queue, run_queue, clear_queue or open"), "mode", str("For set: auto, always or never")),
                "action"));
    }

    String run(String name, JSONObject args) {
        if (!"offline_mode".equals(name)) return null;
        String act = args.optString("action", "status").toLowerCase(Locale.ROOT);
        switch (act) {
            case "set": {
                String m = args.optString("mode", AUTO).toLowerCase(Locale.ROOT);
                if (!m.equals(AUTO) && !m.equals(ALWAYS) && !m.equals(NEVER)) return "Mode must be auto, always or never.";
                prefs.edit().putString("offline_mode", m).apply();
                return "Offline mode set to " + m + ". " + (modelReady() ? "" : "No on-device model is installed yet; offer to open the Offline mode page to download one on Wi-Fi.");
            }
            case "queue": return queueText();
            case "run_queue":
                if (!online()) return "Still offline; the tasks will run automatically when the internet is back.";
                flush();
                return "Running the waiting tasks now; results will be spoken as each finishes.";
            case "clear_queue": clearQueue(); return "Cleared the waiting web tasks.";
            case "open": a.runOnUiThread(this::page); return "Opened the Offline mode page.";
            default: return describe();
        }
    }

    String promptNote() {
        int q = queue().length();
        return " Offline mode exists (offline_mode tool): an on-device model answers when there's no internet (Auto) or always, "
                + "and web tasks asked offline wait in a queue and run when the phone is back online."
                + (q > 0 ? " " + q + " web task(s) are waiting from offline time." : "");
    }
}
