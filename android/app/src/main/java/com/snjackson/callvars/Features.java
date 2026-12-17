package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.widget.EditText;
import android.widget.LinearLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import static com.snjackson.callvars.Tools.bool;
import static com.snjackson.callvars.Tools.fn;
import static com.snjackson.callvars.Tools.num;
import static com.snjackson.callvars.Tools.props;
import static com.snjackson.callvars.Tools.str;

/**
 * Version 3.6 features in one place, so MainActivity stays a call screen: self-upgrade and permission review,
 * backup, remote machines, screen sharing, voice-guided setup and help, AI video and music, Bluetooth, HD
 * projection and Cast, other apps, hazard alerts, game coach, and VR mode. Adds their AI tools and menus.
 */
final class Features {
    /** What the features need from the call screen. */
    interface Host {
        SharedPreferences prefs();
        AiClient ai();
        Tools tools();
        void status(String text);
        void showCode(String filename, String language, String code);
        /** Shows (text != null) or removes a red status bar with a Stop button; key identifies the mode. */
        void banner(String key, String text, Runnable stop);
        /** He says something on his own (hazard, tip). */
        void announce(String text, boolean urgent);
        /** Pauses or resumes the corner selfie camera (the back camera modes need the camera). */
        void setSelfCamera(boolean on);
        /** His face right now, for VR and external displays. */
        Bitmap faceFrame(int w, int h);
        String captionNow();
        /** 4.4.3: Report his last reply (Google Play AI-content policy). */
        void reportLastReply();
        void openSettings();
        void recordFace();
        /** After an import: reload everything from disk. */
        void reload();
        /** 3.9 glasses button: start a conversation, or stop him if he's talking. */
        boolean talkNow();
        /** 3.9: stop him talking now. */
        void hush();
        /** 4.0 History: put a past conversation back on screen and in his memory. */
        void resumeConversation(long id, String title, java.util.List<String[]> lines);
        /** 3.9: attach pictures (data: URLs) and ask him about them; he answers out loud. */
        void askAbout(java.util.List<String> dataUrls, String text);
        /** 4.3.1: post a link card (title + picture) into the chat. */
        void postLink(String url, String title);
        /** 4.4: he is talking right now (Live Studio waits for him to finish; the tracker doesn't transcribe him). */
        boolean herSpeaking();
        /** 4.4: a call with him is running. */
        boolean callRunning();
        /** 4.4: end the call (the conversation tracker needs the microphone). */
        void stopCall();
        /** 4.4.13: live, someone in the room spoke to him; he answers with his full brain (context goes to the AI only). */
        void roomTurn(String who, String text, String context);
        /** 4.4.26: a short note from him in the chat (website task progress, approval cards, questions), not spoken. */
        default void postNote(String who, String text) { status(text); }
    }

