package com.snjackson.callvars;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/**
 * 4.4 Live Studio destinations: one preset per platform with its usual RTMP(S) server, where to get the stream key, and
 * an honest note about who can get one. Server URLs and stream keys are stored only in the encrypted SecureStore
 * (Android Keystore AES-256) and are never logged or shown in full.
 */
final class StudioDestinations {
    static final class Preset {
        final String id, name, defaultUrl, help, link, note;
        Preset(String id, String name, String defaultUrl, String help, String link, String note) {
            this.id = id; this.name = name; this.defaultUrl = defaultUrl; this.help = help; this.link = link; this.note = note;
        }
    }

    static final class Dest {
        final Preset preset;
        String url, key;
        boolean enabled;
        Dest(Preset p) { preset = p; }
        /** The full address the encoder connects to: server URL + "/" + stream key. */
        String target() {
            String u = url == null ? "" : url.trim();
            String k = key == null ? "" : key.trim();
            if (u.isEmpty()) return "";
            if (k.isEmpty()) return u;
            return u.endsWith("/") ? u + k : u + "/" + k;
        }
        boolean ready() {
            String u = url == null ? "" : url.trim().toLowerCase(java.util.Locale.ROOT);
            return (u.startsWith("rtmp://") || u.startsWith("rtmps://")) && key != null && !key.trim().isEmpty();
        }
        String maskedKey() {
            String k = key == null ? "" : key.trim();
            if (k.isEmpty()) return "no key yet";
            return k.length() <= 4 ? "\u2022\u2022\u2022\u2022" : "\u2022\u2022\u2022\u2022" + k.substring(k.length() - 4);
        }
    }

    static final Preset[] PRESETS = {
            new Preset("tiktok", "TikTok LIVE", "",
                    "Open TikTok LIVE Producer (livecenter.tiktok.com/producer, Desktop site), set a title, then copy the Server URL, come back, and copy the Stream Key.",
                    "https://livecenter.tiktok.com/producer",
                    "TikTok only shows a server and stream key to accounts it has given LIVE Producer (RTMP) access, usually 18+ with 1,000+ followers. Without that access the page has no key to link. TikTok also makes a new server and key for each LIVE (they expire after a few hours), so link it again before each TikTok live."),
            new Preset("instagram", "Instagram Live", "rtmps://live-upload.instagram.com:443/rtmp/",
                    "On instagram.com (Desktop site): Create > Live video, pick a title and audience, then tap Copy next to the Stream key.",
                    "https://www.instagram.com/",
                    "Instagram only shows a stream key to accounts it allows to go live from streaming software (often professional accounts), and it makes a NEW key for every live, so it has to be linked again before each Instagram live."),
            new Preset("facebook", "Facebook Live", "rtmps://live-api-s.facebook.com:443/rtmp/",
                    "Open Facebook Live Producer, choose Streaming software, and copy the Stream key (the server is filled in).",
                    "https://www.facebook.com/live/producer",
                    "Works for profiles and Pages that can go live. Use a persistent key if you go live often."),
            new Preset("x", "X (Twitter)", "rtmps://va.pscp.tv:443/x",
                    "Open X Live Studio (x.com/i/live-studio) or Media Studio Producer (studio.x.com/producer), create an RTMP source and copy its Stream key, then create the livestream there.",
                    "https://x.com/i/live-studio",
                    "Needs an eligible account (X Premium or Premium+ for streaming software). Free/Basic accounts can only go live from the X app."),
            new Preset("youtube", "YouTube", "rtmp://a.rtmp.youtube.com/live2",
                    "YouTube Studio > Create > Go live > Stream, then copy the Stream key (the Stream URL is filled in).",
                    "https://studio.youtube.com/",
                    "Your channel must have live streaming enabled (the first time can take up to 24 hours)."),
            new Preset("twitch", "Twitch", "rtmp://live.twitch.tv/app",
                    "Twitch Creator Dashboard > Settings > Stream, copy your Primary Stream key.",
                    "https://dashboard.twitch.tv/settings/stream",
                    "Any Twitch account can stream. Never show your key on screen."),
            new Preset("kick", "Kick", "rtmps://fa723fc1b171.global-contribute.live-video.net:443/app",
                    "Kick dashboard > Settings > Stream: copy the Stream key (the server is filled in).",
                    "https://kick.com/dashboard/settings/stream",
                    "Any Kick account can stream; set a stream title and category on kick.com first."),
            new Preset("tagged", "Tagged (custom)", "",
                    "Tagged Live normally streams only from the Tagged app. If Tagged gives you an RTMP server and key, paste them here.",
                    "https://www.tagged.com/",
                    "If Tagged doesn't give your account a stream key, a third-party app can't stream to it."),
            new Preset("custom", "Custom RTMP", "",
                    "Any service that gives you an RTMP or RTMPS server URL and stream key (Restream, Vimeo, Rumble, Trovo, your own server...).",
                    "https://restream.io/",
                    "Tip: to reach more than 3 places, stream once to Restream.io (rtmp://live.restream.io/live + your Restream key) and let it relay."),
    };

