package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.role.RoleManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * Version 3.7 in one place: Always listening (wake word), voice lock, telling any app something, and being the phone's
 * default digital assistant. Settings section, AI tools, and the spoken commands handled on the phone.
 */
final class Listening {
    static final int REQ_ASSISTANT = 7701;
    /** A call started by the wake word ends after this long with nobody talking, then he waits for the phrase again. */
    static final long WAKE_IDLE_MS = 30000;
    static final String PREF_STAY = "stay_in_call";

    /** 4.2: how long a wake-word call waits in silence before hanging up (0 = stays in the conversation until you say bye or tap End). */
    static long wakeIdle(android.content.Context c) {
        return c.getSharedPreferences("callvars", android.content.Context.MODE_PRIVATE).getBoolean(PREF_STAY, true) ? 0 : WAKE_IDLE_MS;
    }

    private final Activity a;
    private final Features.Host host;
    private final SharedPreferences prefs;
    private final AppConnector apps;

    Listening(Activity a, Features.Host host, AppConnector apps) {
        this.a = a;
        this.host = host;
        this.prefs = host.prefs();
        this.apps = apps;
    }

    // ---------- Settings ----------

    Runnable settingsSection(LinearLayout form) {
        Ui.header(form, "Always listening");
        Ui.note(form, "Say the wake phrase any time and he answers, like Alexa. Off until you turn it on (you'll see what it does "
                + "and agree first). Listening for the phrase happens on the phone with a free offline model (about 40 MB, downloaded "
                + "once); nothing leaves the phone until he wakes up. It runs as a microphone foreground service with a notification "
                + "(Mute and Stop) the whole time.");
        Ui.note(form, "Battery: keeping the microphone open uses some battery all day. Mute from the notification when you "
                + "don't need him, or turn this off.");
        Switch always = toggle(form, "Always listening", ListenService.enabled(a));
        EditText phrase = Ui.field(form, "Wake phrase", WakeWord.phrase(prefs), false);
        always.setOnCheckedChangeListener((b, on) -> {
            if (on == ListenService.enabled(a)) return;
            if (on) enableAlwaysListening(always, phrase.getText().toString().trim());
            else ListenService.disable(a);
        });

        // 4.2: always on, and hearing whispers.
        Switch stay = toggle(form, "Stay in the conversation (no hang-up after a quiet spell; say \u201Cbye\u201D or tap End)",
                prefs.getBoolean(PREF_STAY, true));
        stay.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(PREF_STAY, on).apply());
        Ui.note(form, "Samsung phones close background apps to save battery. To keep him listening all day, set battery "
                + "use for Call_Vars AI14 to Unrestricted.");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Keep him running in the background", 0xFF2D7FF9, v -> keepRunning())));

        Ui.header(form, "Whispers");
        Ui.note(form, "Whisper boost raises quiet speech up to 30 dB on the phone, filters rumble and keeps silence quiet, so "
                + "he can hear a whisper, including a whispered wake phrase. Whisper back makes him answer softly when you whisper.");
        Switch wb = toggle(form, "Whisper boost", Whisper.on(a));
        wb.setOnCheckedChangeListener((b, on) -> { Whisper.set(a, Whisper.PREF, on); ListenService.refresh(a); });
        Switch back = toggle(form, "Whisper back", Whisper.back(a));
        back.setOnCheckedChangeListener((b, on) -> Whisper.set(a, Whisper.PREF_BACK, on));