    private final Activity a;
    private final Host host;
    private final SharedPreferences prefs;
    final Updater updater;
    final Backup backup;
    final RemoteAccess remote;
    final ScreenShare screen;
    final CameraWatcher camera;
    final HazardWatch hazard;
    final GameCoach coach;
    final AppConnector apps;
    final MediaGen media;
    final VoiceGuide guide;
    final VrMode vr;
    final Projection projection;
    /** 3.7: always listening, voice lock, tell any app, default assistant. */
    final Listening listening;
    /** 3.8: security cameras (RTSP / ONVIF / Wyze, Ring through its app) and AI watch. */
    final Cameras cameras;
    /** 3.9: smart glasses (AIXcore glasses as headset, touchpad button, photos and videos). */
    final SmartGlasses glasses;
    private final SelfChange selfChange;
    /** 4.0: autonomous e-commerce store agent (Practice store + real platforms), App links. */
    final StoreHub store;
    /** 4.0: full conversation history and the Ideas & Brainstorms notebook. */
    final HistoryHub history;
    /** 4.0: Creative Studio (templates, Dimension modes 3D-7D, VFX, Movie production). */
    final CreativeStudio studio;
    /** 4.1: post videos to TikTok, Instagram, Facebook, X and more; save videos into the app. */
    final SocialVideos social;
    /** 4.3: Fix-It mode (identify and repair anything, live camera walkthrough). */
    final FixIt fixIt;
    /** 4.3: machine interface (OBD-II, Modbus TCP/RTU, OPC UA check, web HMI). */
    final Machines machines;
    /** 4.3: Offline mode (on-device brain, offline speech, queued web tasks). */
    final Offline offline;
    /** 4.3.1: web search / page reading, the in-app browser he can drive, link cards, Investigate. */
    final WebHub web;
    /** 4.4: reads links he types in chat before he answers ("open that link" opens the newest). */
    final LinkReader links;
    /** 4.4: Live Studio (co-host / solo livestreaming over RTMP, scenes, overlays, viewer prompts). */
    final LiveStudio liveStudio;
    /** 4.4: Conversation tracker ("sit in": transcript, notes, sourced fact-checks). */
    final ConversationTracker tracker;
    /** 4.4.28: World mode (CallVars inside an interactive AI-generated world: Preview offline, Seed-World 1.0). */
    final WorldHub world;

    Features(Activity a, Host host) {
        this.a = a;
        this.host = host;
        this.prefs = host.prefs();
        MirrorView.Source face = new MirrorView.Source() {
            @Override public Bitmap frame(int w, int h) { return host.faceFrame(w, h); }
            @Override public String caption() { return host.captionNow(); }
        };
        updater = new Updater(a);
        backup = new Backup(a, prefs, host.tools(), host::reload);
        remote = new RemoteAccess(a, host);
        screen = new ScreenShare(a, host);
        camera = new CameraWatcher(a);
        hazard = new HazardWatch(a, host, prefs, camera);
        coach = new GameCoach(a, host, screen, camera);
        apps = new AppConnector(a, host.tools());
        listening = new Listening(a, host, apps);
        cameras = new Cameras(a, host, apps);
        glasses = new SmartGlasses(a, host, apps);
        store = new StoreHub(a, host, apps);
        history = new HistoryHub(a, host, host::resumeConversation);
        media = new MediaGen(a, host, prefs);
        studio = new CreativeStudio(a, host, media, store.links);
        social = new SocialVideos(a);
        fixIt = new FixIt(a, host, camera);
        machines = new Machines(a, host);
        offline = new Offline(a, host);
        web = new WebHub(a, host, offline);
        links = new LinkReader(a, host, web.web);
        liveStudio = new LiveStudio(a, host, screen, web::openBrowser);
        tracker = new ConversationTracker(a, host, web.web);
        world = new WorldHub(a, host);
        guide = new VoiceGuide(a, prefs, new VoiceGuide.Actions() {
            @Override public void openSettings() { host.openSettings(); }
            @Override public void openPermissions() { PermissionCenter.review(a); }
            @Override public void recordFace() { host.recordFace(); }
        });
        vr = new VrMode(a, face);
        projection = new Projection(a, face, host);
        selfChange = new SelfChange(a, host.tools());
    }

    /** When the app opens. */
    void onStart() {
        updater.checkOnStart();
        guide.maybeStart();
    }

    boolean cameraBusy() { return camera.running() || liveStudio.cameraBusy(); }

    // ---------- The ⋯ menu ----------

