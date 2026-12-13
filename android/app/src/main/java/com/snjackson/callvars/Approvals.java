package com.snjackson.callvars;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Looper;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * On-screen yes/no for anything he does on the user's behalf that reaches other devices, other apps,
 * the network or paid services. Called from the AI's tool thread; blocks until the user taps.
 */
final class Approvals {
    private Approvals() {}

    /** Shows the exact action and waits for the user's tap (two minutes at most). Never call on the UI thread. */
    static boolean ask(Activity a, String title, String details, String yesLabel) {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Approvals.ask on the UI thread");
        final boolean[] ok = {false};
        CountDownLatch done = new CountDownLatch(1);
        a.runOnUiThread(() -> {
            if (a.isFinishing()) { done.countDown(); return; }
            TextView t = new TextView(a);
            t.setText(details);
            t.setTextIsSelectable(true);
            t.setTypeface(Typeface.MONOSPACE);
            t.setTextSize(13);
            int p = Ui.dp(a, 20);
            t.setPadding(p, p / 2, p, 0);
            ScrollView sv = new ScrollView(a);
            sv.addView(t);
            new AlertDialog.Builder(a)
                    .setTitle(title)
                    .setView(sv)
                    .setCancelable(false)
                    .setPositiveButton(yesLabel, (d, w) -> { ok[0] = true; done.countDown(); })
                    .setNegativeButton("Don't", (d, w) -> done.countDown())
                    .show();
        });
        try {
            done.await(2, TimeUnit.MINUTES);
        } catch (InterruptedException ignored) {
        }
        return ok[0];
    }
}
