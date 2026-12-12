package com.snjackson.callvars;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/** 4.4.5: WorkManager job, every 15 minutes while Email auto-reply is on: answers new email with the AI. */
public final class EmailAutoReplyWorker extends Worker {
    public EmailAutoReplyWorker(@NonNull Context c, @NonNull WorkerParameters p) { super(c, p); }

    @NonNull @Override public Result doWork() {
        Context c = getApplicationContext();
        if (!EmailAutoReply.on(c)) { EmailAutoReply.schedule(c); return Result.success(); }
        try {
            EmailAutoReply.runOnce(c, false);
        } catch (Exception e) {
            MicDoctor.log("Email auto-reply check failed: " + EmailAutoReply.safe(c, e));
            try {
                c.getSharedPreferences("callvars", Context.MODE_PRIVATE).edit().putString(EmailAutoReply.PREF_LAST,
                        new java.text.SimpleDateFormat("MMM d, h:mm a", java.util.Locale.US).format(new java.util.Date())
                                + ": couldn't check (" + EmailAutoReply.safe(c, e) + ")").apply();
            } catch (Exception ignored) { }
        }
        return Result.success();   // the next periodic run is the retry
    }
}
