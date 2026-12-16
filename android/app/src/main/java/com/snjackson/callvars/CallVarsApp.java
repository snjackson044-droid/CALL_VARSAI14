package com.snjackson.callvars;

import android.app.Application;

/** 4.4.3: runs first in every process start (activity, service, boot receiver, WorkManager): moves secrets to encrypted storage. */
public final class CallVarsApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        try { Secrets.init(this); } catch (Throwable t) { Secrets.app = getApplicationContext(); }
        // 4.4.27: main Google account is now snjackson045@gmail.com (one-time default email move).
        try { EmailAccounts.migrateOwnerAccount(this); } catch (Throwable ignored) { }
        // 4.4.7: re-book the email check on every start (KEEP: no duplicate) in case Android dropped it (force stop, update).
        try { if (EmailAutoReply.on(this)) EmailAutoReply.schedule(this); } catch (Throwable ignored) { }
        try { ChatReply.updateNotification(this); } catch (Throwable ignored) { }   // 4.4.14
    }
}
