package com.snjackson.callvars;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 4.4.14: Pause all / Resume from the persistent "answering your chats" notification. */
public final class ChatReplyReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (i == null || i.getAction() == null) return;
        if (ChatReply.ACTION_PAUSE.equals(i.getAction())) ChatReply.setPaused(c, true);
        else if (ChatReply.ACTION_RESUME.equals(i.getAction())) ChatReply.setPaused(c, false);
    }
}