    void moreMenu() {
        String[] items = {
                (screen.running() && !coach.running() ? "Stop sharing my screen" : "Share my screen"),
                (coach.running() ? "Stop game coach" : "Game coach"),
                (hazard.running() ? "Stop watching my surroundings" : "Watch my surroundings"),
                "VR mode (phone headset)",
                (projection.running() ? "Stop showing on the TV" : "Show on a TV / Cast"),
                "Bluetooth headset",
                "Security cameras",
                "Wyze cameras",
                "Smart glasses",
                "Response speed",
                "\uD83D\uDCDA History & ideas",
                "\uD83C\uDFAC Creative Studio",
                "\uD83D\uDED2 My store agent",
                "\uD83D\uDCF2 Social videos (TikTok, Instagram, Facebook, X)",
                "App links",
                "\uD83D\uDD27 Fix-It (identify & repair anything)",
                "\u2699\uFE0F Machines (OBD-II, Modbus, OPC UA, HMI)",
                "\uD83D\uDCF4 Offline mode",
                "AI provider (OpenAI / Gemini)",
                "\uD83C\uDF10 Browser / Agent Browser",
                "\uD83D\uDD0E Investigate (public-source research)",
                (liveStudio.isLive() ? "\uD83D\uDD34 Live Studio (LIVE now)" : "\uD83D\uDD34 Live Studio (stream with him)"),
                (tracker.running() ? "\uD83D\uDCDD Conversation tracker (listening)" : "\uD83D\uDCDD Conversation tracker (sit in)"),
                "\u2691 Report AI output or a problem",
                "\uD83D\uDE42 Face screen (animated face)",
                "\uD83C\uDF0D World mode (step inside an AI world)",
                "Help (spoken)",
        };
        new AlertDialog.Builder(a).setTitle("More").setItems(items, (d, w) -> {
            switch (w) {
                case 0: if (screen.running() && !coach.running()) screen.stop(); else screen.start("Sharing your screen with him", null, null); break;
                case 1: coach.menu(); break;
                case 2: hazard.toggle(); break;
                case 3: vr.start(); break;
                case 4: projection.menu(); break;
                case 5: BluetoothAudio.manage(a, prefs); break;
                case 6: cameras.page(); break;
                case 7: cameras.wyze.page(); break;
                case 8: glasses.page(); break;
                case 9: ResponseSpeed.quickDialog(a, prefs, null); break;
                case 10: history.page(); break;
                case 11: studio.page(); break;
                case 12: store.page(); break;
                case 13: social.page(); break;
                case 14: store.links.page(); break;
                case 15: fixIt.page(); break;
                case 16: machines.page(); break;
                case 17: offline.page(); break;
                case 18: host.openSettings(); break;
                case 19:   // 4.4.26: the plain browser, or the Agent Browser he operates (website tasks, Saved logins)
                    new AlertDialog.Builder(a).setTitle("Browser").setItems(new String[]{"Browser", "Agent Browser (he does website tasks)",
                            "Saved logins"}, (d2, w2) -> {
                        if (w2 == 0) web.browser.open(null);
                        else if (w2 == 1) web.agent.screen.show(null);
                        else LoginVault.manage(a);
                    }).show();
                    break;
                case 20: web.investigate.page(); break;
                case 21: liveStudio.page(); break;
                case 22: if (tracker.running()) tracker.page(); else tracker.start(); break;
                case 23: new AlertDialog.Builder(a).setTitle("Report").setItems(new String[]{"Report his last reply", "Report a problem with the app", "My reports"},
                        (d2, w2) -> { if (w2 == 0) host.reportLastReply(); else if (w2 == 1) AiReport.problem(a); else AiReport.showLog(a); }).show(); break;
                case 24: FaceScreen.openCurrent(); break;   // 4.4.18
                case 25: world.open(); break;               // 4.4.28
                default: guide.speakHelp(VoiceGuide.HELP_OVERVIEW);
            }
        }).show();
    }

    // ---------- Settings section; returns what Save should do ----------

