package com.snjackson.callvars;

import android.app.Activity;
import android.app.Dialog;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Toast;

/**
 * VR mode: his face side by side for a Cardboard-style headset, driven by the VREngine, while the voice call keeps
 * going. On a Meta Quest the app itself runs as a 2D panel; this mode is for phone-in-headset viewers.
 */
final class VrMode {
    private final Activity a;
    private final MirrorView.Source source;
    private Dialog dlg;
    private int oldOrientation;

    VrMode(Activity a, MirrorView.Source source) {
        this.a = a;
        this.source = source;
    }

    static boolean onQuest(Activity a) {
        PackageManager pm = a.getPackageManager();
        return pm.hasSystemFeature("android.hardware.vr.headtracking") || android.os.Build.MANUFACTURER.equalsIgnoreCase("Oculus")
                || android.os.Build.MANUFACTURER.equalsIgnoreCase("Meta");
    }

    boolean running() { return dlg != null && dlg.isShowing(); }

    void start() {
        if (running()) return;
        if (onQuest(a)) {
            Toast.makeText(a, "On Meta Quest he's already in front of you as a panel; side-by-side mode is for phone headsets.",
                    Toast.LENGTH_LONG).show();
        }
        oldOrientation = a.getRequestedOrientation();
        a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        dlg = new Dialog(a, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        MirrorView view = new MirrorView(a, source, true);
        view.setOnClickListener(v -> stop());
        view.setKeepScreenOn(true);
        dlg.setContentView(view);
        dlg.setOnDismissListener(d -> a.setRequestedOrientation(oldOrientation));
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = dlg.getWindow().getInsetsController();
                if (c != null) {
                    c.hide(WindowInsets.Type.systemBars());
                    c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                }
            } else {
                hideLegacy(dlg.getWindow().getDecorView());
            }
        }
        Toast.makeText(a, "Put the phone in your headset. Keep talking; tap the screen to leave VR.", Toast.LENGTH_LONG).show();
    }

    @SuppressWarnings("deprecation")
    private static void hideLegacy(View d) {
        d.setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    void stop() {
        if (dlg != null) { dlg.dismiss(); dlg = null; }
    }
}