        Ui.header(form, "Voice lock");
        Ui.note(form, "Teach him your voice and he only answers you, even with a TV or other people talking. Say \u201Conly "
                + "listen to me\u201D or \u201Clisten to everyone\u201D to switch, and \u201Cadd a new voice\u201D for someone "
                + "else. Voice prints stay on this phone and are never in backups.");
        TextView who = Ui.note(form, "");
        Switch lock = toggle(form, "Only listen to me", VoiceLock.on(a));
        Runnable showWho = () -> {
            List<String> users = VoiceLock.users(a);
            who.setText(users.isEmpty() ? "No voices yet." : "Voices: " + String.join(", ", users) + ". Active: " + VoiceLock.active(a) + ".");
            if (lock.isChecked() != VoiceLock.on(a)) lock.setChecked(VoiceLock.on(a));
        };
        showWho.run();
        lock.setOnCheckedChangeListener((b, on) -> {
            if (on == VoiceLock.on(a)) return;
            if (on && VoiceLock.profile(a, VoiceLock.active(a)) == null) {
                lock.setChecked(false);
                teach("Me", () -> { VoiceLock.setOn(a, true); showWho.run(); ListenService.refresh(a); });
                return;
            }
            VoiceLock.setOn(a, on);
            ListenService.refresh(a);
        });
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Teach him my voice", 0xFF2D7FF9, v -> teach(VoiceLock.users(a).isEmpty() ? "Me" : VoiceLock.active(a), showWho)),
                Ui.pill(a, "Add a new voice", 0xFF34C759, v -> teach("", showWho))));
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Choose the active voice", 0xFF8E8E93, v -> chooseVoice(showWho))));
        TextView strict = Ui.note(form, "");
        SeekBar sens = new SeekBar(a);
        sens.setMax(100);
        sens.setProgress(VoiceLock.sensitivity(a));
        strict.setText("Voice match strictness: " + sens.getProgress() + " (higher ignores more voices that sound like yours)");
        sens.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) {
                strict.setText("Voice match strictness: " + v + " (higher ignores more voices that sound like yours)");
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) { VoiceLock.setSensitivity(a, s.getProgress()); }
        });
        form.addView(sens);

        Ui.header(form, "Apps and assistant");
        Ui.note(form, "Say \u201Ctell AIXCore ...\u201D or \u201Copen Yo Yo\u201D: he finds apps by name, close spellings "
                + "included, and asks before sending. Save a shortcut for any name he should map to a certain app. Make him "
                + "your phone's digital assistant so holding Home (or the assistant gesture) opens him.");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "App shortcuts", 0xFF2D7FF9, v -> apps.shortcutsDialog()),
                Ui.pill(a, isAssistant() ? "He's your assistant" : "Make him my assistant", 0xFF34C759, v -> requestAssistant())));

        return () -> {
            String p = phrase.getText().toString().trim();
            prefs.edit().putString("wake_phrase", p.isEmpty() ? WakeWord.DEFAULT : p).apply();
            ListenService.refresh(a);
        };
    }

    /** Opens Android's battery page for this app (no special permission needed). */
    private void keepRunning() {
        try {
            a.startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + a.getPackageName())));
            Toast.makeText(a, "Tap Battery, then Unrestricted", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            try { a.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); } catch (Exception ignored) { }
        }
    }

    /** 4.2: asks once whether to turn on Always listening (it never turns on by itself). */
    void offerOnce() {
        if (ListenService.enabled(a) || prefs.getBoolean("offered_always_42", false)) return;
        prefs.edit().putBoolean("offered_always_42", true).apply();
        new AlertDialog.Builder(a).setTitle("Always listening?")
                .setMessage("Say \u201C" + WakeWord.phrase(prefs) + "\u201D any time, even whispered, and he answers. "
                        + "A notification with Mute and Stop stays up while he listens. You can turn it off in Settings.")
                .setPositiveButton("Turn on", (d, w) -> {
                    Switch dummy = new Switch(a);
                    dummy.setChecked(true);
                    enableAlwaysListening(dummy, WakeWord.phrase(prefs));
                })
                .setNegativeButton("Not now", null).show();
    }

    private Switch toggle(LinearLayout form, String label, boolean on) {
        Switch s = new Switch(a);
        s.setText(label);
        s.setTextSize(15);
        s.setChecked(on);
        s.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
        form.addView(s);
        return s;
    }

    /**
     * 4.4.3 prominent disclosure (Google Play: microphone in the background / foreground service): shown every time before
     * Always listening (background) or the in-app wake phrase is turned on. Nothing starts unless the user taps I agree.
     */
    static void disclosure(Activity a, String phrase, boolean background, Runnable agree, Runnable decline) {
        String p = phrase == null || phrase.trim().isEmpty() ? WakeWord.DEFAULT : phrase.trim();
        String msg = (background
                ? "When Always listening is on, Call_Vars AI14 keeps your phone's microphone on in the background, even while you use "
                + "other apps or the screen is off, to listen for your wake phrase \u201C" + p + "\u201D.\n\n"
                : "While Call_Vars AI14 is open on screen, it keeps the microphone on to listen for your wake phrase \u201C" + p + "\u201D.\n\n")
                + "What is recorded and where it goes:\n"
                + "\u2022 Listening for the wake phrase happens on this phone with an offline speech model. That audio is not saved and "
                + "does not leave the phone.\n"
                + "\u2022 After you say the wake phrase, what you say next is sent to the AI service you chose in Settings (OpenAI or "
                + "Google Gemini, with your own key) so he can understand and answer, the same as a call.\n\n"
                + "How it runs: as a microphone foreground service. A notification stays on the whole time it listens, with Mute and "
                + "Stop buttons" + (background ? ". After a restart it only asks you to tap to resume." : ".") + "\n\n"
                + "How to stop: tap Stop in the notification, turn it off in Settings > " + (background ? "Always listening" : "Microphone and diagnostics")
                + ", or tell him \u201Cturn off always listening\u201D.\n\n"
                + "It uses some battery while it listens.";
        TextView t = new TextView(a);
        t.setText(msg);
        t.setTextSize(15);
        t.setTextColor(0xFF222222);
        t.setPadding(Ui.dp(a, 22), Ui.dp(a, 12), Ui.dp(a, 22), Ui.dp(a, 4));
        android.widget.ScrollView sv = new android.widget.ScrollView(a);
        sv.addView(t);
        new AlertDialog.Builder(a)
                .setTitle(background ? "Always listening uses the microphone in the background" : "Wake phrase uses the microphone")
                .setView(sv)
                .setCancelable(false)
                .setPositiveButton("I agree, turn on", (d, w) -> { if (agree != null) agree.run(); })
                .setNegativeButton("No thanks", (d, w) -> { if (decline != null) decline.run(); })
                .show();
    }

    /** Disclosure first (4.4.3), then microphone (required), notifications (optional), the model download, then the service. */
    private void enableAlwaysListening(Switch sw, String phrase) {
        disclosure(a, phrase, true, () -> grantAndStart(sw, phrase), () -> sw.setChecked(false));
    }

    private void grantAndStart(Switch sw, String phrase) {
        PermissionCenter.ensure(a, new String[]{Manifest.permission.RECORD_AUDIO}, () ->
                PermissionCenter.ensure(a, new String[]{"android.permission.POST_NOTIFICATIONS"},
                        () -> startListening(phrase), () -> startListening(phrase)), () -> {
            sw.setChecked(false);
            Toast.makeText(a, "Always listening needs the microphone", Toast.LENGTH_LONG).show();
        });
    }

    private void startListening(String phrase) {
        prefs.edit().putBoolean(ListenService.PREF, true)
                .putString("wake_phrase", phrase == null || phrase.isEmpty() ? WakeWord.DEFAULT : phrase).apply();
        if (VoskModels.haveSpeech(a)) { ListenService.start(a); return; }
        host.status("Getting the wake-word model ready...");
        new Thread(() -> {
            String err = VoskModels.ensure(a, false, host::status);
            a.runOnUiThread(() -> {
                if (err != null) host.status("Wake-word model didn't download (" + err + "); using Android's recognizer for now");
                else host.status("Always listening is on. Say \u201C" + WakeWord.phrase(prefs) + "\u201D");
                if (ListenService.enabled(a)) ListenService.start(a);
            });
        }, "wake-model").start();
    }

    private void teach(String name, Runnable done) {
        PermissionCenter.ensure(a, new String[]{Manifest.permission.RECORD_AUDIO},
                () -> VoiceLock.enroll(a, name, () -> { if (done != null) done.run(); ListenService.refresh(a); }),
                () -> Toast.makeText(a, "Teaching him your voice needs the microphone", Toast.LENGTH_LONG).show());
    }

    private void chooseVoice(Runnable after) {
        List<String> users = VoiceLock.users(a);
        if (users.isEmpty()) { Toast.makeText(a, "Teach him a voice first", Toast.LENGTH_SHORT).show(); return; }
        String[] items = users.toArray(new String[0]);
        new AlertDialog.Builder(a).setTitle("Who should he listen to?")
                .setItems(items, (d, w) -> { VoiceLock.setActive(a, items[w]); after.run(); ListenService.refresh(a); })
                .setNeutralButton("Remove a voice", (d, w) -> new AlertDialog.Builder(a).setTitle("Remove which voice?")
                        .setItems(items, (d2, w2) -> { VoiceLock.remove(a, items[w2]); after.run(); ListenService.refresh(a); }).show())
                .setNegativeButton("Cancel", null).show();
    }

    // ---------- Default digital assistant ----------

    boolean isAssistant() {
        if (Build.VERSION.SDK_INT < 29) return false;
        try {
            RoleManager rm = a.getSystemService(RoleManager.class);
            return rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT) && rm.isRoleHeld(RoleManager.ROLE_ASSISTANT);
        } catch (Exception e) {
            return false;
        }
    }

    /** Asks Android to make him the digital assistant (RoleManager), or opens the Default apps setting where it can't. */
    void requestAssistant() {
        a.runOnUiThread(() -> {
            if (isAssistant()) { Toast.makeText(a, "He's already your digital assistant", Toast.LENGTH_SHORT).show(); return; }
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    RoleManager rm = a.getSystemService(RoleManager.class);
                    if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
                        a.startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT), REQ_ASSISTANT);
                        return;
                    }
                } catch (Exception ignored) { }
            }
            openAssistantSettings();
        });
    }

    private void openAssistantSettings() {
        Toast.makeText(a, "Choose " + a.getApplicationInfo().loadLabel(a.getPackageManager()) + " under Digital assistant app", Toast.LENGTH_LONG).show();
        String[] actions = {Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS};
        for (String act : actions) {
            try {
                a.startActivity(new Intent(act));
                return;
            } catch (Exception ignored) { }
        }
    }

    boolean onResult(int request, int result, Intent data) {
        if (request != REQ_ASSISTANT) return false;
        if (!isAssistant()) openAssistantSettings();
        else Toast.makeText(a, "He's your digital assistant now. Hold Home to call him.", Toast.LENGTH_LONG).show();
        return true;
    }

    // ---------- Spoken commands, handled on the phone (work without an AI key) ----------

    private static final Pattern USE_VOICE = Pattern.compile(
            "^(?:switch|change) (?:the )?(?:voice|user) to (.+)$|^(?:use|switch to) (.+?)(?:'s| s)? voice$|^listen (?:only )?to (.+?) now$");

    /** Returns his reply when this was a voice-lock command, else null. */
    String intercept(String heard) {
        String h = heard == null ? "" : heard.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9' ]", " ").replaceAll("\\s+", " ").trim();
        if (h.isEmpty() || h.split(" ").length > 9) return null;
        h = h.replaceFirst("^(hey |ok |okay |please )+", "").replaceFirst(" please$", "");
        if (h.matches(".*\\blisten to (everyone|everybody|anyone|all voices)\\b.*")) return voiceLock("everyone", "");
        if (h.matches(".*\\b(only|just) listen to me\\b.*") || h.matches(".*\\blisten only to me\\b.*")) return voiceLock("only_me", "");
        if (h.matches(".*\\b(add|learn|teach you) (a )?(new|another) voice\\b.*")) return voiceLock("add_voice", "");
        Matcher m = USE_VOICE.matcher(h);
        if (m.find()) {
            String name = m.group(1) != null ? m.group(1) : m.group(2) != null ? m.group(2) : m.group(3);
            if (name != null && VoiceLock.findUser(a, name) != null) return voiceLock("use_voice", name);
        }
        return null;
    }

    private String voiceLock(String action, String name) {
        switch (action) {
            case "everyone":
                VoiceLock.setOn(a, false);
                ListenService.refresh(a);
                return "Okay, I'll listen to everyone.";
            case "only_me": {
                if (VoiceLock.profile(a, VoiceLock.active(a)) == null) {
                    a.runOnUiThread(() -> teach("Me", () -> { VoiceLock.setOn(a, true); ListenService.refresh(a); }));
                    return "I need to learn your voice first. Read the three sentences on the screen.";
                }
                VoiceLock.setOn(a, true);
                ListenService.refresh(a);
                return "Got it. I'll only listen to " + VoiceLock.active(a) + ".";
            }
            case "add_voice":
                a.runOnUiThread(() -> teach(name == null ? "" : name, null));
                return "Sure. Type the name on the screen, then read the three sentences.";
            case "use_voice": {
                String u = VoiceLock.findUser(a, name);
                if (u == null) return "I don't know a voice called " + name + " yet. Say add a new voice to teach me.";
                VoiceLock.setActive(a, u);
                ListenService.refresh(a);
                return "Okay, I'm listening for " + u + "'s voice now" + (VoiceLock.on(a) ? "." : ". Say only listen to me to lock it.");
            }
            default: {
                List<String> users = VoiceLock.users(a);
                return "Voice lock is " + (VoiceLock.on(a) ? "on" : "off") + ". "
                        + (users.isEmpty() ? "No voices learned yet." : "Voices: " + String.join(", ", users) + "; active: " + VoiceLock.active(a) + ".");
            }
        }
    }

    // ---------- AI tools ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("tell_app", "Tell an installed app something: hands it text (AIXCore, Yo Yo, WhatsApp, any app; close spellings and the "
                        + "user's saved shortcuts work). Uses the app's share or text action, or opens it with the text copied, ready to "
                        + "paste. Read the message back and get a yes first, then call with confirmed=true.",
                props("app", str("App name as the user said it, like AIXCore or Yo Yo"), "message", str("The exact text to give the app"),
                        "confirmed", bool("True only after the user said yes")), "app", "message", "confirmed"));
        t.put(fn("voice_lock", "Voice lock: only_me (answer only the enrolled voice), everyone, add_voice (teach a new voice on screen), "
                        + "use_voice (switch the active voice by name), or status.",
                props("action", str("only_me, everyone, add_voice, use_voice or status"), "name", str("Voice name for use_voice or add_voice")),
                "action"));
        t.put(fn("always_listening", "Always listening (wake phrase, like Alexa): status, mute, unmute, off, or on (opens Settings so the "
                        + "user turns it on and grants the microphone themselves).",
                props("action", str("status, mute, unmute, off or on")), "action"));
        t.put(fn("set_default_assistant", "Ask Android to make this app the phone's default digital assistant (so holding Home opens him). "
                        + "Ask first, then call with confirmed=true; Android shows its own confirmation.",
                props("confirmed", bool("True only after the user said yes")), "confirmed"));
    }

    /** Runs one of the 3.7 tools; null when the name isn't ours. */
    String run(String name, JSONObject args) {
        switch (name) {
            case "tell_app": return apps.tell(args.optString("app", ""), args.optString("message", ""), args.optBoolean("confirmed", false));
            case "voice_lock": return voiceLock(args.optString("action", "status"), args.optString("name", ""));
            case "always_listening": return alwaysListening(args.optString("action", "status"));
            case "set_default_assistant":
                if (!args.optBoolean("confirmed", false)) return "Not asked yet. Ask the user, then call again with confirmed=true.";
                if (isAssistant()) return "He's already the phone's digital assistant.";
                requestAssistant();
                return "Android is showing the choice; the user picks this app as the digital assistant.";
            default: return null;
        }
    }

    private String alwaysListening(String action) {
        String phrase = WakeWord.phrase(prefs);
        switch (action.toLowerCase(Locale.ROOT)) {
            case "mute": ListenService.muted = true; ListenService.refresh(a); return "Muted. The wake phrase is ignored until unmuted.";
            case "unmute": ListenService.muted = false; ListenService.refresh(a); return "Listening for " + phrase + " again.";
            case "off": ListenService.disable(a); return "Always listening is off.";
            case "on":
                if (ListenService.enabled(a)) return "Already on.";
                a.runOnUiThread(host::openSettings);
                return "Settings is open: the user turns on Always listening there (it asks for the microphone).";
            default:
                return ListenService.enabled(a) ? "Always listening is on" + (ListenService.muted ? " but muted" : "") + "; wake phrase: " + phrase + "."
                        : "Always listening is off. It can be turned on in Settings.";
        }
    }

    String promptNote() {
        StringBuilder sb = new StringBuilder(" You can also hand text to any app by name with tell_app (like AIXCore or Yo Yo; ask first), "
                + "switch voice lock with voice_lock, control always listening, and ask to become the phone's digital assistant. ");
        if (VoiceLock.ready(a, false) && VoiceLock.on(a)) sb.append("Voice lock is on: you only hear ").append(VoiceLock.active(a)).append(". ");
        return sb.toString();
    }
}
