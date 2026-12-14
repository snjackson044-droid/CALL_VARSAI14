package com.snjackson.callvars;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/** 4.4.5: WorkManager job, every 15 minutes. 4.4.22: checks every switched-on inbox (EmailMonitor): tells or replies. */
public final class EmailAutoReplyWorker extends Worker {
    public EmailAutoReplyWorker(@NonNull Context c, @NonNull WorkerParameters p) { super(c, p); }

    @NonNull @Override public Result doWork() {
        Context c = getApplicationContext();
        if (!EmailAutoReply.on(c)) { EmailAutoReply.schedule(c); return Result.success(); }
        try {
            EmailAutoReply.runOnce(c, false);
        } catch (Exception e) {
            MicDoctor.log("Email check failed: " + EmailAutoReply.safe(c, e));
            EmailAutoReply.record(c, "Couldn't check: " + EmailAutoReply.safe(c, e));   // shown in Settings, Email
        }
        return Result.success();   // the next periodic run is the retry
    }
}
