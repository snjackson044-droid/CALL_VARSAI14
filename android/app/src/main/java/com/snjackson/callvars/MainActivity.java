package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** A FaceTime-style call with the AI: its face full screen, you in the corner, captions, and controls. */
public class MainActivity extends Activity implements LiveConversation.Ui, LiveConversation.Avatar, Tools.CodeSink, Features.Host {
    private static final int PICK_PHOTO = 1, PERMS = 2, CLIP_LISTEN = 3, CLIP_TALK = 4,
            ADD_IMAGE = 5, ADD_VIDEO = 6, ADD_AUDIO = 7, ADD_FILE = 8, PERMS_SETTINGS = 9;

    private SharedPreferences prefs;
    private FaceView photoFace;
    private FaceVideoView videoFace;
    private AvatarView mainFace;   // 4.4.21: the live animated face is the main full-screen face
    private SimliFace simliFace;   // 4.4.25: the Realistic (Simli) face, over the layered face when it's live
    private boolean mainLive = true;
    private FaceScreen faceScreen;   // 4.4.18
    private boolean useVideo;
    private SelfView self;
    private TextView nameLabel, status, caption, youSaid;
    // 4.4.1: live mic meter and what he heard, so a demo can see him hearing him.
    private android.widget.ProgressBar micMeter;
    private TextView micText, heardLine, sttLine;
    private LinearLayout micRow;
    private LinearLayout typeRow;
    private FrameLayout codePanel;
    private TextView codeText, codeTitle;
    private Button callButton;
    private final AiClient ai = new AiClient();
    private Tools tools;
    private Brain brain;
    private int callStartIndex;
    private boolean resumed;
    private final ListenService.WakeListener wakeHook = this::onWake;
    private final java.util.concurrent.ExecutorService learner = java.util.concurrent.Executors.newSingleThreadExecutor();
    private LiveConversation live;
    private EditText input;
    private android.webkit.WebView jsView;
    private FrameLayout previewPanel;
    private android.webkit.WebView previewView;
    private Runnable refreshPermissions;
    private final StringBuilder transcript = new StringBuilder();
    private Features features;
    private Button speedButton;
    private LinearLayout banners;
    private final java.util.Map<String, View> bannerViews = new java.util.HashMap<>();

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.BLACK);
        prefs = getSharedPreferences("callvars", MODE_PRIVATE);
        AppVoice.migrate(this);   // 4.4.8: CallVars is a man: no saved female voice, and the old "Emma" default becomes "CallVars"

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        photoFace = new FaceView(this);
        root.addView(photoFace, new FrameLayout.LayoutParams(-1, -1));
        videoFace = new FaceVideoView(this);
        root.addView(videoFace, new FrameLayout.LayoutParams(-1, -1));
        // 4.4.21: the main face is the live animated face (Real by default, the look picked in Face), full screen.
        mainFace = new AvatarView(this);
        mainFace.setContentDescription("His animated face");
        root.addView(mainFace, new FrameLayout.LayoutParams(-1, -1));

        // Top bar: name and status.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setPadding(dp(18), dp(14), dp(18), dp(24));
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xB0000000, 0x00000000}));
        nameLabel = text(22, true);
        status = text(14, false);
        status.setAlpha(0.85f);
        top.addView(nameLabel);
        top.addView(status);
        root.addView(top, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        // You, in the corner.
        self = new SelfView(this);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(dp(104), dp(150), Gravity.TOP | Gravity.END);
        sp.setMargins(0, dp(84), dp(14), 0);
        root.addView(self, sp);
        self.setElevation(dp(6));

        // ⋯ : screen sharing, game coach, hazard watch, VR, TV, Bluetooth, help.
        Button more = pill("⋯", 0x55FFFFFF);
        more.setTextSize(18);
        more.setOnClickListener(v -> features.moreMenu());
        FrameLayout.LayoutParams mp = new FrameLayout.LayoutParams(dp(56), dp(40), Gravity.TOP | Gravity.END);
        mp.setMargins(0, dp(22), dp(14), 0);
        root.addView(more, mp);

        // 3.9 Response speed: quick controls on the call screen.
        ResponseSpeed.load(prefs);
        AgentLevels.load(prefs);
        speedButton = pill("\u26A1 " + ResponseSpeed.label(), 0x55FFFFFF);
        speedButton.setTextSize(13);
        speedButton.setOnClickListener(v -> ResponseSpeed.quickDialog(this, prefs, this::speedChanged));
        FrameLayout.LayoutParams spl = new FrameLayout.LayoutParams(-2, dp(40), Gravity.TOP | Gravity.END);
        spl.setMargins(0, dp(22), dp(78), 0);
        root.addView(speedButton, spl);

        // Red bars for anything running (screen sharing, hazard watch, game coach, TV), each with Stop.
        banners = new LinearLayout(this);
        banners.setOrientation(LinearLayout.VERTICAL);
        FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        bp.setMargins(dp(12), dp(244), dp(12), 0);
        root.addView(banners, bp);
        banners.setElevation(dp(8));

        // Bottom: captions, typing row, controls.
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setGravity(Gravity.CENTER_HORIZONTAL);
        bottom.setPadding(dp(16), dp(40), dp(16), dp(18));
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xCC000000, 0x00000000}));

        // 4.4.1: mic level meter + Mic test button, and a "Heard: ..." line.
        micRow = new LinearLayout(this);
        micRow.setGravity(Gravity.CENTER_VERTICAL);
        micMeter = new android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        micMeter.setMax(100);
        micMeter.setVisibility(View.GONE);
        micRow.addView(micMeter, new LinearLayout.LayoutParams(0, dp(14), 1f));
        micText = text(12, false);
        micText.setAlpha(0.85f);
        micText.setPadding(dp(8), 0, dp(8), 0);
        micRow.addView(micText);
        Button micTest = pill("\uD83C\uDFA4 Mic test", 0x55FFFFFF);
        micTest.setTextSize(12);
        micTest.setOnClickListener(v -> MicTest.show(this, ai, live));
        micRow.addView(micTest, new LinearLayout.LayoutParams(-2, dp(34)));
        // 4.4.2: plays the exact audio the recognizer got for the last turn.
        Button playHeard = pill("\u25B6 Heard", 0x55FFFFFF);
        playHeard.setTextSize(12);
        playHeard.setOnClickListener(v -> MicTest.playLast(this, live, null));
        micRow.addView(playHeard, new LinearLayout.LayoutParams(-2, dp(34)));
        bottom.addView(micRow, new LinearLayout.LayoutParams(-1, -2));
        heardLine = text(14, false);
        heardLine.setGravity(Gravity.CENTER);
        heardLine.setTextColor(0xFFB9F6CA);
        heardLine.setPadding(0, dp(4), 0, 0);
        heardLine.setVisibility(View.GONE);
        bottom.addView(heardLine);
        // 4.4.2: recognizer, audio rate / length / peak, and any error for the last turn.
        sttLine = text(11, false);
        sttLine.setGravity(Gravity.CENTER);
        sttLine.setAlpha(0.7f);
        sttLine.setVisibility(View.GONE);
        sttLine.setOnClickListener(v -> MicTest.copyDiagnostics(this));
        bottom.addView(sttLine);

        youSaid = text(14, false);
        youSaid.setGravity(Gravity.CENTER);
        youSaid.setAlpha(0.8f);
        bottom.addView(youSaid);

        caption = text(25, true);
        caption.setGravity(Gravity.CENTER);
        caption.setAllCaps(true);
        caption.setShadowLayer(dp(4), 0, dp(1), Color.BLACK);
        caption.setPadding(0, dp(6), 0, dp(14));
        // 4.4.3: long-press the live caption to report what he said (Google Play AI-content policy).
        caption.setOnLongClickListener(v -> { reportCaption(); return true; });
        caption.setContentDescription("Live caption. Long-press to report this AI reply.");
        bottom.addView(caption);

        typeRow = new LinearLayout(this);
        typeRow.setVisibility(View.GONE);
        input = new EditText(this);
        input.setHint("Message " + prefs.getString("name", AppVoice.DEFAULT_NAME));
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0x99FFFFFF);
        input.setSingleLine(true);
        typeRow.addView(input, new LinearLayout.LayoutParams(0, -2, 1f));
        Button send = pill("Send", 0xFF2D7FF9);
        send.setOnClickListener(v -> {
            String t = input.getText().toString().trim();
            if (t.isEmpty()) return;
            input.setText("");
            live.typed(t);
        });
        typeRow.addView(send);
        bottom.addView(typeRow, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        controls.setPadding(0, dp(8), 0, 0);
        controls.addView(round("Chat", 0x55FFFFFF, v -> showChat()));
        controls.addView(round("+", 0x55FFFFFF, v -> addMenu()));
        controls.addView(round("Face", 0x55FFFFFF, v -> faceMenu()));
        callButton = round("Call", 0xFF34C759, v -> toggle());
        controls.addView(callButton);
        controls.addView(round("Brain", 0x55FFFFFF, v -> brainDialog()));
        controls.addView(round("Set", 0x55FFFFFF, v -> settings()));
        bottom.addView(controls);
        root.addView(bottom, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        // Code panel, shown when the AI writes code.
        codePanel = new FrameLayout(this);
        codePanel.setVisibility(View.GONE);
        codePanel.setBackgroundColor(0xF0101418);
        LinearLayout cp = new LinearLayout(this);
        cp.setOrientation(LinearLayout.VERTICAL);
        cp.setPadding(dp(14), dp(14), dp(14), dp(14));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        codeTitle = text(16, true);
        head.addView(codeTitle, new LinearLayout.LayoutParams(0, -2, 1f));
        Button copy = pill("Copy", 0xFF2D7FF9);
        copy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("code", codeText.getText()));
            status("Code copied");
        });
        head.addView(copy);
        Button close = pill("Close", 0xFF555555);
        close.setOnClickListener(v -> codePanel.setVisibility(View.GONE));
        head.addView(close);
        cp.addView(head);
        codeText = new TextView(this);
        codeText.setTypeface(Typeface.MONOSPACE);
        codeText.setTextColor(0xFFE6EDF3);
        codeText.setTextSize(12);
        codeText.setTextIsSelectable(true);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.addView(codeText);
        ScrollView vs = new ScrollView(this);
        vs.addView(hs);
        cp.addView(vs, new LinearLayout.LayoutParams(-1, 0, 1f));
        codePanel.addView(cp);
        FrameLayout.LayoutParams cpp = new FrameLayout.LayoutParams(-1, -1);
        cpp.setMargins(dp(10), dp(80), dp(10), dp(200));
        root.addView(codePanel, cpp);

        previewPanel = new FrameLayout(this);
        previewPanel.setVisibility(View.GONE);
        previewPanel.setBackgroundColor(Color.WHITE);
        previewView = new android.webkit.WebView(this);
        previewView.getSettings().setJavaScriptEnabled(true);
        previewView.getSettings().setAllowFileAccess(true);
        previewPanel.addView(previewView, new FrameLayout.LayoutParams(-1, -1));
        Button closePreview = pill("Close", 0xCC000000);
        closePreview.setOnClickListener(v -> previewPanel.setVisibility(View.GONE));
        FrameLayout.LayoutParams cpl = new FrameLayout.LayoutParams(-2, dp(40), Gravity.TOP | Gravity.END);
        cpl.setMargins(0, dp(10), dp(10), 0);
        previewPanel.addView(closePreview, cpl);
        root.addView(previewPanel, new FrameLayout.LayoutParams(-1, -1));

        // 4.4.18: the animated Face screen and the small face bubble during a conversation.
        faceScreen = FaceScreen.attach(this, root, new FaceScreen.Host() {
            @Override public void toggleCall() { toggle(); }
            @Override public boolean inCall() { return live != null && live.isRunning(); }
            @Override public String caption() { return captionNow(); }
            @Override public String name() { return prefs.getString("name", AppVoice.DEFAULT_NAME); }
        });
        // 4.4.25: the Realistic (Simli) face sits just above the layered main face; falls back to it with a short status line.
        simliFace = new SimliFace(this, prefs, line -> status(line));
        faceScreen.setSimli(simliFace, root, root.indexOfChild(mainFace) + 1);

        setContentView(Ui.safe(root));

        tools = new Tools(this, prefs, this);
        brain = new Brain(this);
        tools.brain = brain;
        features = new Features(this, this);
        HistoryDb.get(this).migrate(this, brain);
        tools.features = features;
        ai.offline = features.offline;   // 4.3 Offline mode
        ai.tools = tools;
        ai.brain = brain;
        ai.notice = name -> status(toolStatus(name));
        loadSettings();
        loadFace();
        newConversation();
        applyAudioSettings();
        root.postDelayed(() -> { if (!isFinishing()) features.listening.offerOnce(); }, 2500);   // 4.2
        status("Tap Call to start");
        learnGitHub(false);
        features.onStart();
        // 4.4.9: after an update he says what's new (once, in chat; not spoken) from the bundled changelog.
        root.postDelayed(() -> {
            if (isFinishing()) return;
            String up = SelfKnowledge.upgradeNoticeOnce(this, prefs);
            if (up != null) { caption(prefs.getString("name", AppVoice.DEFAULT_NAME), up); ai.noteAssistant(up); }
        }, 1500);
        // 3.7: the wake word starts a conversation here; launches from the assistant gesture or a notification.
        ListenService.wakeListener = wakeHook;
        if (ListenService.enabled(this)) ListenService.start(this);
        if (saved == null) handleLaunch(getIntent());
        // 4.4.1: keep the key backup current, and offer Restore my keys when the key store is empty.
        KeyVault.init(this);
        if (saved == null) root.postDelayed(() -> { if (!isFinishing()) KeyVault.offerRestoreAtStart(this, this::recreate); }, 1200);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLaunch(intent);
    }

    /** Wake word, "Tap to talk", "Tap to resume listening", or the phone's assistant gesture (ACTION_ASSIST / VOICE_COMMAND). */
    private void handleLaunch(Intent i) {
        if (i == null || live == null) return;
        // 4.4.22: an email notification (or the chat's email_inboxes tool) opens Settings > Email.
        if (i.getBooleanExtra(EmailScreen.EXTRA_OPEN, false)) {
            i.removeExtra(EmailScreen.EXTRA_OPEN);
            getWindow().getDecorView().post(() -> { if (!isFinishing()) EmailScreen.open(this); });
            return;
        }
        String act = i.getAction();
        // 3.9: "Share to Call_Vars" (photos and videos, for example from the AIXcore glasses app), forwarded by ShareActivity.
        if (Intent.ACTION_SEND.equals(act) || Intent.ACTION_SEND_MULTIPLE.equals(act)) {
            i.setAction(Intent.ACTION_MAIN);
            // 4.1: a link shared from TikTok, Instagram, Facebook, X... opens Social videos with it.
            String ty = i.getType() == null ? "" : i.getType();
            if (ty.startsWith("text/") && i.getParcelableExtra(Intent.EXTRA_STREAM) == null) {
                String link = SocialVideos.firstLink(i.getCharSequenceExtra(Intent.EXTRA_TEXT));
                if (link != null) { getWindow().getDecorView().post(() -> features.social.page(link)); return; }
            }
            incomingShare(i, Intent.ACTION_SEND_MULTIPLE.equals(act));
            return;
        }
        String glassesLook = i.getStringExtra(Glasses.EXTRA_LOOK);
        if (glassesLook != null) {
            i.removeExtra(Glasses.EXTRA_LOOK);
            features.glasses.lookAt(Uri.parse(glassesLook));
            return;
        }
        // 4.0: notifications from the store agent (approvals, daily report) and other 4.0 screens.
        if (features.openFromIntent(i)) return;
        boolean wake = i.getBooleanExtra(ListenService.EXTRA_WAKE, false);
        boolean resume = i.getBooleanExtra(ListenService.EXTRA_RESUME, false);
        boolean assist = Intent.ACTION_ASSIST.equals(act) || Intent.ACTION_VOICE_COMMAND.equals(act);
        if (!wake && !resume && !assist) return;
        i.removeExtra(ListenService.EXTRA_WAKE);
        i.removeExtra(ListenService.EXTRA_RESUME);
        i.setAction(Intent.ACTION_MAIN);
        ListenService.clearTap(this);
        if (resume) {
            if (ListenService.enabled(this)) { ListenService.start(this); status("Listening for \u201C" + WakeWord.phrase(prefs) + "\u201D"); }
            return;
        }
        if (live.isRunning()) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            beginCall(wake ? wakeGreeting() : "Hi, what can I do for you?", wake ? Listening.wakeIdle(this) : 0);
        else toggle();
    }

    /** 4.4.1: "Hey Call_Vars, can you hear me?" gets "Yes, I hear you loud and clear." at once, on the phone, no network. */
    private String wakeGreeting() {
        return ListenService.consumeHearMe() ? LiveConversation.LOCAL + LiveConversation.HEAR_YOU : "Yes?";
    }

    /** ListenService heard the wake phrase. Starts the conversation in place, even with another app in front. */
    private boolean onWake() {
        if (live == null || isFinishing() || isDestroyed()) return false;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false;
        if (!live.isRunning()) beginCall(wakeGreeting(), Listening.wakeIdle(this));
        else if (ListenService.consumeHearMe()) live.typed("Can you hear me?");
        return true;
    }

    /** Starts the live conversation: takes the mic from the wake word, then hands it back when the call ends. */
    private void beginCall(String greeting, long autoEndMs) {
        ListenService.hold(this, "live", true);
        if (resumed && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED && !features.cameraBusy()) self.start();
        live.setVoice(prefs.getString("voice", ""), prefs.getFloat("rate", 1.0f));
        callStartIndex = transcript.length();
        if (heardLine != null) { heardLine.setText(""); heardLine.setVisibility(View.GONE); }
        live.setAutoEnd(autoEndMs);
        live.start(greeting);
        if (!live.isRunning()) { ListenService.hold(this, "live", false); return; }   // 4.4.1: mic permission off: start() explained why
        setVolumeControlStream(android.media.AudioManager.STREAM_VOICE_CALL);   // 4.2.2
        setRoundColor(callButton, 0xFFFF3B30);
        callButton.setText("End");
    }

    /** Every way a call ends (End, "bye", quiet after a wake-word call): reset the screen, learn, give the mic back. */
    private void callEnded() {
        runOnUiThread(() -> {
            setVolumeControlStream(android.media.AudioManager.STREAM_MUSIC);   // 4.2.2: chat plays on media volume
            String thisCall = transcript.substring(Math.min(callStartIndex, transcript.length()));
            learner.execute(() -> brain.learnFromCall(ai, thisCall));
            if (features != null) features.history.autoTitle(HistoryDb.get(this).current());
            self.stop();
            caption.setText("");
            setRoundColor(callButton, 0xFF34C759);
            callButton.setText("Call");
            ListenService.hold(this, "live", false);
        });
    }

    private void learnGitHub(boolean force) {
        if (Secrets.get(this, Secrets.GITHUB_TOKEN).trim().isEmpty()) {
            if (force) status("Add a GitHub token in Set first");
            return;
        }
        if (!force && !brain.githubStale()) return;
        if (force) status("Learning from GitHub...");
        learner.execute(() -> {
            String r = brain.learnFromGitHub(tools);
            if (force) status(r);
        });
    }

    private void brainDialog() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        TextView hint = new TextView(this);
        hint.setText("What " + prefs.getString("name", AppVoice.DEFAULT_NAME) + " remembers about you, one fact per line. Edit, add or delete lines. "
                + "He also learns from every call, and from your GitHub when a token is set.");
        form.addView(hint);
        EditText facts = new EditText(this);
        facts.setText(String.join("\n", brain.facts()));
        facts.setMinLines(6);
        facts.setGravity(Gravity.TOP);
        facts.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        form.addView(facts);
        TextView gh = new TextView(this);
        String g = brain.githubSummary();
        gh.setText(g.isEmpty() ? "GitHub: not learned yet." : "GitHub: knows " + g.split("\n").length + " repos.");
        gh.setPadding(0, dp(8), 0, 0);
        form.addView(gh);
        ScrollView sv = new ScrollView(this);
        sv.addView(form);
        new AlertDialog.Builder(this)
                .setTitle("Brain")
                .setView(sv)
                .setPositiveButton("Save", (d, w) -> {
                    brain.replaceFacts(java.util.Arrays.asList(facts.getText().toString().split("\n")));
                    status("Memory saved");
                })
                .setNeutralButton("Learn GitHub", (d, w) -> learnGitHub(true))
                .setNegativeButton("Conversation", (d, w) -> showChat())
                .show();
    }

    private void newConversation() {
        String name = prefs.getString("name", AppVoice.DEFAULT_NAME);
        nameLabel.setText(name);
        live = new LiveConversation(this, this, this, ai, name);
        live.setSpeakerGate(pcm -> VoiceLock.accepts(this, pcm));
        live.setInterceptor(heard -> features == null ? null : features.intercept(heard));
        live.setOnStopped(this::callEnded);
        // 4.4.8: the saved (male) voice applies from the start, typed chat included; before, it was only applied when a call began.
        live.setVoice(prefs.getString("voice", ""), prefs.getFloat("rate", 1.0f));
    }

    private static String toolStatus(String tool) {
        switch (tool) {
            case "get_weather": return "Checking the weather...";
            case "list_calendar_events": case "create_calendar_event": return "Looking at your calendar...";
            case "list_emails": case "send_email": case "email_inboxes": return "Checking your email...";
            case "github": return "On GitHub...";
            case "show_code": return "Writing code...";
            case "call_vars_solve": return "Solving with Call_Vars...";
            case "write_file": case "read_file": case "list_files": case "delete_file": return "Working on code...";
            case "run_javascript": return "Running code...";
            case "preview_html": return "Opening what I built...";
            case "remember": return "Remembering that...";
            case "look_at_screen": return "Looking at your screen...";
            case "remote_run": case "list_remote_machines": return "On your machine...";
            case "make_song": return "Composing...";
            case "make_video": case "make_music_video": return "Making the video...";
            case "open_app": case "send_to_app": case "play_store_page": case "list_apps": return "Opening the app...";
            case "bluetooth_audio": return "Bluetooth...";
            case "propose_self_change": return "Drafting a change to my code...";
            case "app_help": return "Explaining...";
            case "fix_it": return "Fix-It is looking...";
            case "machine": return "Talking to the machine...";
            case "offline_mode": return "Offline mode...";
            default: return "Working...";
        }
    }

    // ---------- Small UI helpers ----------

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density + 0.5f); }

    private TextView text(int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(sp);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private Button pill(String label, int color) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(20));
        b.setBackground(g);
        b.setPadding(dp(14), 0, dp(14), 0);
        return b;
    }

    private Button round(String label, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(12);
        b.setPadding(0, 0, 0, 0);
        b.setSingleLine(true);
        b.setAllCaps(false);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        b.setBackground(g);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(52), dp(52));
        p.setMargins(dp(4), 0, dp(4), 0);
        b.setLayoutParams(p);
        return b;
    }

    private void setRoundColor(Button b, int color) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        b.setBackground(g);
    }

    // ---------- Settings ----------

    private void loadSettings() {
        Provider.apply(ai, prefs);   // 4.3: OpenAI (or compatible) or Gemini
    }

    private void applyAudioSettings() {
        if (live != null) live.setVolume(prefs.getInt("volume", 100) / 100f, prefs.getBoolean("backchannels", true));
        // 4.2.2: volume keys turn up whatever he's using: the call channel on a call, media volume in chat.
        setVolumeControlStream(live != null && live.inCall()
                ? android.media.AudioManager.STREAM_VOICE_CALL : android.media.AudioManager.STREAM_MUSIC);
    }

    private void openAppSettings() {
        Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()));
        startActivity(i);
    }

    private static final String[][] PERMISSION_GROUPS = PermissionCenter.GROUPS;

    private String[] groupPerms(String[] g) { return PermissionCenter.forThisPhone(g, 2); }

    private boolean granted(String[] perms) {
        for (String p : perms) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    private TextView header(LinearLayout form, String title) {
        TextView h = new TextView(this);
        h.setText(title);
        h.setTextSize(13);
        h.setAllCaps(true);
        h.setTypeface(Typeface.DEFAULT_BOLD);
        h.setTextColor(0xFF2D7FF9);
        h.setPadding(0, dp(22), 0, dp(6));
        form.addView(h);
        return h;
    }

    private TextView note(LinearLayout form, String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(12);
        t.setTextColor(0xFF666666);
        form.addView(t);
        return t;
    }

    private android.widget.SeekBar slider(LinearLayout form, String label, int max, int value, java.util.function.IntFunction<String> show,
                                          java.util.function.IntConsumer onChange) {
        TextView l = new TextView(this);
        l.setTextColor(0xFF222222);
        l.setText(label + ": " + show.apply(value));
        form.addView(l);
        android.widget.SeekBar sb = new android.widget.SeekBar(this);
        sb.setMax(max);
        sb.setProgress(value);
        sb.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(android.widget.SeekBar b, int v, boolean user) {
                l.setText(label + ": " + show.apply(v));
                if (user && onChange != null) onChange.accept(v);
            }
            @Override public void onStartTrackingTouch(android.widget.SeekBar b) {}
            @Override public void onStopTrackingTouch(android.widget.SeekBar b) {}
        });
        form.addView(sb);
        return sb;
    }

    private android.widget.Switch toggleRow(LinearLayout form, String label, boolean on) {
        android.widget.Switch sw = new android.widget.Switch(this);
        sw.setText(label);
        sw.setTextColor(0xFF222222);
        sw.setChecked(on);
        sw.setPadding(0, dp(8), 0, dp(8));
        form.addView(sw);
        return sw;
    }

    /** Full-screen settings: persona and voice, volume, permissions, agency, AI, accounts, files. */
    private void settings() {
        android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(0xFFF4F5F7);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(12), dp(10));
        bar.setBackgroundColor(Color.WHITE);
        Button cancel = pill("Cancel", 0xFF8E8E93);
        bar.addView(cancel);
        TextView title = new TextView(this);
        title.setText("Settings");
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF111111);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        Button save = pill("Save", 0xFF2D7FF9);
        bar.addView(save);
        page.addView(bar);

        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), 0, dp(20), dp(40));
        ScrollView sv = new ScrollView(this);
        sv.addView(form);
        page.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        // Persona and voice
        header(form, "Voice and name");
        EditText name = field(form, "Name", prefs.getString("name", AppVoice.DEFAULT_NAME), false);
        // 4.4.3: the user's own name (optional). His built-in knowledge no longer assumes who the user is.
        EditText userName = field(form, "Your name (optional, so he knows what to call you)", prefs.getString("user_name", ""), false);
        TextView vl = new TextView(this);
        vl.setText("Voice");
        vl.setTextColor(0xFF222222);
        form.addView(vl);
        Spinner voice = new Spinner(this);
        ArrayList<String> voices = live.voiceNames();
        voices.add(0, "(automatic male voice)");
        voice.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, voices));
        int sel = voices.indexOf(prefs.getString("voice", ""));
        if (sel > 0) voice.setSelection(sel);
        form.addView(voice);
        note(form, "Every line he says uses this one male voice. AI voices sound most natural and need an OpenAI key; "
                + "on Gemini he speaks with the phone's male voice.");
        android.widget.Switch bc = toggleRow(form, "Little reactions while you talk (mm-hm, yeah)", prefs.getBoolean("backchannels", true));
        Button test = pill("Test the voice", 0xFF34C759);
        form.addView(test);

        // 3.9: Response speed (silence wait, presets, streaming, interrupting, speaking speed). Saves as you change it.
        ResponseSpeed.section(this, form, prefs, this::speedChanged);
        // 4.4.17: Agent levels (Auto or a cap, the level in History, the speech-to-text context hint, the main model).
        AgentLevels.section(this, form, prefs);
        // 4.4.18: Face & reactions (the old "little reactions" switch above is replaced by its Off / Light / Normal).
        bc.setVisibility(View.GONE);
        FaceSettings.section(this, form, prefs, () -> { bc.setChecked(FaceSettings.reactions != FaceSettings.OFF); if (prefs.getBoolean("main_live", true) != mainLive) loadFace(); else mainFace.invalidate(); });

        // Volume
        header(form, "Volume");
        int[] vol = {prefs.getInt("volume", 100)};
        slider(form, "Voice volume", 100, vol[0], v -> v + "%", v -> vol[0] = v);
        android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
        int callMax = am.getStreamMaxVolume(android.media.AudioManager.STREAM_VOICE_CALL);
        slider(form, "Call volume (phone)", callMax, am.getStreamVolume(android.media.AudioManager.STREAM_VOICE_CALL),
                v -> Math.round(100f * v / Math.max(1, callMax)) + "%",
                v -> am.setStreamVolume(android.media.AudioManager.STREAM_VOICE_CALL, v, 0));
        int mediaMax = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
        slider(form, "Media volume (videos, previews)", mediaMax, am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC),
                v -> Math.round(100f * v / Math.max(1, mediaMax)) + "%",
                v -> am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0));
        // 4.3 Sound check: a test phrase the way chat replies play, volume levels, and a live microphone meter.
        form.addView(Ui.buttonRow(this, Ui.pill(this, "Sound check", 0xFF2D7FF9, v -> SoundCheck.show(this, () -> {
            prefs.edit().putInt("volume", vol[0]).apply();
            applyAudioSettings();
            live.preview("Sound check. This is how loud my replies are in chat. One, two, three.");
        }, live.isRunning()))));
        test.setOnClickListener(v -> {
            prefs.edit().putInt("volume", vol[0]).putBoolean("backchannels", bc.isChecked()).apply();
            applyAudioSettings();
            String vn = voice.getSelectedItemPosition() > 0 ? (String) voice.getSelectedItem() : "";
            live.setVoice(vn, ResponseSpeed.rate);
            live.preview("Hi, I'm " + name.getText().toString().trim() + ". This is how I sound.");
        });

        // Permissions
        header(form, "Permissions");
        LinearLayout permRows = new LinearLayout(this);
        permRows.setOrientation(LinearLayout.VERTICAL);
        form.addView(permRows);
        refreshPermissions = () -> runOnUiThread(() -> {
            permRows.removeAllViews();
            for (String[] g : PERMISSION_GROUPS) {
                String[] perms = groupPerms(g);
                if (perms.length == 0) continue;
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(6), 0, dp(6));
                LinearLayout txt = new LinearLayout(this);
                txt.setOrientation(LinearLayout.VERTICAL);
                TextView t = new TextView(this);
                t.setText(g[0]);
                t.setTextColor(0xFF111111);
                t.setTextSize(15);
                txt.addView(t);
                TextView d = new TextView(this);
                d.setText(g[1]);
                d.setTextSize(12);
                d.setTextColor(0xFF777777);
                txt.addView(d);
                row.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));
                boolean ok = granted(perms);
                Button b = pill(ok ? "Allowed" : "Allow", ok ? 0xFF34C759 : 0xFF2D7FF9);
                b.setEnabled(!ok);
                b.setOnClickListener(v -> requestPermissions(perms, PERMS_SETTINGS));
                row.addView(b, new LinearLayout.LayoutParams(-2, dp(38)));
                permRows.addView(row);
            }
        });
        refreshPermissions.run();
        Button appSettings = pill("Open Android app settings", 0xFF8E8E93);
        appSettings.setOnClickListener(v -> openAppSettings());
        form.addView(appSettings);
        Button review = pill("Review all permissions", 0xFF2D7FF9);
        review.setOnClickListener(v -> PermissionCenter.review(this));
        form.addView(review);

        // Agency
        header(form, "What the AI can do on its own");
        note(form, "Off means he tells you what he'll do and waits for your yes.");
        android.widget.Switch runCode = toggleRow(form, "Write and run code in his workspace", prefs.getBoolean("allow_run_code", true));
        android.widget.Switch autoCal = toggleRow(form, "Add calendar events without asking", prefs.getBoolean("auto_calendar", false));
        android.widget.Switch autoMail = toggleRow(form, "Send email without asking", prefs.getBoolean("auto_email", false));
        android.widget.Switch autoGh = toggleRow(form, "Commit to GitHub and file issues without asking", prefs.getBoolean("auto_github", false));

        // AI
        header(form, "AI service");
        // 4.3: provider choice. Gemini runs chat, tools, vision and call transcription on a Gemini key.
        android.widget.RadioGroup providerGroup = new android.widget.RadioGroup(this);
        android.widget.RadioButton useOpenAi = new android.widget.RadioButton(this);
        useOpenAi.setId(View.generateViewId());
        useOpenAi.setText("OpenAI (or another OpenAI-compatible service)");
        android.widget.RadioButton useGemini = new android.widget.RadioButton(this);
        useGemini.setId(View.generateViewId());
        useGemini.setText("Google Gemini");
        providerGroup.addView(useOpenAi);
        providerGroup.addView(useGemini);
        if (Provider.gemini(prefs)) useGemini.setChecked(true); else useOpenAi.setChecked(true);
        form.addView(providerGroup);
        note(form, "Gemini: free key at aistudio.google.com. On Gemini he hears calls through Gemini and speaks with the phone's "
                + "voice (natural AI voices are OpenAI only). Drawing pictures still needs an OpenAI key.");
        EditText key = field(form, "OpenAI API key (OpenAI-compatible)", Secrets.get(this, Secrets.OPENAI_KEY), true);
        EditText url = field(form, "Chat URL", prefs.getString("url", "https://api.openai.com/v1/chat/completions"), false);
        EditText model = field(form, "Model (a vision model like gpt-4o-mini can see photos)", prefs.getString("model", "gpt-4o-mini"), false);
        EditText gem = field(form, "Gemini API key", Secrets.get(this, Secrets.GEMINI_KEY), true);
        EditText gemModel = field(form, "Gemini model", prefs.getString("gemini_model", Provider.GEMINI_MODEL_DEFAULT), false);
        EditText gemStt = field(form, "Gemini model for hearing calls", prefs.getString("gemini_stt_model", Provider.GEMINI_STT_DEFAULT), false);
        Runnable saveSpeedModels = ResponseSpeed.modelFields(form, prefs);
        note(form, "No internet? Offline mode can answer with a small AI on the phone.");
        form.addView(Ui.buttonRow(this, Ui.pill(this, "Offline mode", 0xFF2D7FF9, v -> features.offline.page())));

        // 4.4.1: keys backup / restore / import, mic test and diagnostics.
        KeyVault.settingsSection(this, form, () -> { dlg.dismiss(); recreate(); });
        header(form, "Microphone and diagnostics");
        note(form, "If he isn't hearing you: Mic test records 3 seconds, plays it back, writes it down, and shows which microphone "
                + "and recognizer worked. Copy diagnostics copies a report with no keys in it, to paste wherever you get help.");
        form.addView(Ui.buttonRow(this,
                Ui.pill(this, "Mic test", 0xFF34C759, v -> MicTest.show(this, ai, live)),
                Ui.pill(this, "Copy diagnostics", 0xFF8E8E93, v -> MicTest.copyDiagnostics(this))));
        form.addView(Ui.buttonRow(this, Ui.pill(this, "\u25B6 Play what he heard", 0xFF5856D6, v -> MicTest.playLast(this, live, null))));
        android.widget.Switch inAppWake = toggleRow(form, "Hear \u201C" + WakeWord.phrase(prefs) + "\u201D while the app is open", ListenService.inAppWanted(this));
        inAppWake.setOnCheckedChangeListener((b, on) -> {
            if (on == ListenService.inAppWanted(this)) return;
            if (!on) {
                prefs.edit().putBoolean(ListenService.PREF_IN_APP, false).apply();
                ListenService.hold(this, "inapp", false);
                return;
            }
            // 4.4.3: prominent disclosure before the microphone service starts.
            Listening.disclosure(this, WakeWord.phrase(prefs), false, () -> PermissionCenter.ensure(this,
                    new String[]{Manifest.permission.RECORD_AUDIO}, () -> {
                        prefs.edit().putBoolean(ListenService.PREF_IN_APP, true).apply();
                        ListenService.hold(this, "inapp", true);
                    }, () -> inAppWake.setChecked(false)), () -> inAppWake.setChecked(false));
        });
        note(form, "Off until you turn it on. Works without Always listening. It runs as a microphone foreground service with a "
                + "notification (Stop) while the app is open.");

        // Accounts
        header(form, "Accounts");
        EditText gh = field(form, "GitHub token", Secrets.get(this, Secrets.GITHUB_TOKEN), true);
        EditText mailUser = field(form, "Email address", prefs.getString("mail_user", ""), false);
        EditText mailPass = field(form, "Email app password (Gmail: Google Account > Security > App passwords)", Secrets.get(this, Secrets.MAIL_PASS), true);
        EditText mailHost = field(form, "Email provider domain", prefs.getString("mail_host", "gmail.com"), false);
        // 4.4.3: propose_self_change only works on a repo the user chose (their own fork); empty = off.
        EditText selfRepo = field(form, "Repo for his proposed code changes (owner/name of your fork; empty = off)", SelfChange.repo(this), false);
        // 4.4.5: CallVars answers its own inbox with the AI (off by default).
        Runnable saveAutoReply = EmailAutoReply.settingsSection(this, form);
        // 4.4.14: CallVars answers his WhatsApp, Telegram, Slack, TextNow, MeetMe and Zoom chats (notification access).
        ChatReply.settingsSection(this, form);

        // 3.6 features: updates, backup, remote, Replicate, Bluetooth, setup and help.
        Runnable saveFeatures = features.settingsSection(form);

        // Files
        header(form, "Workspace");
        TextView files = note(form, "");
        Runnable countFiles = () -> {
            int[] n = {0};
            long[] bytes = {0};
            countTree(tools.workspace(), n, bytes);
            files.setText(n[0] + " files, " + (bytes[0] / 1024) + " KB: code it wrote and media you shared.");
        };
        countFiles.run();
        LinearLayout fileButtons = new LinearLayout(this);
        Button seeFiles = pill("See files", 0xFF2D7FF9);
        seeFiles.setOnClickListener(v -> showCode("Workspace", "", tools.run("list_files", "{}")));
        fileButtons.addView(seeFiles);
        Button clear = pill("Clear workspace", 0xFFFF3B30);
        clear.setOnClickListener(v -> new AlertDialog.Builder(this).setMessage("Delete everything in the workspace?")
                .setPositiveButton("Delete", (d2, w2) -> { deleteTree(tools.workspace()); countFiles.run(); })
                .setNegativeButton("Keep", null).show());
        fileButtons.addView(clear);
        form.addView(fileButtons);

        cancel.setOnClickListener(v -> dlg.dismiss());
        save.setOnClickListener(v -> {
            String vn = voice.getSelectedItemPosition() > 0 ? (String) voice.getSelectedItem() : "";
            String newName = name.getText().toString().trim().isEmpty() ? AppVoice.DEFAULT_NAME : name.getText().toString().trim();
            boolean renamed = !newName.equals(prefs.getString("name", AppVoice.DEFAULT_NAME));
            float r = ResponseSpeed.rate;
            prefs.edit()
                    .putString("name", newName)
                    .putString("voice", vn)
                    .putFloat("rate", r)
                    .putInt("volume", vol[0])
                    .putBoolean("backchannels", bc.isChecked())
                    .putBoolean("allow_run_code", runCode.isChecked())
                    .putBoolean("auto_calendar", autoCal.isChecked())
                    .putBoolean("auto_email", autoMail.isChecked())
                    .putBoolean("auto_github", autoGh.isChecked())
                    .putString("url", url.getText().toString().trim())
                    .putString("model", model.getText().toString().trim())
                    .putString("provider", useGemini.isChecked() ? Provider.GEMINI : Provider.OPENAI)
                    .putString("gemini_model", gemModel.getText().toString().trim().isEmpty() ? Provider.GEMINI_MODEL_DEFAULT : gemModel.getText().toString().trim())
                    .putString("gemini_stt_model", gemStt.getText().toString().trim().isEmpty() ? Provider.GEMINI_STT_DEFAULT : gemStt.getText().toString().trim())
                    .putString("mail_user", mailUser.getText().toString().trim())
                    .putString("user_name", userName.getText().toString().trim())
                    .putString(SelfChange.PREF_REPO, SelfChange.clean(selfRepo.getText().toString()))
                    .putString("mail_host", mailHost.getText().toString().trim().isEmpty() ? "gmail.com" : mailHost.getText().toString().trim())
                    .apply();
            // 4.4.3: the AI keys, GitHub token and email app password are stored encrypted.
            Secrets.put(this, Secrets.OPENAI_KEY, key.getText().toString());
            Secrets.put(this, Secrets.GEMINI_KEY, gem.getText().toString());
            Secrets.put(this, Secrets.GITHUB_TOKEN, gh.getText().toString());
            Secrets.put(this, Secrets.MAIL_PASS, mailPass.getText().toString());
            saveAutoReply.run();
            saveFeatures.run();
            saveSpeedModels.run();
            loadSettings();
            learnGitHub(false);
            live.setVoice(vn, r);
            if (renamed) {
                live.shutdown();
                setRoundColor(callButton, 0xFF34C759);
                callButton.setText("Call");
                newConversation();
            }
            live.setVoice(vn, r);   // 4.4.8: the voice chosen in Settings is used right away, in chat and on calls
            applyAudioSettings();
            status("Settings saved");
            dlg.dismiss();
        });
        dlg.setOnDismissListener(d -> refreshPermissions = null);
        dlg.setContentView(Ui.safe(page));
        Ui.lightBars(dlg.getWindow());
        dlg.show();
    }

    private static void countTree(File dir, int[] n, long[] bytes) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) countTree(k, n, bytes);
            else { n[0]++; bytes[0] += k.length(); }
        }
    }

    private static void deleteTree(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) deleteTree(k);
            k.delete();
        }
    }

    private EditText field(LinearLayout form, String label, String value, boolean secret) {
        TextView l = new TextView(this);
        l.setText(label);
        form.addView(l);
        EditText e = new EditText(this);
        e.setText(value);
        e.setSingleLine(true);
        if (secret) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        form.addView(e);
        return e;
    }

    // ---------- Call ----------

    private void toggle() {
        if (live.isRunning()) {
            live.stop();   // callEnded() resets the screen, learns from the call and gives the mic back
            return;
        }
        if (!clip("listen.mp4").exists() && !prefs.getBoolean("asked_clips", false)) {
            prefs.edit().putBoolean("asked_clips", true).apply();
            new AlertDialog.Builder(this).setTitle("Give him your face")
                    .setMessage("A photo can only blink. Record two 10-second selfie videos and he uses your real face: first one listening (look at the camera, relaxed, nod a little, mouth closed), then one talking.")
                    .setPositiveButton("Record now", (d, w) -> {
                        recordClip(CLIP_LISTEN);
                    })
                    .setNegativeButton("Call with the photo", (d, w) -> toggle()).show();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            List<String> want = new ArrayList<>();
            for (String p : new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA,
                    Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.READ_CALENDAR,
                    Manifest.permission.WRITE_CALENDAR})
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) want.add(p);
            requestPermissions(want.toArray(new String[0]), PERMS);
            return;
        }
        beginCall(null, 0);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (PermissionCenter.handle(this, code, perms, results)) {
            if (refreshPermissions != null) refreshPermissions.run();
            return;
        }
        if (code == PERMS_SETTINGS) {
            if (pendingClip != 0 && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                int c = pendingClip;
                pendingClip = 0;
                recordClip(c);
                return;
            }
            pendingClip = 0;
            for (int i = 0; i < perms.length; i++)
                if (results[i] != PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(perms[i])) {
                    status("Turn it on in App settings");
                    openAppSettings();
                    break;
                }
            if (refreshPermissions != null) refreshPermissions.run();
            return;
        }
        if (code != PERMS) return;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) toggle();
        else status("The microphone is needed to talk");
    }

    // ---------- Face ----------

    private File clip(String name) { return new File(getFilesDir(), name); }

    private void loadFace() {
        // 4.4.21: the live animated face is the main face. Once, on the first start of 4.4.21, it replaces whatever was
        // there (the old 3D portrait, a photo or video); the user's own photo/video can still be picked again in Face.
        if (!prefs.getBoolean("main_live_421", false))
            prefs.edit().putBoolean("main_live", true).putBoolean("main_live_421", true).apply();
        mainLive = prefs.getBoolean("main_live", true);
        FaceScreen.mainIsLive = mainLive;
        if (simliFace != null) simliFace.setHomeAllowed(mainLive);   // 4.4.25: not over their own photo/video
        if (mainLive) {
            useVideo = false;
            videoFace.setVisibility(View.GONE);
            photoFace.setVisibility(View.GONE);
            photoFace.setPhoto(null);
            mainFace.setVisibility(View.VISIBLE);
            return;
        }
        mainFace.setVisibility(View.GONE);
        photoFace.setEffects(prefs.getBoolean("face_fx", true));
        useVideo = videoFace.load(clip("listen.mp4"), clip("talk.mp4"));
        videoFace.setVisibility(useVideo ? View.VISIBLE : View.GONE);
        photoFace.setVisibility(useVideo ? View.GONE : View.VISIBLE);
        File photo = clip("face.jpg");
        if (!useVideo && photo.exists()) photoFace.setPhoto(decode(photo.getPath()));
        else if (!useVideo) { mainLive = true; FaceScreen.mainIsLive = true; photoFace.setVisibility(View.GONE); mainFace.setVisibility(View.VISIBLE); }
        if (simliFace != null) simliFace.setHomeAllowed(mainLive);
    }

    /** 4.4.21: picks the look of the live main face (same setting as Settings > Face & reactions). */
    private void useLook(int look) {
        prefs.edit().putInt("face2_look", look).putBoolean("face2_on", true).putBoolean("main_live", true).apply();
        FaceSettings.load(prefs);
        loadFace();
        mainFace.invalidate();
        status("Face: " + FaceSettings.LOOKS[look]);
    }

    private void faceMenu() {
        int[] looks = {FaceSettings.REAL, FaceSettings.REAL2, 0, 1, 2};
        String[] items = new String[looks.length + 6];
        for (int i = 0; i < looks.length; i++) {
            int l = looks[i];
            items[i] = FaceSettings.LOOKS[l] + (l == FaceSettings.REAL ? " (default)" : "")
                    + (mainLive && FaceSettings.look == l ? "  \u2713" : "");
        }
        int n = looks.length;
        items[n] = "Record my listening clip (10 sec: look at the camera, relaxed, nod a little, blink, mouth closed)";
        items[n + 1] = "Record my talking clip (10 sec: talk naturally to the camera about anything)";
        items[n + 2] = "Pick my listening clip from gallery";
        items[n + 3] = "Pick my talking clip from gallery";
        items[n + 4] = "Use my own photo";
        items[n + 5] = "Face & reactions settings";
        new AlertDialog.Builder(this).setTitle("Main face").setItems(items, (d, which) -> {
            if (which < n) useLook(looks[which]);
            else if (which == n) recordClip(CLIP_LISTEN);
            else if (which == n + 1) recordClip(CLIP_TALK);
            else if (which == n + 2) pickClip(CLIP_LISTEN);
            else if (which == n + 3) pickClip(CLIP_TALK);
            else if (which == n + 4) startActivityForResult(PhotoPicker.intent(this, PhotoPicker.IMAGES, 1), PICK_PHOTO);   // 4.4.3: system photo picker
            else settings();
        }).show();
    }

    private void recordClip(int which) {
        Intent capture = new Intent(MediaStore.ACTION_VIDEO_CAPTURE);
        capture.putExtra(MediaStore.EXTRA_DURATION_LIMIT, 10);
        capture.putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1);
        capture.putExtra("android.intent.extras.CAMERA_FACING", 1);
        capture.putExtra("android.intent.extras.LENS_FACING_FRONT", 1);
        capture.putExtra("android.intent.extra.USE_FRONT_CAMERA", true);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            pendingClip = which;
            requestPermissions(new String[]{Manifest.permission.CAMERA}, PERMS_SETTINGS);
            return;
        }
        try {
            startActivityForResult(capture, which);   // straight to the camera, no file picker
        } catch (Exception e) {
            status("Couldn't open the camera, pick a video instead");
            pickClip(which);
        }
    }

    private int pendingClip = 0;

    private void pickClip(int which) {
        startActivityForResult(PhotoPicker.intent(this, PhotoPicker.VIDEOS, 1), which);   // 4.4.3: system photo picker
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (KeyVault.onActivityResult(this, request, result, data, this::recreate)) return;   // 4.4.1 key backup / restore / import
        if (EmailOAuth.onActivityResult(this, request, result, data)) return;                 // 4.4.22 Gmail sign-in for email accounts
        if (features != null && features.onActivityResult(request, result, data)) return;
        if (result == RESULT_OK && data != null && request >= ADD_IMAGE && request <= ADD_FILE) { handleShared(request, data); return; }
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        String target = request == PICK_PHOTO ? "face.jpg" : request == CLIP_LISTEN ? "listen.mp4" : request == CLIP_TALK ? "talk.mp4" : null;
        if (target == null) return;
        if (!copy(data.getData(), clip(target))) { status("Couldn't open that file"); return; }
        prefs.edit().putBoolean("face_3d", false).putBoolean("main_live", false).apply();   // 4.4.21: their own photo/video replaces the live face
        if (request == PICK_PHOTO) {
            clip("listen.mp4").delete();
            clip("talk.mp4").delete();
        }
        loadFace();
        if (request == CLIP_LISTEN && !clip("talk.mp4").exists())
            new AlertDialog.Builder(this).setTitle("Now the talking clip")
                    .setMessage("10 seconds. Look at the camera and talk naturally about anything. Show your teeth when you speak. This is the clip he moves his mouth with.")
                    .setPositiveButton("Record", (d, w) -> recordClip(CLIP_TALK)).setNegativeButton("Later", null).show();
        else status(clip("talk.mp4").exists() && clip("listen.mp4").exists() ? "He has your face now" : "Face updated");
    }

    private boolean copy(Uri uri, File out) {
        try (InputStream in = getContentResolver().openInputStream(uri); FileOutputStream o = new FileOutputStream(out)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static Bitmap decode(String path) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / sample > 2000) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        return BitmapFactory.decodeFile(path, o);
    }

    // ---------- Avatar (drives whichever face is showing) ----------

    @Override public void setMood(int mood) {
        photoFace.setMood(mood);
        if (FaceBus.mood != FaceBus.INTERRUPTED || mood != FaceView.LISTENING
                || FaceBus.now() - FaceBus.interruptedAt > 1500) FaceBus.mood(mood);   // 4.4.18: the animated face
        if (!live.isRunning()) return;
        status(mood == FaceView.LISTENING ? "Listening" : mood == FaceView.THINKING ? "Thinking..."
                : mood == FaceView.SPEAKING ? "Speaking" : "");
    }

    @Override public void nod() { photoFace.nod(); FaceBus.nod(); }

    @Override public void setTalking(boolean talking) {
        FaceBus.talking(talking);   // 4.4.18
        runOnUiThread(() -> {
            photoFace.setTalking(talking);
            if (useVideo) videoFace.setTalking(talking);
        });
    }

    @Override public void setWord(String word) { photoFace.setWord(word); FaceBus.word(); }

    // ---------- Ui ----------

    @Override
    public void caption(String who, String text) {
        runOnUiThread(() -> {
            transcript.append(transcript.length() > 0 ? "\n\n" : "").append(who).append(": ").append(text);
            logEntry(new Entry(who, "text", text, "You".equals(who) ? "" : AgentLevels.takeHistoryTag()));   // 4.4.17: the level, for History
            if (!"You".equals(who)) lastReply = text;   // 4.4.3: what Report on the live caption reports
            if ("You".equals(who)) {
                youSaid.setText(text);
                youSaid.removeCallbacks(clearYou);
                youSaid.postDelayed(clearYou, 5000);
            }
        });
    }

    private final Runnable clearYou = () -> youSaid.setText("");

    // ---------- 4.4.1: mic meter, "Heard:", mic problems ----------

    @Override
    public void micLevel(double db, double floorDb, String source) {
        runOnUiThread(() -> {
            if (micMeter == null) return;
            boolean on = live != null && live.isRunning() && db > -119;
            micMeter.setVisibility(on ? View.VISIBLE : View.GONE);
            if (!on) { micText.setText(""); return; }
            micMeter.setProgress((int) Math.max(0, Math.min(100, (db + 70) * 100 / 70)));
            String word = db < floorDb + 6 ? "quiet" : db < -45 ? "soft voice" : "hearing you";
            micText.setText(String.format(java.util.Locale.US, "Mic: %s \u00B7 %s", source == null || source.isEmpty() ? "on" : source, word));
        });
    }

    @Override
    public void heard(String text, String how) {
        runOnUiThread(() -> {
            if (heardLine == null) return;
            heardLine.setVisibility(View.VISIBLE);
            heardLine.setText(text == null || text.isEmpty() ? "Heard: (" + how + ")" : "Heard: \u201C" + text + "\u201D  \u00B7 " + how);
        });
    }

    @Override
    public void sttInfo(String line) {
        runOnUiThread(() -> {
            if (sttLine == null) return;
            sttLine.setVisibility(line == null || line.isEmpty() ? View.GONE : View.VISIBLE);
            sttLine.setText(line);
        });
    }

    @Override
    public void micProblem(String message, boolean offerSettings) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle("Microphone").setMessage(message)
                    .setNegativeButton("OK", null)
                    .setNeutralButton("Mic test", (d, w) -> MicTest.show(this, ai, live));
            if (offerSettings) b.setPositiveButton("App settings", (d, w) -> openAppSettings());
            b.show();
        });
    }

    @Override
    public void liveCaption(String text) {
        runOnUiThread(() -> caption.setText(text));
    }

    @Override
    public void status(String text) {
        runOnUiThread(() -> status.setText(text));
    }

    @Override
    public void showCode(String filename, String language, String code) {
        logEntry(new Entry(prefs.getString("name", AppVoice.DEFAULT_NAME), "code", code, filename));
        runOnUiThread(() -> {
            codeTitle.setText(filename);
            codeText.setText(code);
            codePanel.setVisibility(View.VISIBLE);
        });
    }

    // ---------- Sharing photos, videos, audio and files with him ----------

    private void addMenu() {
        String[] items = {"Photo", "Video", "Audio", "File (code, text, notes)", "Take a photo now"};
        new AlertDialog.Builder(this).setTitle("Share with " + prefs.getString("name", AppVoice.DEFAULT_NAME))
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: pick("image/*", ADD_IMAGE); break;
                        case 1: pick("video/*", ADD_VIDEO); break;
                        case 2: pick("audio/*", ADD_AUDIO); break;
                        case 3: pick("*/*", ADD_FILE); break;
                        default:
                            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                                requestPermissions(new String[]{Manifest.permission.CAMERA}, PERMS_SETTINGS);
                                return;
                            }
                            startActivityForResult(new Intent(MediaStore.ACTION_IMAGE_CAPTURE), ADD_IMAGE);
                    }
                }).show();
    }

    private void pick(String type, int code) {
        // 4.4.3: pictures and videos through the system photo picker (no media permission); audio and files through the file picker.
        if ("image/*".equals(type) || "video/*".equals(type)) {
            try { startActivityForResult(PhotoPicker.intent(this, "image/*".equals(type) ? PhotoPicker.IMAGES : PhotoPicker.VIDEOS, 1), code); return; }
            catch (Exception ignored) { }
        }
        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
        i.setType(type);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(Intent.createChooser(i, "Choose"), code);
    }

    /** Handles a shared item off the main thread, then tells him about it. */
    private void handleShared(int code, Intent data) {
        String extra = input.getText().toString().trim();
        input.setText("");
        status("Getting it ready...");
        learner.execute(() -> {
            try {
                Bitmap thumb = null;
                if (code == ADD_IMAGE && data.getData() == null && data.getExtras() != null) thumb = (Bitmap) data.getExtras().get("data");
                String what = shareOne(code, data.getData(), thumb, extra, false);
                String msg = extra.isEmpty() ? what + " Take a look." : what + " " + extra;
                runOnUiThread(() -> {
                    status("Shared");
                    live.typed(msg);
                });
            } catch (Exception e) {
                status("Couldn't share it: " + e.getMessage());
            }
        });
    }

    /** 3.9: photos and videos shared from another app (Share > Call_Vars), up to six at a time. */
    @SuppressWarnings("deprecation")
    private void incomingShare(Intent i, boolean multiple) {
        java.util.LinkedHashSet<Uri> uris = new java.util.LinkedHashSet<>();
        try {
            if (multiple) {
                ArrayList<Uri> many = i.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (many != null) for (Uri u : many) if (u != null) uris.add(u);
            } else {
                Uri one = i.getParcelableExtra(Intent.EXTRA_STREAM);
                if (one != null) uris.add(one);
            }
        } catch (Exception ignored) { }
        if (i.getClipData() != null)
            for (int k = 0; k < i.getClipData().getItemCount(); k++) {
                Uri u = i.getClipData().getItemAt(k).getUri();
                if (u != null) uris.add(u);
            }
        if (uris.isEmpty()) { status("Nothing to look at in that share"); return; }
        String type = i.getType() == null ? "" : i.getType();
        String referrer = i.getStringExtra(ShareActivity.EXTRA_REFERRER);
        boolean fromGlasses = Glasses.REFERRER_PKG.equals(referrer) || Glasses.on(this);
        CharSequence said = i.getCharSequenceExtra(Intent.EXTRA_TEXT);
        String extra = said == null ? "" : said.toString().trim();
        // 4.1: shared videos are also kept in Social videos (My videos), ready to post or save to the gallery.
        if (features != null) features.social.keepShared(uris);
        status("Getting it ready...");
        learner.execute(() -> {
            StringBuilder what = new StringBuilder();
            int n = 0;
            for (Uri u : uris) {
                if (n >= 6) break;
                String mime = getContentResolver().getType(u);
                if (mime == null) mime = type;
                boolean video = mime.startsWith("video");
                try {
                    what.append(shareOne(video ? ADD_VIDEO : ADD_IMAGE, u, null, extra, fromGlasses)).append(' ');
                    n++;
                } catch (Exception e) {
                    what.append("(One item couldn't be opened: ").append(e.getMessage()).append(".) ");
                }
            }
            if (n == 0) { status("Couldn't open what was shared"); return; }
            String src = Glasses.REFERRER_PKG.equals(referrer) ? " from my smart glasses (AIXcore)" : fromGlasses ? " (probably from my smart glasses)" : "";
            String msg = what.toString().trim() + (src.isEmpty() ? "" : " It came" + src + ", so it's what I was looking at.")
                    + (extra.isEmpty() ? " Describe it briefly and tell me anything useful." : " " + extra);
            runOnUiThread(() -> {
                status("Shared");
                live.typed(msg);
            });
        });
    }

    /** Prepares one photo or video for him (saved to his workspace, attached to the next message); returns what to tell him. */
    private String shareOne(int code, Uri uri, Bitmap thumb, String extra, boolean fromGlasses) throws Exception {
        String what;
        if (code == ADD_IMAGE) {
            Bitmap bmp = thumb;
            String fname = "photo-" + System.currentTimeMillis() + ".jpg";
            if (uri != null) bmp = decodeUri(uri, 1024);
            if (bmp == null) throw new Exception("couldn't open that picture");
            byte[] jpg = jpeg(bmp, 82);
            saveMedia(fname, jpg);
            File saved = new File(new File(tools.workspace(), "media"), fname);
            logEntry(new Entry("You", "image", extra, saved.getAbsolutePath()));
            ai.attachImage("data:image/jpeg;base64," + android.util.Base64.encodeToString(jpg, android.util.Base64.NO_WRAP));
            if (fromGlasses) Glasses.noteMedia(this, Uri.fromFile(saved).toString(), false);
            what = "I'm sharing a photo with you (saved as media/" + fname + ").";
        } else if (code == ADD_VIDEO) {
            String fname = displayName(uri, "video.mp4");
            android.media.MediaMetadataRetriever mr = new android.media.MediaMetadataRetriever();
            mr.setDataSource(this, uri);
            long ms = 0;
            try { ms = Long.parseLong(mr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)); } catch (Exception ignored) {}
            int frames = 0;
            for (int k = 1; k <= 4; k++) {
                Bitmap f = mr.getFrameAtTime(ms * 1000L * (2 * k - 1) / 8, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                if (f == null) continue;
                ai.attachImage("data:image/jpeg;base64," + android.util.Base64.encodeToString(jpeg(scale(f, 640), 75), android.util.Base64.NO_WRAP));
                frames++;
            }
            mr.release();
            byte[] bytes = readUri(uri, 24 * 1024 * 1024);
            String heard = "";
            if (bytes != null) {
                saveMedia(fname, bytes);
                if (fromGlasses) Glasses.noteMedia(this, Uri.fromFile(new File(new File(tools.workspace(), "media"), fname)).toString(), true);
                if (ai.configured()) {
                    status("Listening to the video...");
                    try { heard = ai.transcribeFile(bytes, "video.mp4", "video/mp4"); } catch (Exception ignored) {}
                }
            }
            if (!heard.isEmpty()) ai.attachText("What's said in the video: " + heard);
            what = "I'm sharing a video (" + (ms / 1000) + " seconds, " + frames + " frames attached"
                    + (heard.isEmpty() ? "" : ", with its audio transcribed") + ").";
        } else if (code == ADD_AUDIO) {
            String fname = displayName(uri, "audio.m4a");
            byte[] bytes = readUri(uri, 24 * 1024 * 1024);
            if (bytes == null) throw new Exception("that audio is over 24 MB");
            saveMedia(fname, bytes);
            if (!ai.configured()) throw new Exception("add an AI key in Settings so he can listen to audio");
            status("Listening to it...");
            String mime = getContentResolver().getType(uri);
            String heard = ai.transcribeFile(bytes, fname, mime == null ? "audio/mpeg" : mime);
            ai.attachText("Transcript of the audio file " + fname + ": " + heard);
            what = "I'm sharing an audio recording, " + fname + ".";
        } else {
            String fname = displayName(uri, "file.txt");
            byte[] bytes = readUri(uri, 2 * 1024 * 1024);
            if (bytes == null) throw new Exception("that file is over 2 MB");
            File dest = new File(tools.workspace(), fname);
            try (FileOutputStream o = new FileOutputStream(dest)) { o.write(bytes); }
            String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            if (text.length() > 30000) text = text.substring(0, 30000) + "\n[truncated]";
            ai.attachText("File " + fname + " (saved in your workspace):\n" + text);
            what = "I'm sharing a file, " + fname + ".";
        }
        return what;
    }

    private void saveMedia(String name, byte[] bytes) throws Exception {
        File dir = new File(tools.workspace(), "media");
        dir.mkdirs();
        try (FileOutputStream o = new FileOutputStream(new File(dir, name))) { o.write(bytes); }
    }

    private String displayName(Uri uri, String fallback) {
        try (android.database.Cursor c = getContentResolver().query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) return n.replaceAll("[^A-Za-z0-9._ -]", "_");
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private byte[] readUri(Uri uri, int max) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > max) return null;
            }
            return out.toByteArray();
        }
    }

    private Bitmap decodeUri(Uri uri, int maxSide) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        try (InputStream in = getContentResolver().openInputStream(uri)) { BitmapFactory.decodeStream(in, null, o); }
        int sample = 1;
        while (Math.max(o.outWidth, o.outHeight) / (sample * 2) >= maxSide) sample *= 2;
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = sample;
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            Bitmap b = BitmapFactory.decodeStream(in, null, o2);
            return b == null ? null : scale(b, maxSide);
        }
    }

    private static Bitmap scale(Bitmap b, int maxSide) {
        int m = Math.max(b.getWidth(), b.getHeight());
        if (m <= maxSide) return b;
        float f = (float) maxSide / m;
        return Bitmap.createScaledBitmap(b, Math.round(b.getWidth() * f), Math.round(b.getHeight() * f), true);
    }

    private static byte[] jpeg(Bitmap b, int q) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        b.compress(Bitmap.CompressFormat.JPEG, q, out);
        return out.toByteArray();
    }

    // ---------- Running code ----------

    @Override
    public String runJavaScript(String code) {
        final String[] result = {"No result."};
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        String wrapped = "(function(){var __o=[];var __s=function(x){try{return typeof x==='object'?JSON.stringify(x):String(x)}catch(e){return String(x)}};"
                + "var __l=console.log;console.log=function(){__o.push(Array.prototype.map.call(arguments,__s).join(' '))};"
                + "console.error=console.warn=console.log;"
                + "try{var __r=(0,eval)(" + org.json.JSONObject.quote(code) + ");if(__r!==undefined)__o.push('=> '+__s(__r))}"
                + "catch(e){__o.push('Error: '+e)}console.log=__l;return __o.join('\\n')})()";
        runOnUiThread(() -> {
            if (jsView == null) {
                jsView = new android.webkit.WebView(this);
                jsView.getSettings().setJavaScriptEnabled(true);
                jsView.loadData("<html></html>", "text/html", "UTF-8");
            }
            jsView.evaluateJavascript(wrapped, value -> {
                try { result[0] = new org.json.JSONArray("[" + value + "]").optString(0, "null"); }
                catch (Exception e) { result[0] = String.valueOf(value); }
                done.countDown();
            });
        });
        try {
            if (!done.await(20, java.util.concurrent.TimeUnit.SECONDS)) return "Timed out after 20 seconds.";
        } catch (InterruptedException e) {
            return "Interrupted.";
        }
        String r = result[0].isEmpty() ? "(ran, printed nothing)" : result[0];
        return r.length() > 6000 ? r.substring(0, 6000) + "\n[truncated]" : r;
    }

    @Override
    public void previewHtml(File file) {
        runOnUiThread(() -> {
            previewView.loadUrl(Uri.fromFile(file).toString());
            previewPanel.setVisibility(View.VISIBLE);
        });
    }

    // ---------- Chat screen: everything said, code and pictures, all copyable ----------

    private static final class Entry {
        final String who, kind, text, extra;   // kind: text | code | image | link (4.3.1: text = title, extra = url)
        Entry(String who, String kind, String text, String extra) { this.who = who; this.kind = kind; this.text = text; this.extra = extra; }
    }

    private final List<Entry> chatLog = new ArrayList<>();
    private LinearLayout chatList;
    private ScrollView chatScroll;

    private void logEntry(Entry e) {
        // 4.0: every line is also kept in History (on this phone), so past conversations survive closing the app.
        try { HistoryDb.get(this).record("chat", e.who, e.kind, e.text, e.extra); } catch (Exception ignored) { }
        runOnUiThread(() -> {
            chatLog.add(e);
            if (chatList != null) {
                chatList.addView(entryView(e));
                chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
            }
        });
    }

    private void copyText(String label, String text) {
        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        cm.setPrimaryClip(android.content.ClipData.newPlainText(label, text));
        android.widget.Toast.makeText(this, "Copied", android.widget.Toast.LENGTH_SHORT).show();
    }

    // ---------- 4.4.3: Report AI output ----------

    private static String reportKey(Entry e) { return "image".equals(e.kind) ? e.extra : e.text; }

    private String reportWhere(Entry e) {
        return "image".equals(e.kind) ? "Generated image" : "code".equals(e.kind) ? "Chat code" : "link".equals(e.kind) ? "Chat link" : "Chat reply";
    }

    private String reportContent(Entry e) {
        if ("image".equals(e.kind)) return (e.text.isEmpty() ? "" : e.text + "\n") + "[image file " + new File(e.extra).getName() + "]";
        if ("link".equals(e.kind)) return e.text + " " + e.extra;
        return e.text;
    }

    /** A Report link under one AI chat item; reporting hides it right away. */
    private void addReport(LinearLayout wrap, Entry e) {
        wrap.addView(AiReport.link(this, false, v -> {
            String key = reportKey(e);
            AiReport.show(this, reportWhere(e), reportContent(e), () -> {
                if ("image".equals(e.kind)) AiReport.markHidden(this, key);
                wrap.removeAllViews();
                wrap.addView(hiddenNote());
            });
        }));
    }

    private View hiddenEntry(Entry e) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(0, dp(6), 0, dp(6));
        wrap.addView(hiddenNote());
        return wrap;
    }

    private TextView hiddenNote() {
        TextView t = new TextView(this);
        t.setText("\u2691 Hidden: you reported this AI output.");
        t.setTextSize(12);
        t.setTextColor(0xFF8E8E93);
        t.setTypeface(Typeface.DEFAULT, Typeface.ITALIC);
        t.setPadding(dp(6), dp(4), dp(6), dp(4));
        return t;
    }

    /** The last full thing he said, for reporting from the live caption. */
    private volatile String lastReply = "";

    /** Long-press on the live caption: report what he just said; it's hidden in chat and he stops talking. */
    private void reportCaption() {
        String what = lastReply == null || lastReply.isEmpty() ? (caption == null ? "" : caption.getText().toString()) : lastReply;
        if (what.trim().isEmpty()) { status("Nothing to report yet"); return; }
        AiReport.show(this, "Live caption", what, () -> {
            caption.setText("");
            try { hush(); } catch (Exception ignored) { }
            if (chatList != null) { chatList.removeAllViews(); for (Entry en : chatLog) chatList.addView(entryView(en)); }
        });
    }

    private View entryView(Entry e) {
        boolean me = "You".equals(e.who);
        if (!me && AiReport.isHidden(this, reportKey(e))) return hiddenEntry(e);   // 4.4.3: reported AI output stays hidden
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(me ? Gravity.END : Gravity.START);
        wrap.setPadding(0, dp(6), 0, dp(6));
        TextView who = new TextView(this);
        who.setText(e.who);
        who.setTextSize(11);
        who.setTextColor(0xFF888888);
        who.setPadding(dp(6), 0, dp(6), dp(2));
        wrap.addView(who);

        if ("code".equals(e.kind)) {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xFF1E1E1E);
            bg.setCornerRadius(dp(12));
            box.setBackground(bg);
            box.setPadding(dp(12), dp(8), dp(12), dp(12));
            LinearLayout head = new LinearLayout(this);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView fn = new TextView(this);
            fn.setText(e.extra);
            fn.setTextColor(0xFF9CDCFE);
            fn.setTextSize(12);
            head.addView(fn, new LinearLayout.LayoutParams(0, -2, 1f));
            Button copy = pill("Copy", 0xFF2D7FF9);
            copy.setOnClickListener(v -> copyText(e.extra, e.text));
            head.addView(copy, new LinearLayout.LayoutParams(-2, dp(34)));
            box.addView(head);
            TextView code = new TextView(this);
            code.setText(e.text);
            code.setTypeface(Typeface.MONOSPACE);
            code.setTextSize(12);
            code.setTextColor(0xFFE6E6E6);
            code.setTextIsSelectable(true);
            android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
            hs.addView(code);
            box.addView(hs);
            wrap.addView(box, new LinearLayout.LayoutParams(-1, -2));
            if (!me) addReport(wrap, e);
            return wrap;
        }

        if ("image".equals(e.kind)) {
            ImageView iv = new ImageView(this);
            iv.setAdjustViewBounds(true);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            Bitmap b = BitmapFactory.decodeFile(e.extra);
            if (b != null) iv.setImageBitmap(scale(b, 900));
            iv.setOnClickListener(v -> showImageFull(new File(e.extra), e.text));
            wrap.addView(iv, new LinearLayout.LayoutParams(dp(260), -2));
            if (!e.text.isEmpty()) {
                TextView cap = new TextView(this);
                cap.setText(e.text);
                cap.setTextSize(12);
                cap.setTextColor(0xFF555555);
                cap.setTextIsSelectable(true);
                wrap.addView(cap);
            }
            if (!me) addReport(wrap, e);
            return wrap;
        }

        if ("link".equals(e.kind)) {
            // 4.3.1: a link card he posted with share_link.
            wrap.addView(ChatLinks.preview(this, e.extra, e.text == null ? "" : e.text, features.web.web, features.web::openBrowser));
            if (!me) addReport(wrap, e);
            return wrap;
        }

        TextView t = new TextView(this);
        // 4.4.8: long structured answers: Markdown is drawn (headings, bullets, bold, code) and never cut short.
        boolean md = !me && ChatMarkdown.looksLike(e.text);
        t.setText(md ? ChatMarkdown.render(e.text) : e.text);
        t.setTextSize(15);
        t.setTextIsSelectable(true);
        t.setTextColor(me ? Color.WHITE : 0xFF111111);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(me ? 0xFF2D7FF9 : 0xFFE9E9EB);
        bg.setCornerRadius(dp(18));
        t.setBackground(bg);
        t.setOnLongClickListener(v -> { copyText("message", e.text); return true; });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        t.setMaxWidth(getResources().getDisplayMetrics().widthPixels * 4 / 5);
        wrap.addView(t, lp);
        if (ChatLinks.hasLinks(e.text) && features != null) {
            // 4.3.1: tappable links and hyperlinks (tap: in-app browser; long-press: Chrome / copy / share) with rich previews.
            ChatLinks.bind(t, md ? ChatMarkdown.plain(e.text) : e.text, me, features.web::openBrowser);
            java.util.List<String[]> links = ChatLinks.links(e.text);
            t.setOnLongClickListener(v -> { ChatLinks.longPressMenu(this, e.text, links, () -> copyText("message", e.text)); return true; });
            ChatLinks.addPreviews(this, wrap, e.text, features.web.web, features.web::openBrowser);
        }
        if (!me) addReport(wrap, e);
        return wrap;
    }

    private void showChat() {
        android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(10), dp(12), dp(10));
        bar.setBackgroundColor(0xFFF4F5F7);
        Button close = pill("Close", 0xFF8E8E93);
        close.setOnClickListener(v -> dlg.dismiss());
        bar.addView(close);
        TextView title = new TextView(this);
        title.setText("Chat");
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF111111);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));
        Button copyAll = pill("Copy all", 0xFF2D7FF9);
        copyAll.setOnClickListener(v -> copyText("conversation", transcript.toString()));
        bar.addView(copyAll);
        page.addView(bar);

        chatScroll = new ScrollView(this);
        chatList = new LinearLayout(this);
        chatList.setOrientation(LinearLayout.VERTICAL);
        chatList.setPadding(dp(12), dp(8), dp(12), dp(8));
        chatScroll.addView(chatList);
        page.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        if (chatLog.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("Talk or type and everything shows up here: what you said, what " + prefs.getString("name", AppVoice.DEFAULT_NAME)
                    + " said, code and pictures. Long-press a message to copy it. Ask for a sketch, draft or blueprint and it appears here. Links open in the "
                    + "in-app browser; pictures and videos preview right here.");
            empty.setTextColor(0xFF888888);
            empty.setPadding(dp(8), dp(20), dp(8), dp(20));
            chatList.addView(empty);
        }
        for (Entry e : chatLog) chatList.addView(entryView(e));
        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));

        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(6), dp(8), dp(10));
        row.setBackgroundColor(0xFFF4F5F7);
        Button add = pill("+", 0xFF8E8E93);
        add.setOnClickListener(v -> addMenu());
        row.addView(add);
        EditText box = new EditText(this);
        box.setHint("Message");
        box.setMaxLines(5);
        row.addView(box, new LinearLayout.LayoutParams(0, -2, 1f));
        Button send = pill("Send", 0xFF2D7FF9);
        send.setOnClickListener(v -> {
            String msg = box.getText().toString().trim();
            if (msg.isEmpty()) return;
            box.setText("");
            // 4.4: links in a typed message are opened and read first ("Reading link..."), then he answers.
            if (features != null && ChatLinks.hasLinks(msg)) features.links.readThen(msg, () -> live.typed(msg));
            else live.typed(msg);
        });
        row.addView(send);
        page.addView(row);

        dlg.setOnDismissListener(d -> { chatList = null; chatScroll = null; ChatLinks.releasePlayers(); });
        dlg.setContentView(Ui.safe(page));
        Ui.lightBars(dlg.getWindow());
        dlg.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dlg.show();
    }

    private void showImageFull(File f, String caption) {
        android.app.Dialog dlg = new android.app.Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        FrameLayout box = new FrameLayout(this);
        ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImageBitmap(BitmapFactory.decodeFile(f.getAbsolutePath()));
        box.addView(iv, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout btns = new LinearLayout(this);
        btns.setPadding(dp(10), dp(10), dp(10), dp(10));
        Button save = pill("Save to Gallery", 0xCC2D7FF9);
        save.setOnClickListener(v -> saveToGallery(f));
        btns.addView(save);
        Button share = pill("Share", 0xCC34C759);
        share.setOnClickListener(v -> {
            try {
                File out = new File(getExternalCacheDir(), f.getName());
                java.nio.file.Files.copy(f.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                Uri uri = Uri.fromFile(out);
                android.os.StrictMode.setVmPolicy(new android.os.StrictMode.VmPolicy.Builder().build());
                Intent s = new Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri);
                startActivity(Intent.createChooser(s, "Share"));
            } catch (Exception e) { status("Couldn't share: " + e.getMessage()); }
        });
        btns.addView(share);
        Button report = pill("Report", 0xCCFF3B30);   // 4.4.3: report a generated picture
        report.setOnClickListener(v -> AiReport.show(this, "Generated image",
                (caption == null || caption.isEmpty() ? "" : caption + "\n") + "[image file " + f.getName() + "]", () -> {
                    AiReport.markHidden(this, f.getAbsolutePath());
                    dlg.dismiss();
                    if (chatList != null) { chatList.removeAllViews(); for (Entry en : chatLog) chatList.addView(entryView(en)); }
                }));
        btns.addView(report);
        Button close = pill("Close", 0xCC000000);
        close.setOnClickListener(v -> dlg.dismiss());
        btns.addView(close);
        box.addView(btns, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        dlg.setContentView(Ui.safe(box));
        dlg.show();
    }

    private void saveToGallery(File f) {
        try {
            android.content.ContentValues cv = new android.content.ContentValues();
            cv.put(MediaStore.Images.Media.DISPLAY_NAME, f.getName());
            cv.put(MediaStore.Images.Media.MIME_TYPE, f.getName().endsWith(".png") ? "image/png" : "image/jpeg");
            if (android.os.Build.VERSION.SDK_INT >= 29) cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CallVars");
            Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
            try (java.io.OutputStream o = getContentResolver().openOutputStream(uri)) {
                o.write(java.nio.file.Files.readAllBytes(f.toPath()));
            }
            android.widget.Toast.makeText(this, "Saved to Pictures/CallVars", android.widget.Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            status("Couldn't save: " + e.getMessage());
        }
    }

    @Override
    public void showImage(File f, String caption) {
        logEntry(new Entry(prefs.getString("name", AppVoice.DEFAULT_NAME), "image", caption == null ? "" : caption, f.getAbsolutePath()));
        runOnUiThread(() -> showImageFull(f, caption));
    }

    @Override
    public String look(String camera, String question) throws Exception {
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            return "Camera permission is off. Ask the user to allow it in Settings.";
        if (!ai.configured()) return "No AI key, so I can't see.";
        boolean back = !"front".equalsIgnoreCase(camera);
        status("Looking...");
        boolean selfWasOn = live != null && live.isRunning();
        runOnUiThread(() -> self.stop());
        Thread.sleep(300);
        byte[] jpg;
        try {
            jpg = snap(back);
        } finally {
            if (selfWasOn) runOnUiThread(() -> self.start());
        }
        if (jpg == null) return "The camera didn't give a picture.";
        Bitmap b = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
        if (b == null) return "The camera didn't give a picture.";
        Bitmap s = scale(b, 1280);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        s.compress(Bitmap.CompressFormat.JPEG, 82, out);
        File dir = new File(tools.workspace(), "images");
        dir.mkdirs();
        File f = new File(dir, "look-" + System.currentTimeMillis() + ".jpg");
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(out.toByteArray()); }
        logEntry(new Entry(prefs.getString("name", AppVoice.DEFAULT_NAME), "image", "What I saw (" + (back ? "back" : "front") + " camera)", f.getAbsolutePath()));
        String d = ai.see("data:image/jpeg;base64," + android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP),
                question == null || question.isEmpty() ? "What do you see?" : question);
        status("");
        return "Through the " + (back ? "back" : "front") + " camera you see: " + d;
    }

    @SuppressWarnings("deprecation")
    private byte[] snap(boolean back) throws Exception {
        android.hardware.Camera.CameraInfo info = new android.hardware.Camera.CameraInfo();
        int id = -1;
        int want = back ? android.hardware.Camera.CameraInfo.CAMERA_FACING_BACK : android.hardware.Camera.CameraInfo.CAMERA_FACING_FRONT;
        for (int i = 0; i < android.hardware.Camera.getNumberOfCameras(); i++) {
            android.hardware.Camera.getCameraInfo(i, info);
            if (info.facing == want) { id = i; break; }
        }
        if (id < 0) return null;
        android.hardware.Camera.getCameraInfo(id, info);
        android.hardware.Camera cam = android.hardware.Camera.open(id);
        android.graphics.SurfaceTexture st = new android.graphics.SurfaceTexture(42);
        try {
            android.hardware.Camera.Parameters p = cam.getParameters();
            android.hardware.Camera.Size best = null;
            for (android.hardware.Camera.Size z : p.getSupportedPictureSizes())
                if (z.width <= 2000 && (best == null || z.width > best.width)) best = z;
            if (best != null) p.setPictureSize(best.width, best.height);
            p.setRotation(info.orientation);
            if (p.getSupportedFocusModes().contains(android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                p.setFocusMode(android.hardware.Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            cam.setParameters(p);
            cam.setPreviewTexture(st);
            cam.startPreview();
            Thread.sleep(900);
            final byte[][] res = new byte[1][];
            java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
            cam.takePicture(null, null, (data, c) -> { res[0] = data; done.countDown(); });
            done.await(6, java.util.concurrent.TimeUnit.SECONDS);
            return res[0];
        } finally {
            try { cam.stopPreview(); } catch (Exception ignored) {}
            cam.release();
            st.release();
        }
    }

    @Override
    public String askAi(String which, String question) throws Exception {
        String w = which == null ? "" : which.toLowerCase(java.util.Locale.ROOT);
        if (w.contains("gemini")) {
            String gk = Secrets.get(this, Secrets.GEMINI_KEY).trim();
            if (gk.isEmpty()) return "No Gemini key. The user can add one in Settings (free at aistudio.google.com).";
            status("Asking Gemini...");
            java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                    "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent").openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(90000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("x-goog-api-key", gk);
            org.json.JSONObject body = new org.json.JSONObject().put("contents", new org.json.JSONArray().put(
                    new org.json.JSONObject().put("parts", new org.json.JSONArray().put(new org.json.JSONObject().put("text", question)))));
            try (java.io.OutputStream o = c.getOutputStream()) { o.write(body.toString().getBytes("UTF-8")); }
            int code = c.getResponseCode();
            java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = new String(readAll(in), "UTF-8");
            status("");
            if (code >= 400) return "Gemini error " + code + ": " + (text.length() > 200 ? text.substring(0, 200) : text);
            org.json.JSONArray parts = new org.json.JSONObject(text).getJSONArray("candidates").getJSONObject(0)
                    .getJSONObject("content").getJSONArray("parts");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) sb.append(parts.getJSONObject(i).optString("text"));
            logEntry(new Entry("Gemini", "text", sb.toString(), ""));
            return "Gemini says: " + sb;
        }
        if (ai.gemini() ? ai.openaiKey.trim().isEmpty() : !ai.onlineConfigured())
            return ai.gemini() ? "His brain is on Gemini and no OpenAI key is saved, so I can't reach ChatGPT. Add an OpenAI key in Settings to use it."
                    : "No OpenAI key, so I can't reach ChatGPT.";
        status("Asking ChatGPT...");
        String r = ai.askChatGpt(question);
        status("");
        logEntry(new Entry("ChatGPT", "text", r, ""));
        return "ChatGPT says: " + r;
    }

    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        if (in == null) return new byte[0];
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toByteArray();
    }

    @Override
    public String createImage(String prompt, String style, String size) throws Exception {
        if (ai.offlineNow()) return Offline.BLOCKED;
        if (ai.gemini() && ai.openaiKey.trim().isEmpty()) return Provider.NEEDS_OPENAI_IMAGES + " (Say this kindly and briefly.)";
        if (!ai.configured()) return "No AI key yet, so I can't draw. Add one in Settings.";
        String styled;
        switch (style == null ? "" : style.toLowerCase(java.util.Locale.ROOT)) {
            case "sketch": styled = "Loose pencil sketch on white paper, hand-drawn lines and light shading: " + prompt; break;
            case "draft": styled = "Rough concept draft, marker and pencil, annotated with short handwritten labels: " + prompt; break;
            case "blueprint": styled = "Technical blueprint: white precise line drawing on deep blue grid paper, dimension lines, labels, top and side views: " + prompt; break;
            case "diagram": styled = "Clean labeled diagram, flat colors, white background: " + prompt; break;
            default: styled = prompt;
        }
        status("Drawing...");
        byte[] png = ai.image(styled, size == null || size.isEmpty() ? "1024x1024" : size);
        File dir = new File(tools.workspace(), "images");
        dir.mkdirs();
        File f = new File(dir, (style == null || style.isEmpty() ? "image" : style) + "-" + System.currentTimeMillis() + ".png");
        try (FileOutputStream o = new FileOutputStream(f)) { o.write(png); }
        showImage(f, prompt);
        status("Done");
        return "Shown on screen and in the chat, saved as images/" + f.getName() + ". Say in a sentence what you drew.";
    }

    private void showTranscript() {
        TextView t = new TextView(this);
        t.setPadding(dp(20), dp(10), dp(20), dp(10));
        t.setTextIsSelectable(true);
        t.setText(transcript.length() == 0 ? "Nothing yet." : transcript);
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this).setTitle("Conversation").setView(sv).setPositiveButton("Close", null).show();
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        RemoteBrain.stopForeground();   // 4.4.9: no polling off screen
        self.stop();
        ListenService.hold(this, "inapp", false);   // 4.4.1: the in-app wake word stops when the app leaves the screen
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        RemoteBrain.startForeground(this);   // 4.4.9: brain file now, then every minute while on screen
        // 4.4.1: listen for "Hey Call Vars" while the app is on screen (Settings > Microphone can turn this off).
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && ListenService.inAppWanted(this))
            ListenService.hold(this, "inapp", true);
        if (refreshPermissions != null) refreshPermissions.run();
        if (PermissionCenter.reviewRefresh != null) PermissionCenter.reviewRefresh.run();
        if (live != null && live.isRunning() && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                && !features.cameraBusy())
            self.start();
    }

    @Override
    protected void onDestroy() {
        if (ListenService.wakeListener == wakeHook) ListenService.wakeListener = null;
        live.setOnStopped(null);
        ListenService.hold(this, "live", false);
        features.onDestroy();
        live.shutdown();
        videoFace.release();
        if (simliFace != null) simliFace.destroy();   // 4.4.25
        super.onDestroy();
    }

    /** 3.9: Response speed changed (Settings or the call screen). */
    private void speedChanged() {
        ResponseSpeed.load(prefs);
        AgentLevels.load(prefs);
        if (speedButton != null) speedButton.setText("\u26A1 " + ResponseSpeed.label());
        if (live != null) live.setVoice(prefs.getString("voice", ""), ResponseSpeed.rate);
    }

    // ---------- 3.9 Smart glasses (Features.Host) ----------

    /** The glasses button: start talking, or stop him if he's talking. */
    @Override
    public boolean talkNow() {
        runOnUiThread(() -> {
            if (live == null) return;
            if (live.isRunning()) { if (live.isSpeaking()) live.hush(); return; }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                beginCall("Yes?", Listening.wakeIdle(this));
            else toggle();
        });
        return true;
    }

    @Override public void hush() { if (live != null) live.hush(); }

    /** Attaches pictures and asks him about them, spoken (a glasses photo or video). */
    @Override
    public void askAbout(java.util.List<String> dataUrls, String text) {
        for (String d : dataUrls) ai.attachImage(d);
        runOnUiThread(() -> { if (live != null) live.typed(text); });
    }

    // ---------- Features.Host (the 3.6 features) ----------

    @Override public SharedPreferences prefs() { return prefs; }

    /** 4.3.1: a link card in the chat (share_link). */
    @Override
    public void postLink(String url, String title) {
        String who = prefs.getString("name", AppVoice.DEFAULT_NAME);
        runOnUiThread(() -> transcript.append(transcript.length() > 0 ? "\n\n" : "").append(who).append(": ")
                .append(title == null || title.isEmpty() ? "" : title + " ").append(url));
        logEntry(new Entry(who, "link", title == null ? "" : title, url));
    }
    /** 4.4.26: a note from him in the chat (website task progress, approval cards, questions); kept in History, not spoken. */
    @Override
    public void postNote(String who, String text) {
        if (text == null || text.trim().isEmpty()) return;
        runOnUiThread(() -> transcript.append(transcript.length() > 0 ? "\n\n" : "").append(who).append(": ").append(text));
        logEntry(new Entry(who, "text", text, ""));
    }
    @Override public AiClient ai() { return ai; }
    @Override public boolean herSpeaking() { return live != null && live.isSpeaking(); }
    @Override public boolean callRunning() { return live != null && live.isRunning(); }
    @Override public void roomTurn(String who, String text, String context) { if (live != null) live.roomTurn(who, text, context); }
    @Override public void stopCall() { runOnUiThread(() -> { if (live != null && live.isRunning()) live.stop(); }); }
    @Override public Tools tools() { return tools; }

    @Override
    public void banner(String key, String text, Runnable stop) {
        runOnUiThread(() -> {
            View old = bannerViews.remove(key);
            if (old != null) banners.removeView(old);
            if (text == null) return;
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(4), dp(6), dp(4));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(0xE6D32F2F);
            bg.setCornerRadius(dp(18));
            row.setBackground(bg);
            TextView t = text(13, true);
            t.setText(text);
            row.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            Button b = pill("Stop", 0xFF000000);
            b.setOnClickListener(v -> { if (stop != null) stop.run(); });
            row.addView(b, new LinearLayout.LayoutParams(-2, dp(34)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, 0, 0, dp(6));
            banners.addView(row, lp);
            bannerViews.put(key, row);
        });
    }

    @Override public void announce(String text, boolean urgent) { if (live != null) live.announce(text, urgent); }

    @Override
    public void setSelfCamera(boolean on) {
        runOnUiThread(() -> {
            if (!on) self.stop();
            else if (live != null && live.isRunning() && !features.cameraBusy()
                    && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) self.start();
        });
    }

    private AvatarFace streamFace;   // 4.4.18

    /** His face right now (video loop or animated photo), for VR mode and external displays. UI thread only. */
    @Override
    public Bitmap faceFrame(int w, int h) {
        if (w <= 0 || h <= 0) return null;
        if (mainLive || (FaceSettings.on && FaceSettings.onStream)) {   // 4.4.21: the live main face too   // 4.4.18: the animated face as his picture on the stream
            if (streamFace == null) streamFace = new AvatarFace();
            RealFace.ensure(this);   // 4.4.19
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            streamFace.draw(new android.graphics.Canvas(b), w, h);
            return b;
        }
        if (useVideo) return videoFace.frame(w, h);
        int vw = photoFace.getWidth(), vh = photoFace.getHeight();
        if (vw == 0 || vh == 0) return null;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        float scale = Math.max((float) w / vw, (float) h / vh);
        c.translate((w - vw * scale) / 2f, (h - vh * scale) / 2f);
        c.scale(scale, scale);
        photoFace.draw(c);
        return b;
    }

    /** 4.0 History: the old conversation goes back on the chat screen and into his memory; new lines continue it. */
    @Override public void resumeConversation(long id, String title, List<String[]> lines) {
        ai.restore(lines);
        runOnUiThread(() -> {
            chatLog.clear();
            transcript.setLength(0);
            for (String[] l : lines) {
                chatLog.add(new Entry(l[0], l[1], l[2], l[3]));
                if ("text".equals(l[1])) transcript.append(transcript.length() > 0 ? "\n\n" : "").append(l[0]).append(": ").append(l[2]);
            }
            callStartIndex = transcript.length();
            status("Resumed: " + title);
            showChat();
        });
    }

    @Override public String captionNow() { return caption == null ? "" : caption.getText().toString(); }
    @Override public void reportLastReply() { runOnUiThread(this::reportCaption); }
    @Override public void openSettings() { settings(); }
    @Override public void recordFace() { recordClip(CLIP_LISTEN); }
    @Override public void reload() { recreate(); }

    /** 4.4.18: Back closes the Face screen first. */
    @Override
    public void onBackPressed() {
        if (faceScreen != null && faceScreen.onBack()) return;
        super.onBackPressed();
    }
}
