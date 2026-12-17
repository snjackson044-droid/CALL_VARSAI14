package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Voice-guided setup: a spoken first-run walkthrough (AI key, voice, permissions, face clips) the user moves
 * through by saying "next", "repeat" or "skip" (or tapping), plus spoken help for every feature.
 */
final class VoiceGuide {
    interface Actions {
        void openSettings();
        void openPermissions();
        void recordFace();
    }

    private static final String[][] STEPS = {
            {"Welcome", "Hi! I'll walk you through setup. Say next to go on, repeat to hear a step again, or skip to jump ahead. "
                    + "You can say help any time during a call and I'll explain how things work.", ""},
            {"Your AI key", "First, the AI key. In Settings, under AI service, paste an OpenAI-compatible API key. Without it I can "
                    + "only take turns and can't see, draw or use tools. Say do it to open Settings, or next.", "settings"},
            {"My voice", "Next, my voice. In Settings, under Voice and name, pick a voice and tap Test the voice. The AI voices sound "
                    + "the most natural. Say do it to open Settings, or next.", "settings"},
            {"Permissions", "Now permissions. I only ask for each one the first time a feature needs it, and you can review all of "
                    + "them in Settings, Review permissions. Say do it to open that page, or next.", "permissions"},
            {"Your face", "Last, my face. Record two ten-second selfie clips, one listening and one talking, and I'll use them as my "
                    + "live face. Or use a photo from the Face button. Say do it to record now, or next.", "face"},
            {"All set", "That's it. Tap Call to talk to me. The three dots button at the top has screen sharing, the game coach, "
                    + "watch my surroundings, VR mode and showing me on a TV.", ""},
    };

    static final String HELP_OVERVIEW = "Here's what I can do. Tap Call and just talk. Ask me to write code, check the weather, read "
            + "your calendar or email, use GitHub, draw pictures, or look through the camera. The three dots menu has: share my "
            + "screen, game coach, watch my surroundings, VR mode, show me on a TV or Chromecast, Bluetooth, security cameras, Wyze cameras, smart glasses, response speed, history and ideas, Creative Studio, my store agent, app links, Fix-It, machines, offline mode, the web browser, Investigate, Live Studio, the conversation tracker, World mode, and help. I can also search the web, send you links in the chat, and do things on websites for you in the Agent Browser, asking you before anything gets submitted. In "
            + "Settings you'll find permissions, check for updates, backup and import, remote machines, AI video and music, Mic test and "
            + "Copy diagnostics for when I'm not hearing you, and Keys, where you back up, restore or import all your keys with one PIN. "
            + "Ask me for help with any one of those and I'll explain it.";

