package com.snjackson.callvars;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.net.Uri;
import android.os.Build;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Every permission the app uses, what it is for, and asking for it the first time a feature needs it.
 * Nothing new is asked for up front: each feature calls {@link #ensure} when it is first used.
 */
final class PermissionCenter {
    /** Name, what it's for, then the Android permissions. Shown as switches in Settings. */
    static final String[][] GROUPS = {
            {"Microphone", "To hear you on calls, voice setup, Always listening (wake phrase) and Teach her my voice", Manifest.permission.RECORD_AUDIO},
            {"Camera", "Your picture-in-picture, face clips, Watch my surroundings, Game coach (console)", Manifest.permission.CAMERA},
            {"Location", "Weather where you are (approximate location only)", Manifest.permission.ACCESS_COARSE_LOCATION},
            {"Calendar", "Read and add events", Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR},
            {"Notifications", "Let her alert you, camera alerts and the AI watch notice, the screen-sharing and Always listening notices, and Tap to resume listening", "android.permission.POST_NOTIFICATIONS"},
            {"Nearby devices (Bluetooth)", "List your paired headsets and smart glasses and route call audio to one", "android.permission.BLUETOOTH_CONNECT"},
    };

    private static final Map<String, String> WHY = new HashMap<>();
    static {
        for (String[] g : GROUPS) for (int i = 2; i < g.length; i++) WHY.put(g[i], g[0] + ": " + g[1]);
        WHY.put(Manifest.permission.INTERNET, "Network: the AI service, weather, email, GitHub, Replicate, SSH, your security cameras");
        WHY.put(Manifest.permission.ACCESS_WIFI_STATE, "Security cameras: find ONVIF cameras on your Wi-Fi");
        WHY.put(Manifest.permission.CHANGE_WIFI_MULTICAST_STATE, "Security cameras: receive the answers when finding ONVIF cameras on your Wi-Fi");
        WHY.put(Manifest.permission.ACCESS_NETWORK_STATE, "Know whether the phone is online (video player)");
        WHY.put(Manifest.permission.MODIFY_AUDIO_SETTINGS, "Call audio: speaker, earpiece, Bluetooth and smart glasses routing");
        WHY.put(Manifest.permission.VIBRATE, "Vibrate on hazard alerts");
        WHY.put("android.permission.FOREGROUND_SERVICE", "Keep screen sharing and Always listening running while you use other apps");
        WHY.put("android.permission.FOREGROUND_SERVICE_MICROPHONE", "Always listening and Game coach: hear you while another app is in front (notification with Stop); while it runs, your glasses' buttons also reach her");
        WHY.put("android.permission.RECEIVE_BOOT_COMPLETED", "Bring Always listening back after a restart, only if you turned it on");
        WHY.put("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION", "Screen sharing (asks for your consent every time)");
        WHY.put("android.permission.BLUETOOTH", "Bluetooth headsets (Android 11 and older)");
    }

    private static final int BASE = 700;
    private static int next = BASE;
    private static final Map<Integer, Runnable[]> pending = new HashMap<>();

    private PermissionCenter() {}

    /** The permissions of a group that apply to this Android version. */
    static String[] forThisPhone(String[] g, int from) {
        List<String> out = new ArrayList<>();
        for (int i = from; i < g.length; i++) {
            String p = g[i];
            if (p.startsWith("android.permission.READ_MEDIA") && Build.VERSION.SDK_INT < 33) {
                if (!out.contains(Manifest.permission.READ_EXTERNAL_STORAGE)) out.add(Manifest.permission.READ_EXTERNAL_STORAGE);
                continue;
            }
            if (p.equals("android.permission.POST_NOTIFICATIONS") && Build.VERSION.SDK_INT < 33) continue;
            if (p.equals("android.permission.BLUETOOTH_CONNECT") && Build.VERSION.SDK_INT < 31) continue;
            out.add(p);
        }
        return out.toArray(new String[0]);
    }

    static boolean granted(Activity a, String... perms) {
        for (String p : perms) if (a.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) return false;
        return true;
    }

    /**
     * Runs {@code then} once the permissions are granted, asking only for the missing ones, the first
     * time the feature is used. Calls {@code denied} (may be null) if the user says no.
     */
    static void ensure(Activity a, String[] perms, Runnable then, Runnable denied) {
        List<String> want = new ArrayList<>();
        for (String p : perms) {
            if (p.equals("android.permission.POST_NOTIFICATIONS") && Build.VERSION.SDK_INT < 33) continue;
            if (p.equals("android.permission.BLUETOOTH_CONNECT") && Build.VERSION.SDK_INT < 31) continue;
            if (a.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) want.add(p);
        }
        if (want.isEmpty()) { a.runOnUiThread(then); return; }
        a.runOnUiThread(() -> {
            int code = next++;
            if (next > BASE + 250) next = BASE;
            pending.put(code, new Runnable[]{then, denied});
            a.requestPermissions(want.toArray(new String[0]), code);
        });
    }

    /** From onRequestPermissionsResult. Returns true if the request was one of ours. */
    static boolean handle(Activity a, int code, String[] perms, int[] results) {
        Runnable[] r = pending.remove(code);
        if (r == null) return false;
        // 4.4.7: an interrupted request comes back with no results; that's not a yes.
        boolean ok = perms.length > 0 && results.length > 0;
        for (int res : results) if (res != PackageManager.PERMISSION_GRANTED) ok = false;
        if (ok) { if (r[0] != null) r[0].run(); }
        else if (r[1] != null) r[1].run();
        return true;
    }

    static void openAppSettings(Activity a) {
        a.startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + a.getPackageName())));
    }

    /** Full-screen review: each permission the app declares, its state, and Allow / Open settings. */
    static void review(Activity a) {
        Dialog[] d = new Dialog[1];
        LinearLayout form = Ui.page(a, "Permissions", d);
        Ui.note(form, "Each permission is asked for only the first time a feature needs it. Screen sharing asks for your consent "
                + "every time it starts. Anything she does for you on other devices, other apps, or the network asks you first.");
        LinearLayout rows = new LinearLayout(a);
        rows.setOrientation(LinearLayout.VERTICAL);
        form.addView(rows);
        Runnable[] refresh = new Runnable[1];
        refresh[0] = () -> {
            rows.removeAllViews();
            String[] declared = new String[0];
            try {
                PackageInfo pi = a.getPackageManager().getPackageInfo(a.getPackageName(), PackageManager.GET_PERMISSIONS);
                if (pi.requestedPermissions != null) declared = pi.requestedPermissions;
            } catch (Exception ignored) {
            }
            for (String p : declared) {
                boolean dangerous = false;
                try {
                    PermissionInfo info = a.getPackageManager().getPermissionInfo(p, 0);
                    dangerous = protection(info) == PermissionInfo.PROTECTION_DANGEROUS;
                } catch (Exception ignored) {
                }
                if (!applies(p)) continue;
                boolean ok = a.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
                LinearLayout row = new LinearLayout(a);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, Ui.dp(a, 6), 0, Ui.dp(a, 6));
                LinearLayout txt = new LinearLayout(a);
                txt.setOrientation(LinearLayout.VERTICAL);
                String why = WHY.get(p);
                txt.addView(Ui.label(a, why == null ? shortName(p) : why, 14, 0xFF111111));
                TextView state = Ui.label(a, shortName(p) + " · " + (ok ? (dangerous ? "allowed" : "granted at install") : "not allowed"), 11,
                        ok ? 0xFF2E8B57 : 0xFFB00020);
                txt.addView(state);
                row.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));
                Button b;
                if (ok) {
                    b = Ui.pill(a, dangerous ? "Open settings" : "Granted", dangerous ? 0xFF8E8E93 : 0xFF34C759);
                    if (dangerous) b.setOnClickListener(v -> openAppSettings(a));
                    else b.setEnabled(false);
                } else if (dangerous) {
                    b = Ui.pill(a, "Allow", 0xFF2D7FF9);
                    b.setOnClickListener(v -> ensure(a, new String[]{p}, refresh[0], () -> {
                        if (!a.shouldShowRequestPermissionRationale(p)) openAppSettings(a);
                        refresh[0].run();
                    }));
                } else {
                    b = Ui.pill(a, "Open settings", 0xFF8E8E93, v -> openAppSettings(a));
                }
                row.addView(b, new LinearLayout.LayoutParams(-2, Ui.dp(a, 38)));
                rows.addView(row);
            }
        };
        refresh[0].run();
        Button settings = Ui.pill(a, "Open Android app settings", 0xFF8E8E93, v -> openAppSettings(a));
        form.addView(settings);
        reviewRefresh = refresh[0];
        d[0].setOnDismissListener(x -> reviewRefresh = null);
    }

    /** Re-reads the review page when the user comes back from Android settings. */
    static Runnable reviewRefresh;

    @SuppressWarnings("deprecation")
    private static int protection(PermissionInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getProtection() : info.protectionLevel & PermissionInfo.PROTECTION_MASK_BASE;
    }

    private static boolean applies(String p) {
        if (p.startsWith("android.permission.READ_MEDIA") || p.equals("android.permission.POST_NOTIFICATIONS"))
            return Build.VERSION.SDK_INT >= 33;
        if (p.equals(Manifest.permission.READ_EXTERNAL_STORAGE)) return Build.VERSION.SDK_INT < 33;
        if (p.equals("android.permission.BLUETOOTH_CONNECT")) return Build.VERSION.SDK_INT >= 31;
        if (p.equals("android.permission.BLUETOOTH")) return Build.VERSION.SDK_INT < 31;
        if (p.equals("android.permission.FOREGROUND_SERVICE_MEDIA_PROJECTION")) return Build.VERSION.SDK_INT >= 34;
        if (p.equals("android.permission.FOREGROUND_SERVICE_MICROPHONE")) return Build.VERSION.SDK_INT >= 34;
        return !p.contains("DYNAMIC_RECEIVER_NOT_EXPORTED");
    }

    private static String shortName(String p) {
        int dot = p.lastIndexOf('.');
        return dot >= 0 ? p.substring(dot + 1) : p;
    }
}