    Runnable settingsSection(LinearLayout form) {
        Runnable saveListening = listening.settingsSection(form);
        Runnable saveWeb = web.settingsSection(form);
        Runnable saveWorld = world.settingsSection(form);   // 4.4.28: Settings > World
        Ui.header(form, "Live Studio and conversation tracker (4.4)");
        Ui.note(form, "Live Studio streams you and him (or him alone) to TikTok, Instagram, Facebook, X, YouTube, Twitch, Kick or any RTMP "
                + "server with your stream keys, takes viewers' questions, and records to the phone. The conversation tracker sits in on a "
                + "real conversation, keeps notes and fact-checks claims with sources (get everyone's consent first).");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Live Studio", 0xFFFF3B30, v -> liveStudio.page()),
                Ui.pill(a, "Conversation tracker", 0xFF2D7FF9, v -> { if (tracker.running()) tracker.page(); else tracker.start(); })));
        Ui.header(form, "Fix-It, machines and offline (4.3)");
        Ui.note(form, "Fix-It identifies and helps repair anything from a scan or photo. Machines reads cars and industrial machines "
                + "through adapters (read-only unless you authorize a machine). Offline mode runs a small AI on the phone when there's no internet.");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Fix-It", 0xFF2D7FF9, v -> fixIt.page()),
                Ui.pill(a, "Machines", 0xFF2D7FF9, v -> machines.page()),
                Ui.pill(a, "Offline mode", 0xFF2D7FF9, v -> offline.page())));
        Ui.header(form, "Store agent");
        Ui.note(form, "Runs your online store (starts on the built-in Practice store: no real money or customers). Daily check, approvals, reports, voice guide.");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "My store agent", 0xFF2D7FF9, v -> store.page()), Ui.pill(a, "App links", 0xFF8E8E93, v -> store.links.page())));
        cameras.settingsSection(form);
        glasses.settingsSection(form);
        Ui.header(form, "About, permissions and updates");
        Ui.note(form, "Version " + Updater.version(a) + (updater.fromPlay() ? " from Google Play." : " (not from Google Play; updates come from GitHub releases)."));
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Review permissions", 0xFF2D7FF9, v -> PermissionCenter.review(a)),
                Ui.pill(a, "Check for updates", 0xFF34C759, v -> updater.checkNow())));
        AiReport.settingsSection(a, form);   // 4.4.3: Reports log and Report a problem (About)

        Ui.header(form, "Backup");
        Ui.note(form, "His workspace, memory, face and settings in one .zip. Tokens, passwords and keys are never included.");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Export / import", 0xFF2D7FF9, v -> backup.menu()),
                Ui.pill(a, "Source code .zip", 0xFF8E8E93, v -> backup.openSourceZip())));

        Ui.header(form, "Remote machines (SSH)");
        Ui.note(form, "Your own computers. He shows every command and runs it only when you tap Run.");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Remote machines", 0xFF2D7FF9, v -> remote.manage())));

        Ui.header(form, "AI video & music (Replicate)");
        Ui.note(form, "Songs, short videos and music videos on your own Replicate account (replicate.com/account/api-tokens). "
                + "He asks before every generation because each one uses your Replicate credits. The token is stored encrypted.");
        EditText token = Ui.field(form, "Replicate API token", SecureStore.replicateToken(a), true);
        EditText music = Ui.field(form, "Music model", prefs.getString("replicate_music_model", MediaGen.DEFAULT_MUSIC), false);
        EditText video = Ui.field(form, "Video model", prefs.getString("replicate_video_model", MediaGen.DEFAULT_VIDEO), false);

        Ui.header(form, "Bluetooth");
        form.addView(Ui.buttonRow(a, Ui.pill(a, "Bluetooth headset", 0xFF2D7FF9, v -> BluetoothAudio.manage(a, prefs))));

        Ui.header(form, "Setup and help");
        form.addView(Ui.buttonRow(a,
                Ui.pill(a, "Setup walkthrough", 0xFF2D7FF9, v -> guide.start()),
                Ui.pill(a, "Help", 0xFF8E8E93, v -> guide.speakHelp(VoiceGuide.HELP_OVERVIEW))));

        return () -> {
            saveListening.run();
            saveWeb.run();
            saveWorld.run();
            SecureStore.get(a).edit().putString("replicate_token", token.getText().toString().trim()).apply();
            prefs.edit().putString("replicate_music_model", music.getText().toString().trim())
                    .putString("replicate_video_model", video.getText().toString().trim()).apply();
        };
    }

    // ---------- Results and permissions ----------

    boolean onActivityResult(int request, int result, Intent data) {
        return backup.onResult(request, result, data) || screen.onResult(request, result, data) || listening.onResult(request, result, data)
                || store.onResult(request, result, data) || studio.onResult(request, result, data)
                || social.onResult(request, result, data)
                || fixIt.onResult(request, result, data) || offline.onResult(request, result, data)
                || glasses.onResult(request, result, data)
                || liveStudio.onResult(request, result, data)   // 4.4.11: Google's account sheet for YouTube linking
                || web.agentResult(request, result, data)       // 4.4.26: the Agent Browser's file picker
                || world.onResult(request, result, data)         // 4.4.28: World mode's first-frame picture
                || request == Updater.REQUEST;
    }

    void onDestroy() {
        world.release();
        liveStudio.release();
        tracker.release();
        web.release();
        fixIt.release();
        offline.release();
        store.release();
        history.release();
        studio.release();
        social.release();
        glasses.release();
        cameras.release();
        hazard.stop();
        coach.stop();
        if (screen.running()) screen.stop();
        projection.release();
        vr.stop();
        guide.release();
        updater.release();
        ScreenShareService.listener = null;
    }

    // ---------- AI tools ----------

    void schema(JSONArray t) throws Exception {
        t.put(fn("app_help", "Explain how to use a feature of this app, out loud. Use when the user says help or asks how something works.",
                props("topic", str("Feature, like screen sharing, game coach, hazard, VR, TV, bluetooth, backup, remote, music, apps, updates, permissions, cameras, wyze, ring; empty for an overview")),
                (String[]) null));
        t.put(fn("start_mode", "Start or stop a mode for the user: screen_share, game_coach, watch_surroundings, vr, tv. The phone shows its own consent screens.",
                props("mode", str("screen_share, game_coach, watch_surroundings, vr, tv, cameras (the Cameras page), wyze (the Wyze page), glasses (the Smart glasses page), store (the store agent), app_links, history, studio, social (Social videos: post to TikTok/Instagram/Facebook/X, save videos), fixit, machines, offline, browser (the in-app web browser), agent_browser (the Agent Browser he operates; stop ends its task), investigate (Investigate case files), world (World mode screen; stop leaves the world), live_studio (Live Studio livestreaming; stop asks the user to confirm ending) or tracker (Conversation tracker; shows a consent reminder)"), "stop", bool("True to stop it")), "mode"));
        t.put(fn("look_at_screen", "Look at the user's shared phone screen right now (only while they share it) and answer a question about it.",
                props("question", str("What to look for")), (String[]) null));
        t.put(fn("list_remote_machines", "The user's own machines you can reach over SSH (names and addresses).", props(), (String[]) null));
        t.put(fn("remote_run", "Run a shell command on one of the user's machines over SSH. The user sees the exact command on screen and must tap Run "
                        + "every time; say what you'll run first. Summarize the output briefly; don't read it all.",
                props("machine", str("Machine name from list_remote_machines"), "command", str("The exact command")), "machine", "command"));
        t.put(fn("make_song", "Generate a song with the user's Replicate account (uses their Replicate credits; they approve on screen).",
                props("prompt", str("Style, mood, instruments, tempo"), "seconds", num("Length, 4 to 30")), "prompt"));
        t.put(fn("post_video", "Open TikTok, Instagram (Reels or Story), Facebook, X, YouTube, Snapchat, Threads or WhatsApp with one of the user's saved "
                        + "Social videos loaded in its post screen; the user finishes and taps Post there. Ask which platform first.",
                props("platform", str("tiktok, instagram, instagram story, facebook, x, youtube, snapchat, threads, whatsapp or other"),
                        "file", str("File name from Social videos; empty for the newest"), "caption", str("Caption to copy for pasting, optional")), "platform"));
        t.put(fn("make_video", "Generate a short AI video with the user's Replicate account (uses their credits; they approve on screen; takes minutes).",
                props("prompt", str("What happens in the video")), "prompt"));
        t.put(fn("make_music_video", "Generate a song and a video and play them together (two paid Replicate generations; they approve on screen).",
                props("video_prompt", str("What the video shows"), "song_prompt", str("The music, optional"), "seconds", num("Song length, 4 to 30")),
                "video_prompt"));
        t.put(fn("bluetooth_audio", "List paired Bluetooth devices, or move call audio to the Bluetooth headset, the speaker or the phone earpiece. "
                        + "When the user asked for the switch themselves, that is their yes; otherwise ask first.",
                props("action", str("list, headset, speaker or phone"), "confirmed", bool("True when the user asked for or agreed to the switch")),
                "action"));
        t.put(fn("list_apps", "Names of the apps on the phone that can be opened.", props(), (String[]) null));
        t.put(fn("open_app", "Open an installed app by name. Ask first, then call with confirmed=true.",
                props("name", str("App name, like CapCut or Spotify"), "confirmed", bool("True only after the user said yes")), "name", "confirmed"));
        t.put(fn("send_to_app", "Send a workspace file (video, song, image, text file) or some text to another app, like CapCut, or to the share "
                        + "sheet if it isn't installed. Ask first, then call with confirmed=true.",
                props("app", str("App name, optional"), "path", str("Workspace file, like media/generated/video-1.mp4"),
                        "text", str("Text to send, optional"), "confirmed", bool("True only after the user said yes")), "confirmed"));
        t.put(fn("play_store_page", "Open Google Play for an app that isn't installed. Ask first, then call with confirmed=true.",
                props("name", str("App name or package"), "confirmed", bool("True only after the user said yes")), "name", "confirmed"));
        listening.schema(t);
        cameras.schema(t);
        glasses.schema(t);
        store.schema(t);
        history.schema(t);
        studio.schema(t);
        web.schema(t);
        liveStudio.schema(t);
        tracker.schema(t);
        fixIt.schema(t);
        machines.schema(t);
        offline.schema(t);
        world.schema(t);   // 4.4.28: world_open / _create / _move / _look / _change / _guide / _see / _control
        // 4.4.3: only offered when the user configured their own repo in Settings (no default repo).
        if (SelfChange.configured(a)) t.put(fn("propose_self_change", "Propose a change to your own source code (repo " + SelfChange.repo(a) + ", the user's own) as a new branch and a DRAFT pull "
                        + "request. Only when the user asks you to improve yourself. Describe the change and get a yes in the call, then call with "
                        + "confirmed=true; the user approves it again on screen. Give full new contents for each file. Never touch workflows or keystores.",
                props("title", str("Pull request title"), "summary", str("What changes and why"),
                        "files", new JSONObject().put("type", "array").put("description", "Files to create or replace")
                                .put("items", new JSONObject().put("type", "object").put("properties", props(
                                        "path", str("Path in the repo, like android/app/src/main/assets/knowledge.md"),
                                        "content", str("The complete new file content"))).put("required", new JSONArray().put("path").put("content"))),
                        "confirmed", bool("True only after the user said yes")),
                "title", "files", "confirmed"));
    }

    /** Runs one of the 3.6 tools; null when the name isn't ours. */
    String run(String name, JSONObject a) throws Exception {
        switch (name) {
            case "app_help": return VoiceGuide.help(a.optString("topic", "")) + " (Say this in your own words, briefly.)";
            case "start_mode": return mode(a.optString("mode"), a.optBoolean("stop", false));
            case "look_at_screen": return screen.look(a.optString("question", ""));
            case "list_remote_machines": return remote.describeHosts();
            case "remote_run": return remote.run(a.optString("machine", ""), a.optString("command", ""));
            case "make_song": return media.song(a.getString("prompt"), a.optInt("seconds", 15));
            case "post_video": return social.toolPost(a.optString("platform", ""), a.optString("file", ""), a.optString("caption", ""));
            case "make_video": return media.video(a.getString("prompt"));
            case "make_music_video": return media.musicVideo(a.getString("video_prompt"), a.optString("song_prompt", ""), a.optInt("seconds", 10));
            case "bluetooth_audio": return bluetooth(a.optString("action", "list"), a.optBoolean("confirmed", false));
            case "list_apps": return apps.installedList();
            case "open_app": return apps.open(a.getString("name"), a.optBoolean("confirmed", false));
            case "send_to_app": return apps.send(a.optString("app", ""), a.optString("path", ""), a.optString("text", ""), a.optBoolean("confirmed", false));
            case "play_store_page": return apps.playStore(a.getString("name"), a.optBoolean("confirmed", false));
            case "propose_self_change": return selfChange.propose(a);
            default: {
                String r = world.run(name, a);   // 4.4.28
                if (r == null) r = web.run(name, a);
                if (r == null) r = liveStudio.run(name, a);
                if (r == null) r = tracker.run(name, a);
                if (r == null) r = fixIt.run(name, a);
                if (r == null) r = machines.run(name, a);
                if (r == null) r = offline.run(name, a);
                if (r == null) r = store.run(name, a);
                if (r == null) r = history.run(name, a);
                if (r == null) r = studio.run(name, a);
                if (r == null) r = cameras.run(name, a);
                if (r == null) r = glasses.run(name, a);
                return r != null ? r : listening.run(name, a);
            }
        }
    }

    private String bluetooth(String action, boolean confirmed) {
        if (!BluetoothAudio.allowed(a)) {
            PermissionCenter.ensure(a, new String[]{"android.permission.BLUETOOTH_CONNECT"}, () -> host.status("Bluetooth allowed"), null);
            return "Android is asking the user to allow Nearby devices (Bluetooth). Ask them to tap Allow, then try again.";
        }
        if ("list".equalsIgnoreCase(action)) return BluetoothAudio.pairedList(a);
        if (!confirmed) return "Not switched. Ask the user first, then call again with confirmed=true.";
        return BluetoothAudio.route(a, prefs, action);
    }

    private String mode(String mode, boolean stop) {
        String m = mode == null ? "" : mode.toLowerCase(java.util.Locale.ROOT);
        a.runOnUiThread(() -> {
            switch (m) {
                case "screen_share":
                    if (stop) { if (screen.running()) screen.stop(); }
                    else screen.start("Sharing your screen with him", null, null);
                    break;
                case "game_coach": if (stop) coach.stop(); else coach.menu(); break;
                case "watch_surroundings": if (stop) hazard.stop(); else if (!hazard.running()) hazard.toggle(); break;
                case "vr": if (stop) vr.stop(); else vr.start(); break;
                case "tv": if (stop) projection.stop(); else projection.menu(); break;
                case "cameras": if (stop) cameras.watch.stopAll(); else cameras.page(); break;
                case "wyze": if (!stop) cameras.wyze.page(); break;
                case "glasses": if (!stop) glasses.page(); break;
                case "store": if (!stop) store.page(); break;
                case "app_links": if (!stop) store.links.page(); break;
                case "history": if (!stop) history.page(); break;
                case "studio": if (!stop) studio.page(); break;
                case "social": if (!stop) social.page(); break;
                case "fixit": case "fix_it": if (stop) fixIt.stopWalk(); else fixIt.page(); break;
                case "machines": if (!stop) machines.page(); break;
                case "offline": if (!stop) offline.page(); break;
                case "browser": if (!stop) web.browser.open(null); break;
                case "agent_browser": if (stop) web.agent.control("stop"); else web.agent.screen.show(null); break;
                case "investigate": if (!stop) web.investigate.page(); break;
                case "world": case "world_mode": if (stop) { world.exitWorld("CallVars"); world.screen.close(); } else world.open(); break;
                case "live_studio": case "studio_live": case "livestream": if (stop) liveStudio.confirmStop(); else liveStudio.page(); break;
                case "tracker": case "conversation_tracker": case "sit_in": if (stop) tracker.stop(); else tracker.start(); break;
                default: break;
            }
        });
        return stop ? "Stopped " + m + "." : "Started " + m + "; the phone shows a screen for the user to confirm or choose.";
    }

    /** 3.9: spoken commands handled on the phone first (work without an AI key). His reply, or null. */
    String intercept(String heard) {
        String h = heard == null ? "" : heard.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        if (h.split(" ").length <= 8 && h.matches(".*\\b(show|open|see|pull up|bring up)\\b.*\\bwyze\\b.*")) {
            a.runOnUiThread(cameras.wyze::page);
            return "Here are your Wyze cameras.";
        }
        String wd = world.intercept(heard);   // 4.4.28: "open world mode"; while in the world: walk / turn / make it night
        if (wd != null) return wd;
        String ab = web.agent.intercept(heard);   // 4.4.26: approve / deny, a spoken 2FA code, pause / stop the website task
        if (ab != null) return ab;
        String ls = liveStudio.intercept(heard);   // 4.4: studio commands first while it's open or live
        if (ls != null) return ls;
        String tr = tracker.intercept(h);
        if (tr != null) return tr;
        String lk = links.intercept(h, web::openBrowser);
        if (lk != null) return lk;
        String wb = web.intercept(heard);
        if (wb != null) return wb;
        String st = store.intercept(heard == null ? "" : heard.toLowerCase(java.util.Locale.ROOT).replace("\u2019", "'"));
        if (st != null) return st;
        String hi = history.intercept(heard == null ? "" : heard.toLowerCase(java.util.Locale.ROOT).replace("\u2019", "'"));
        if (hi != null) return hi;
        String cs = studio.intercept(heard == null ? "" : heard.toLowerCase(java.util.Locale.ROOT));
        if (cs != null) return cs;
        return listening.intercept(heard);
    }

    /** 4.0: opens the screen a notification points at. True when handled. */
    boolean openFromIntent(android.content.Intent i) {
        String page = i.getStringExtra(StorePolicy.EXTRA_OPEN);
        if (page == null) return false;
        i.removeExtra(StorePolicy.EXTRA_OPEN);
        a.getWindow().getDecorView().post(() -> store.open(page));
        return true;
    }

    /** Added to his instructions every turn. */
    String promptNote() {
        StringBuilder sb = new StringBuilder(" Newer abilities: see the user's screen when they share it, coach games, warn about dangers "
                + "around them, VR and TV modes, run commands on their own machines over SSH, make songs and videos with their Replicate "
                + "account, open other apps and send them files, switch call audio to Bluetooth, and propose changes to your own code. "
                + "When the user says help or asks how something works, use app_help. ");
        sb.append("Running commands on their machines, generating paid media, opening or sending to other apps, and proposing code "
                + "changes always need the user's yes first; for SSH, paid media and code changes they also tap to approve on screen. ");
        sb.append(screen.promptNote());
        sb.append(listening.promptNote());
        sb.append(cameras.promptNote());
        sb.append(glasses.promptNote());
        sb.append(store.promptNote());
        sb.append(history.promptNote());
        sb.append(studio.promptNote());
        sb.append(web.promptNote());
        sb.append(liveStudio.promptNote());
        sb.append(tracker.promptNote());
        sb.append(" Links he types in chat are opened and read for you automatically before you answer (pages, YouTube title/description/"
                + "transcript when available, pictures as images); if he says \"open that link\" it opens in the in-app browser.");
        sb.append(fixIt.promptNote());
        sb.append(machines.promptNote());
        sb.append(offline.promptNote());
        sb.append(world.promptNote());   // 4.4.28
        if (hazard.running()) sb.append(" Watch my surroundings is on: hazard warnings are spoken automatically.");
        if (coach.running()) sb.append(" Game coach is on: you give tips automatically, and you can still hear the user while their game is in front; keep chat short.");
        return sb.toString();
    }
}