    static final int MAX_AT_ONCE = 3;

    /** 4.4.7: the server is fixed and public, so the Server URL field is never shown and never asked for. */
    static boolean serverHidden(Preset p) { return !p.defaultUrl.isEmpty(); }

    /** Platforms whose server is the same for everyone: a stored value is ignored in favour of the preset. */
    static boolean serverAlwaysPreset(Preset p) { return "youtube".equals(p.id) || "twitch".equals(p.id) || "kick".equals(p.id); }

    /** Only Custom RTMP and Tagged (custom) ever show a Server URL field. */
    static boolean showsServerField(Preset p) { return "custom".equals(p.id) || "tagged".equals(p.id); }

    static boolean validServer(String u) {
        String v = u == null ? "" : u.trim().toLowerCase(java.util.Locale.ROOT);
        return (v.startsWith("rtmp://") || v.startsWith("rtmps://")) && v.length() > 10 && !v.contains(" ");
    }

    private final Context c;
    private final SharedPreferences prefs;

    StudioDestinations(Context c, SharedPreferences prefs) { this.c = c; this.prefs = prefs; }

    static Preset preset(String id) {
        for (Preset p : PRESETS) if (p.id.equals(id)) return p;
        return null;
    }

    Dest load(Preset p) {
        Dest d = new Dest(p);
        SharedPreferences s = SecureStore.get(c);
        d.url = s.getString("live_url_" + p.id, p.defaultUrl);
        // 4.4.7: an empty saved server URL (left by an earlier version's form, Forget or a key restore) used to hide the preset
        // forever, so YouTube / Facebook / Twitch kept asking for an RTMP URL. Empty now means "use the preset".
        if (d.url == null || d.url.trim().isEmpty()) d.url = p.defaultUrl;
        // A hidden server field can't be fixed by hand, so a stale or mistyped value never overrides the public preset.
        if (serverHidden(p) && (serverAlwaysPreset(p) || !validServer(d.url))) d.url = p.defaultUrl;
        d.key = s.getString("live_key_" + p.id, "");
        d.enabled = prefs.getBoolean("live_on_" + p.id, false);
        return d;
    }

    /** 4.4.7: written synchronously and read back, so "Connected" is only shown when it really persisted. */
    boolean save(Dest d) {
        String u = d.url == null || d.url.trim().isEmpty() ? d.preset.defaultUrl : d.url.trim();
        String k = d.key == null ? "" : d.key.trim();
        SharedPreferences s = SecureStore.get(c);
        boolean ok = s.edit().putString("live_url_" + d.preset.id, u).putString("live_key_" + d.preset.id, k).commit();
        ok = ok && k.equals(s.getString("live_key_" + d.preset.id, "")) && u.equals(s.getString("live_url_" + d.preset.id, ""));
        prefs.edit().putBoolean("live_on_" + d.preset.id, d.enabled).commit();
        return ok;
    }

    void forget(Preset p) {
        SecureStore.get(c).edit().remove("live_url_" + p.id).remove("live_key_" + p.id).apply();
        prefs.edit().putBoolean("live_on_" + p.id, false).apply();
    }

    List<Dest> all() {
        List<Dest> out = new ArrayList<>();
        for (Preset p : PRESETS) out.add(load(p));
        return out;
    }

    /** Destinations turned on with a usable server and key, at most three. */
    List<Dest> active() {
        List<Dest> out = new ArrayList<>();
        for (Dest d : all()) if (d.enabled && d.ready() && out.size() < MAX_AT_ONCE) out.add(d);
        return out;
    }
}