    static String help(String topic) {
        String t = topic == null ? "" : topic.toLowerCase(Locale.ROOT);
        // 4.4.28: World mode.
        if (t.contains("world") || t.contains("seed") || t.contains("abot"))
            return "World mode: three dots, World mode, or just say open world mode. Describe a world, or pick a picture as its "
                    + "first frame, choose first or third person, and tap Create world. Hold the arrow pad to walk, drag on the picture "
                    + "to look around, type a change like make it night or add a red ball, or turn on Path and drag an object to where it "
                    + "should go. Reset goes back to the start, Snapshot saves the picture, and What do you see has me look and tell you. "
                    + "I can do all of it myself too: tell me walk forward, turn left, make it rain, or what do you see. Right now the "
                    + "Preview world runs on this phone for free. With your fal key, Auto uses Abot World on fal, a live world you walk "
                    + "and look around in. It costs about seven and a half cents a minute while it's open, so I ask before starting one, "
                    + "the World screen shows the running cost, and it stops by itself at the cap in Settings, World, five minutes unless "
                    + "you change it. ByteDance's Seed-World is invite-only: once you have access, paste the Ark API key in Settings, "
                    + "World. Seed-World bills each world and each session of up to a minute, so I ask before building one too.";
        // 4.4.26: the Agent Browser.
        if (t.contains("agent browser") || t.contains("browser operator") || t.contains("website task") || t.contains("saved login")
                || t.contains("operate") || t.contains("approval") || t.contains("coder") || (t.contains("browser") && t.contains("agent")))
            return "Agent Browser: just tell me, go to a website and do something, like go to indeed dot com and apply for the "
                    + "warehouse job, or sign in to my account and update my address. I open it in the Agent Browser and click, type and "
                    + "scroll like a person while you watch. Tap Pause, Take over or Stop any time, or tap the page yourself, and switch "
                    + "Desktop or Mobile site with one button. I always ask first before I sign in, submit, pay, send or post, commit or "
                    + "merge on GitHub, or delete or change an account: you get a card with exactly what I'll do, and you tap Approve or "
                    + "Deny, or just say approve or deny. Add Saved logins with the Logins button or in Settings, Web. They stay "
                    + "encrypted on this phone, I fill them into that site only, and I never see the password. For a 2FA code I ask you, "
                    + "and you can say it or type it. I keep talking with you while the task runs, and I only work inside CallVars, "
                    + "not your other apps.";
        // 4.4.25: the realistic Simli face and hologram mode.
        if (t.contains("hologram") || t.contains("holo") || t.contains("simli") || t.contains("realistic face") || t.contains("mirror the face") || t.contains("flip the face"))
            return "Face: Settings, Face. Realistic, Simli, turns my own voice into a lifelike, lip-synced video face; my voice and brain "
                    + "stay the same. Paste a Simli API key from app.simli.com and pick Realistic, Simli. Fred is my default face, or "
                    + "paste another face ID. The free tier is 50 minutes a month, and it only connects while we talk, on the Face screen "
                    + "or in hologram mode. With no key or if Simli doesn't answer, you see my layered face with a short note. Hologram "
                    + "mode, in the same place or the Holo button on the Face screen, makes the screen pure black with no buttons and just "
                    + "my face, bright and centred, and keeps the screen on, for holographic displays where black is clear. Turn on Mirror "
                    + "if your display flips the picture. Long-press or press Back to leave it.";
        // 4.4.17: agent levels and how he understands what you mean.
        if (t.contains("level") || t.contains("agent") || t.contains("understand") || t.contains("slang") || t.contains("gpt") || t.contains("brain") || t.contains("model"))
            return "Agent levels: Settings, Agent levels. I sort each thing you say into a level. Level 1, Quick: small talk and simple "
                    + "facts, on a small fast model. Level 2, Main: normal conversation on GPT-4o, and I read slang, half sentences, "
                    + "run-ons and words the phone misheard for what you mean, not just the exact words. Level 3, Specialists: messages, "
                    + "calls, email and calendar, live streaming, your car and machines, lookups, code, cameras and your store, each with "
                    + "its own tools. Level 4, Deep think: multi-step, unclear or high-stakes things like money, codes, addresses or "
                    + "passwords get a plan first and a check before I answer, so those take a little longer. Auto picks the level; you "
                    + "can cap it at 1, 2 or 3 to keep costs down, and turn on Show the level used in History. Bigger levels cost more on "
                    + "your AI key.";
        // 4.4: Live Studio, the conversation tracker, links in chat.
        if (t.contains("live studio") || t.contains("stream") || t.contains("go live") || t.contains("rtmp") || t.contains("co-host") || t.contains("cohost"))
            return "Live Studio: three dots, Live Studio. Add a stream key under Destinations: TikTok, Instagram, Facebook, X, YouTube, Twitch, "
                    + "Kick, or any RTMP server, up to three at once. Each one has a Where to get my key button. Pick a scene: just me, split "
                    + "screen with your camera, picture in picture, your screen with me in the corner, or be right back. Tap Go live. My voice "
                    + "goes straight into the stream. Connect chat, Twitch or YouTube directly, or any other platform through the Chat window, "
                    + "and I'll answer viewers' questions: automatically, only the ones you tap, or only when they mention me. I never read "
                    + "slurs or personal info aloud. Say take the next question, switch to split screen, mute yourself, or end the stream. "
                    + "Solo mode lets me host alone on your topic with a time limit. TikTok, Instagram and X only give stream keys to some accounts.";
        if (t.contains("tracker") || t.contains("sit in") || t.contains("meeting notes") || t.contains("fact check") || t.contains("fact-check"))
            return "Conversation tracker: three dots, Conversation tracker, or say sit in on this conversation. After everyone agrees, I listen, "
                    + "write it down, keep notes on topics, decisions, action items and open questions, and check facts on the web with sources. "
                    + "I stay quiet unless you say Call Vars, what do you think, or you turn on Speak up, and then only for a solid, sourced "
                    + "correction. When you stop, the notes and a summary are saved in History. Recording laws differ by state, so always ask first.";
        if (t.contains("link") && !t.contains("app link"))
            return "Links: paste a link in the chat and I read it before I answer: the page, a YouTube video's title, description and "
                    + "transcript when YouTube has captions, or a picture. Say open that link and it opens in the browser.";
        // 4.3.1: browsing the internet, links in chat, Investigate.
        if (t.contains("investigat") || t.contains("case file") || t.contains("background") || t.contains("scam") || t.contains("detective") || t.contains("look into"))
            return "Investigate: three dots, Investigate, or just ask me to look into a business, website, phone number, email, picture, "
                    + "a person, or whether something's a scam. I search public sources, read the pages, check how old a website's domain "
                    + "is, and save a case file where every finding has its source link, how sure I am, what doesn't add up, and what to "
                    + "check next. You can share or export it. Public information only: I don't hack, guess passwords, get into accounts, "
                    + "pretend to be someone, recognize faces or track anyone's location, and I won't help stalk anyone. For a person I'll "
                    + "ask what it's for. It can't be used to screen someone for a job, housing, credit or insurance, and it isn't a "
                    + "licensed private investigator. Lots of people share names, so I tell you when I'm not sure it's the same person.";
        if (t.contains("browser") || t.contains("browse") || t.contains("web") || t.contains("internet") || t.contains("search") || t.contains("sign in to a site"))
            return "Browsing: I can search the web and read pages to answer you, and I cite the links. Three dots, Browser, or say open the "
                    + "browser, for a full web browser with back, forward, reload, open in Chrome and share. I can use sites in it for you: "
                    + "read, click, type and scroll. Sign in to sites yourself right there and you stay signed in. Before I click anything "
                    + "that buys, pays, sends, posts, deletes, subscribes or confirms, you get a yes or no on screen, and I never type "
                    + "passwords or card numbers; you type those. Search works with no key; a Brave or Google search key in Settings, Web, "
                    + "makes it steadier, and with both I search Brave and Google at the same time and combine the results. I can "
                    + "also stick to recent pages, one website, pictures, or newest first.";
        if (t.contains("link") || t.contains("video in chat") || t.contains("preview"))
            return "Links in chat: when you type to me, I can send links. Tap one to open it in the in-app browser, or press and hold for "
                    + "Chrome, copy or share. Pictures show right in the chat, YouTube links show a thumbnail you tap to play, video files "
                    + "play right in the chat, and other links get a little preview card. On calls I never read links out loud; I put "
                    + "them in the chat for you.";
        // 4.3: Gemini, Fix-It, machines, offline mode, sound check.
        if (t.contains("gemini") || t.contains("provider"))
            return "Gemini: Settings, AI service, pick Google Gemini and paste a free key from aistudio.google.com. I think, see pictures and hear "
                    + "your calls through Gemini, and I talk with the phone's own voice. Drawing pictures still needs an OpenAI key.";
        if (t.contains("fix") || t.contains("repair") || t.contains("troubleshoot") || t.contains("barcode") || t.contains("nameplate"))
            return "Fix-It: three dots, Fix-It. Scan the barcode or QR code, photograph the label or the item, and tell me what's wrong. I work out "
                    + "the exact model when I can, explain how it works and what the fault codes mean, and give steps, parts, tools and manual "
                    + "searches. Live walkthrough looks through the back camera every few seconds and talks you through it; it costs a little per "
                    + "picture and asks first. Always power off or lock it out before you work on anything.";
        if (t.contains("machine") || t.contains("obd") || t.contains("modbus") || t.contains("opc") || t.contains("plc") || t.contains("hmi"))
            return "Machines: three dots, Machines. Add your car's Bluetooth OBD-II adapter, a Modbus TCP or USB Modbus RTU device, an OPC UA "
                    + "server, or a machine's web page. I can read values and explain them. Everything is read-only unless you turn on I'm "
                    + "authorized to control this machine, and every change still asks you on screen first.";
        if (t.contains("offline") || t.contains("no internet") || t.contains("on-device") || t.contains("on device"))
            return "Offline mode: three dots, Offline mode. Download a small AI model once over Wi-Fi, and when there's no internet I answer "
                    + "on the phone. Anything that needs the web, like email or GitHub, I save and do as soon as we're back online, and I tell you.";
        // 4.4.1: mic test, diagnostics, key backup.
        if (t.contains("mic test") || t.contains("hear me") || t.contains("hearing me") || t.contains("doesn't hear") || t.contains("not hear")
                || t.contains("diagnostic") || t.contains("microphone") || t.contains("mic "))
            return "Mic test: tap the mic button on the call screen, or Settings, Microphone and diagnostics, Mic test. Talk for three seconds. "
                    + "It shows the level while you talk, plays the recording back, writes it down, and tells you which microphone and which "
                    + "recognizer worked. On a call, the bar at the bottom moves when I hear you, and the Heard line shows what I wrote down. "
                    + "If something's still wrong, tap Copy diagnostics and paste it to whoever is helping you. It has no keys in it.";
        if (t.contains("back up key") || t.contains("backup key") || t.contains("key backup") || t.contains("restore") || t.contains("import key")
                || t.contains("keys again") || t.contains("lost my keys") || t.contains("lose my keys") || t.contains("my keys"))
            return "Keys: Settings, Keys, Back up keys. Pick a PIN, and I save every API key, stream key and setting in one locked file in "
                    + "Documents, CallVarsAI, and keep it up to date whenever a key changes. After a reinstall, open the app and tap Restore my "
                    + "keys, pick the file if I ask, and enter the PIN. Import keys also takes a simple list like OPENAI_API_KEY equals your key, "
                    + "from a file or the clipboard. I only ever show the last four characters of a key.";
        if (t.contains("sound check") || t.contains("volume") || t.contains("can't hear") || t.contains("quiet") || t.contains("microphone"))
            return "Sound check: Settings, Volume, Sound check. It plays a test line the way my chat replies play, shows your volume levels "
                    + "with a Raise volumes button, and a live meter so you can see if the microphone hears you.";
        // 4.0: Creative Studio and History.
        if (t.contains("studio") || t.contains("movie") || t.contains("trailer") || t.contains("vfx") || t.contains("dimension") || t.matches(".*\\b[3-7] ?d\\b.*"))
            return CreativeStudio.HONEST + " " + CreativeStudio.COST_NOTE + " Open it from the three dots, Creative Studio, and tap Guide me.";
        if (t.contains("history") || t.contains("idea") || t.contains("brainstorm") || t.contains("past conversation"))
            return "History: three dots, History and ideas. Every conversation is saved on this phone with its date and title. Search, pin, star and tag them, "
                    + "resume any one, and export or share. Say save this idea to put something in your Ideas and Brainstorms notebook, or ask what did we brainstorm yesterday.";
        // 4.0: store agent, store keys, app links.
        if (t.contains("key") && (t.contains("shopify") || t.contains("amazon") || t.contains("ebay") || t.contains("etsy") || t.contains("woo")
                || t.contains("square") || t.contains("bigcommerce") || t.contains("wix") || t.contains("walmart"))) return StorePlatforms.keyHelp(t);
        if (t.contains("store") || t.contains("shop") || t.contains("approval") || t.contains("orders") || t.contains("inventory"))
            return "Store agent: three dots, My store agent. It starts on the Practice store, with sample products, orders and customers and no real "
                    + "money. Every day it checks orders, payments, stock, customer questions and sales, then writes your report. It answers routine "
                    + "questions and improves listings on its own, and asks your approval before refunds, buying stock, big price changes or "
                    + "anything with money. Tap Guide me and I'll walk you through it, or Open my store when you're ready for a real one.";
        if (t.contains("app link") || t.contains("chime") || t.contains("pin")) return AppLinks.HONESTY + " " + AppLinks.PAYMENTS_NOTE;
        // 3.9: smart glasses, Wyze sign-in, response speed.
        if (t.contains("glasses") || t.contains("aixcore")) return SmartGlasses.HELP;
        if (t.contains("wyze") && (t.contains("sign") || t.contains("login") || t.contains("api"))) return Wyze.SIGN_IN_HELP;
        if (t.contains("speed") || t.contains("slow") || t.contains("fast") || t.contains("response") || t.contains("interrupt"))
            return "Response speed: Settings, Response speed, or the lightning button on the call screen. Fast waits about a third of "
                    + "a second after you stop talking, keeps my replies to two sentences and uses a quicker model. Balanced waits half a "
                    + "second, Thorough almost a second and lets me say more. You can also slide the wait time, change how fast I talk, "
                    + "let me start talking at my first sentence, and turn interrupting me by talking on or off.";
        // 3.8: security cameras.
        if (t.contains("wyze")) return Cameras.WYZE_HELP;
        if (t.matches(".*\\bring\\b.*")) return Cameras.RING_HELP;
        if (t.contains("security") || t.contains("cameras") || t.contains("rtsp") || t.contains("onvif") || t.contains("cctv")
                || (t.contains("camera") && !t.contains("surround") && !t.contains("phone"))) return Cameras.HELP;
        if (t.contains("screen") && !t.contains("tv")) return "Screen sharing: open the three dots menu and pick Share my screen. Android asks "
                + "for your consent every time. A notification and a red bar show while it's on; tap Stop on either. I glance at your "
                + "screen every few seconds so I can help with what you're looking at.";
        if (t.contains("game") || t.contains("coach")) return "Game coach: three dots, Game coach. For a phone game I watch through screen "
                + "sharing; for a console, point the back camera at the TV. I give short tips by voice and never touch the game.";
        if (t.contains("surround") || t.contains("hazard") || t.contains("danger") || t.contains("watch")) return "Watch my surroundings: three "
                + "dots, Watch my surroundings. I look through the back camera every few seconds and warn you out loud with a buzz about "
                + "traffic, stairs, fire or obstacles. It's not a safety device, so keep looking where you go. Tap Stop on the bar to end it.";
        if (t.contains("vr") || t.contains("quest") || t.contains("headset") && !t.contains("bluetooth")) return "VR mode: three dots, VR mode. "
                + "Turn the phone sideways and put it in a Cardboard-style headset; you'll see me in stereo and we keep talking. Tap the "
                + "screen to exit. On a Meta Quest the app runs as a regular 2D panel.";
        if (t.contains("tv") || t.contains("cast") || t.contains("hdmi") || t.contains("project") || t.contains("display")) return "Show me "
                + "on a TV: three dots, Show on a TV. With an HDMI or USB-C display, or a Miracast screen, I appear full screen in HD. "
                + "For a Chromecast, pick Cast screen, which mirrors your phone through Android's cast.";
        if (t.contains("bluetooth") || t.contains("earbud") || t.contains("airpod")) return "Bluetooth: say switch to my headset and I'll move "
                + "the call audio to your Bluetooth headset, or switch to the speaker. You can also pick it in Settings, Bluetooth.";
        if (t.contains("backup") || t.contains("export") || t.contains("import") || t.contains("zip")) return "Backup: Settings, Backup. "
                + "Export packs my workspace, memory, face and settings into a zip, without any passwords or keys, to share or save. "
                + "Import restores one. There's also a link to my source code zip on GitHub.";
        if (t.contains("remote") || t.contains("ssh") || t.contains("computer") || t.contains("server")) return "Remote machines: add your "
                + "computers in Settings, Remote machines, with SSH host, user and a password or key. When you ask me to run something, "
                + "I show you the exact command and only run it when you tap Run.";
        if (t.contains("music") || t.contains("song") || t.contains("video") || t.contains("replicate")) return "AI video and music: add a "
                + "Replicate token in Settings, AI video and music. Then ask for a song, a short video, or a music video. I always ask "
                + "first, because each one uses your Replicate credits.";
        if (t.contains("app") || t.contains("capcut")) return "Other apps: ask me to open an app, or to send a video or text to an app "
                + "like CapCut. I ask first. If it isn't installed I can open its Play Store page.";
        if (t.contains("update") || t.contains("upgrade") || t.contains("version")) return "Updates: from Google Play I check on start and "
                + "you can tap Check for updates in Settings. I can also propose a change to my own code as a draft pull request on "
                + "GitHub, only after you approve it; a person reviews it before anything ships.";
        if (t.contains("permission")) return "Permissions: Settings, Review permissions lists each one, whether it's on, and an Allow or "
                + "Open settings button. I only ask for a permission the first time a feature needs it.";
        if (t.contains("setup") || t.contains("start")) return "I can walk you through setup by voice: Settings, Setup walkthrough.";
        return HELP_OVERVIEW;
    }

    private final Activity a;
    private final SharedPreferences prefs;
    private final Actions actions;
    private TextToSpeech tts;
    private SpeechRecognizer rec;
    private AlertDialog dialog;
    private int step;
    private boolean active, ttsReady;

    VoiceGuide(Activity a, SharedPreferences prefs, Actions actions) {
        this.a = a;
        this.prefs = prefs;
        this.actions = actions;
    }

    /** First run only. */
    void maybeStart() {
        if (prefs.getBoolean("guide_done", false)) return;
        prefs.edit().putBoolean("guide_done", true).apply();
        a.getWindow().getDecorView().postDelayed(this::start, 1200);
    }

    void start() {
        if (active) return;
        active = true;
        ListenService.hold(a, "guide", true);   // 4.4.1: the wake word lets go of the mic while the guide listens
        step = 0;
        tts = AppVoice.create(a, s -> {
            if (s != TextToSpeech.SUCCESS) return;
            AppVoice.apply(a, tts);   // 4.4.8: his one male voice
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) {}
                @Override public void onDone(String id) { if ("step".equals(id)) a.runOnUiThread(VoiceGuide.this::listen); }
                @Override public void onError(String id) {}
            });
            ttsReady = true;
            a.runOnUiThread(this::show);
        });
    }

    /** Speaks one help text (the Help menu item). */
    void speakHelp(String text) {
        if (tts == null) {
            tts = AppVoice.create(a, s -> {
                if (s == TextToSpeech.SUCCESS) { ttsReady = true; AppVoice.apply(a, tts); tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "help"); }
            });
        } else if (ttsReady) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "help");
        new AlertDialog.Builder(a).setTitle("Help").setMessage(text)
                .setPositiveButton("OK", (d, w) -> { if (tts != null) tts.stop(); }).show();
    }

    private void show() {
        if (!active) return;
        if (step >= STEPS.length) { finish(); return; }
        String[] s = STEPS[step];
        TextView body = new TextView(a);
        int p = Ui.dp(a, 20);
        body.setPadding(p, p / 2, p, 0);
        body.setTextSize(16);
        body.setText(s[1] + "\n\n🎙 Say: next · repeat · skip" + (s[2].isEmpty() ? "" : " · do it"));
        if (dialog != null) dialog.dismiss();
        AlertDialog.Builder b = new AlertDialog.Builder(a).setTitle("Setup " + (step + 1) + " of " + STEPS.length + ": " + s[0])
                .setView(body).setCancelable(false)
                .setPositiveButton(step == STEPS.length - 1 ? "Done" : "Next", (d, w) -> next())
                .setNegativeButton("Stop guide", (d, w) -> finish());
        if (!s[2].isEmpty()) b.setNeutralButton("Do it", (d, w) -> doIt());
        else b.setNeutralButton("Repeat", (d, w) -> show());
        dialog = b.show();
        speak(s[1]);
    }

    private void speak(String text) {
        stopListening();
        if (ttsReady) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "step");
    }

    private void next() { step++; show(); }

    private void doIt() {
        String what = STEPS[step][2];
        finishQuietly();
        switch (what) {
            case "settings": actions.openSettings(); break;
            case "permissions": actions.openPermissions(); break;
            case "face": actions.recordFace(); break;
            default: break;
        }
    }

    private void listen() {
        if (!active) return;
        if (a.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            // Ask once, the first time the voice commands are used; buttons keep working either way.
            if (!prefs.getBoolean("guide_asked_mic", false)) {
                prefs.edit().putBoolean("guide_asked_mic", true).apply();
                PermissionCenter.ensure(a, new String[]{Manifest.permission.RECORD_AUDIO}, this::listen, null);
            }
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(a)) return;
        if (rec == null) {
            rec = SpeechRecognizer.createSpeechRecognizer(a);
            rec.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle b) {}
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float v) {}
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() {}
                @Override public void onError(int e) { if (active && e != SpeechRecognizer.ERROR_CLIENT) a.getWindow().getDecorView().postDelayed(VoiceGuide.this::listen, 600); }
                @Override public void onPartialResults(Bundle b) {}
                @Override public void onEvent(int t, Bundle b) {}
                @Override public void onResults(Bundle b) {
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    String heard = r == null || r.isEmpty() ? "" : r.get(0).toLowerCase(Locale.ROOT);
                    command(heard);
                }
            });
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        try { rec.startListening(i); } catch (Exception ignored) {}
    }

    private void command(String heard) {
        if (!active) return;
        if (heard.contains("repeat") || heard.contains("again")) show();
        else if (heard.contains("skip")) { step = STEPS.length - 1; show(); }
        else if (heard.contains("next") || heard.contains("continue") || heard.contains("okay") || heard.contains("done")) next();
        else if (heard.contains("do it") || heard.contains("open") || heard.contains("record")) { if (!STEPS[step][2].isEmpty()) doIt(); else next(); }
        else if (heard.contains("stop") || heard.contains("cancel") || heard.contains("exit")) finish();
        else if (heard.contains("help")) { speak(HELP_OVERVIEW); }
        else listen();
    }

    private void stopListening() {
        if (rec != null) try { rec.cancel(); } catch (Exception ignored) {}
    }

    private void finishQuietly() {
        active = false;
        ListenService.hold(a, "guide", false);
        stopListening();
        if (rec != null) { rec.destroy(); rec = null; }
        if (tts != null) tts.stop();
        if (dialog != null) { dialog.dismiss(); dialog = null; }
    }

    void finish() {
        finishQuietly();
    }

    void release() {
        finishQuietly();
        if (tts != null) { tts.shutdown(); tts = null; }
    }
}
