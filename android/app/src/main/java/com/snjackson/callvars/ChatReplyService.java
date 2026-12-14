package com.snjackson.callvars;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import androidx.core.app.NotificationCompat;
import androidx.core.app.Person;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 4.4.14: reads incoming message notifications from the chat apps in ChatReply.PKG_TO_APP and answers them through the
 * notification's direct-reply (RemoteInput) action. Waits ChatReply.BURST_MS after the last notification of a thread so
 * a burst of messages gets one answer, then decides with ChatReply's rules and limits.
 */
public final class ChatReplyService extends NotificationListenerService {
    private Handler handler;
    private HandlerThread thread;
    private final ExecutorService ai = Executors.newSingleThreadExecutor();
    /** Latest notification per thread, waiting for the burst pause. */
    private final Map<String, StatusBarNotification> pending = new HashMap<>();
    private final Map<String, Runnable> timers = new HashMap<>();
    /** Threads he has already answered in (for the "I'm CallVars" intro only once). */
    private final java.util.Set<String> spokeIn = new java.util.HashSet<>();

    @Override public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("chat-reply");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    @Override public void onDestroy() {
        try { thread.quitSafely(); } catch (Exception ignored) { }
        ai.shutdown();
        super.onDestroy();
    }

    @Override public void onListenerConnected() {
        MicDoctor.log("Chat replies: notification access connected");
        ChatReply.updateNotification(this);
    }

    @Override public void onListenerDisconnected() {
        try { getSystemService(android.app.NotificationManager.class).cancel(ChatReply.NOTE_ID); } catch (Exception ignored) { }
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null) return;
            String appId = ChatReply.PKG_TO_APP.get(sbn.getPackageName());
            if (appId == null) return;
            Context c = getApplicationContext();
            if (!ChatReply.active(c) || !ChatReply.appOn(c, appId)) return;
            Notification n = sbn.getNotification();
            if ((n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;   // the "3 new messages" summary
            if ((n.flags & Notification.FLAG_ONGOING_EVENT) != 0) return;   // calls, uploads
            if (Notification.CATEGORY_CALL.equals(n.category)) return;
            if (replyAction(n) == null) return;                             // no direct reply: nothing we may do
            String key = threadKey(sbn);
            handler.post(() -> {
                pending.put(key, sbn);
                Runnable old = timers.remove(key);
                if (old != null) handler.removeCallbacks(old);
                Runnable r = () -> { timers.remove(key); StatusBarNotification s = pending.remove(key); if (s != null) handle(key, s); };
                timers.put(key, r);
                handler.postDelayed(r, ChatReply.BURST_MS);
            });
        } catch (Throwable t) {
            MicDoctor.log("Chat replies: couldn't read a notification (" + t.getClass().getSimpleName() + ")");
        }
    }

    static String threadKey(StatusBarNotification sbn) {
        Notification n = sbn.getNotification();
        String id = null;
        if (android.os.Build.VERSION.SDK_INT >= 26) id = n.getShortcutId();
        if (id == null || id.isEmpty()) {
            CharSequence ct = n.extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            CharSequence t = n.extras.getCharSequence(Notification.EXTRA_TITLE);
            id = ct != null ? ct.toString() : t != null ? t.toString() : sbn.getTag() + "#" + sbn.getId();
        }
        return sbn.getPackageName() + "|" + id;
    }

    /** The direct-reply action: an action whose RemoteInput takes free-form text. */
    static Notification.Action replyAction(Notification n) {
        List<Notification.Action> all = new ArrayList<>();
        if (n.actions != null) java.util.Collections.addAll(all, n.actions);
        try {   // Wear actions some apps (e.g. older WhatsApp) only put there
            Notification.WearableExtender we = new Notification.WearableExtender(n);
            all.addAll(we.getActions());
        } catch (Exception ignored) { }
        for (Notification.Action a : all) {
            RemoteInput[] ri = a.getRemoteInputs();
            if (ri == null || a.actionIntent == null) continue;
            for (RemoteInput r : ri) if (r.getAllowFreeFormInput()) return a;
        }
        return null;
    }

    private void handle(String key, StatusBarNotification sbn) {
        Context c = getApplicationContext();
        String appId = ChatReply.PKG_TO_APP.get(sbn.getPackageName());
        String app = ChatReply.APPS.get(appId);
        if (!ChatReply.active(c) || !ChatReply.appOn(c, appId)) return;
        Notification n = sbn.getNotification();
        Notification.Action action = replyAction(n);
        if (action == null) return;

        // Read the thread: MessagingStyle history when the app gives it, otherwise title + text.
        List<String[]> history = new ArrayList<>();   // {sender, text}
        String chatTitle, lastSender, lastText;
        boolean group, lastIsMine;
        long lastAt;
        NotificationCompat.MessagingStyle style = null;
        try { style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n); } catch (Exception ignored) { }
        CharSequence title = n.extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = n.extras.getCharSequence(Notification.EXTRA_TEXT);
        if (style != null && !style.getMessages().isEmpty()) {
            CharSequence me = style.getUser() == null ? null : style.getUser().getName();
            List<NotificationCompat.MessagingStyle.Message> msgs = style.getMessages();
            int from = Math.max(0, msgs.size() - 12);
            for (int i = from; i < msgs.size(); i++) {
                NotificationCompat.MessagingStyle.Message m = msgs.get(i);
                history.add(new String[]{isMine(m, me) ? "Saul (or you, " + ChatReply.name(c) + ")" : who(m), String.valueOf(m.getText())});
            }
            NotificationCompat.MessagingStyle.Message last = msgs.get(msgs.size() - 1);
            lastIsMine = isMine(last, me);
            lastSender = who(last);
            lastText = String.valueOf(last.getText());
            lastAt = last.getTimestamp();
            group = style.isGroupConversation();
            CharSequence ct = style.getConversationTitle();
            chatTitle = ct != null ? ct.toString() : group ? "group" : lastSender;
        } else {
            lastSender = title == null ? "someone" : title.toString();
            lastText = text == null ? "" : text.toString();
            lastAt = sbn.getPostTime();
            lastIsMine = false;
            // Without MessagingStyle a group usually shows "Sender: message" or a #channel title.
            group = lastSender.startsWith("#") || lastText.matches("(?s)^[^:\\n]{1,40}: .+");
            chatTitle = lastSender;
            CharSequence[] lines = n.extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null) for (CharSequence l : lines) history.add(new String[]{lastSender, String.valueOf(l)});
            if (history.isEmpty() || !history.get(history.size() - 1)[1].equals(lastText)) history.add(new String[]{lastSender, lastText});
        }

        if (lastIsMine) return;                                            // his own outgoing message (or our reply echoed back)
        String fp = Integer.toHexString((key + "|" + lastSender + "|" + lastText + "|" + lastAt).hashCode());
        String why = ChatReply.skipReason(lastSender, lastText);
        if (why == null && group && !ChatReply.named(c, lastText) && !ChatReply.repliesToHim(lastText)) why = "group chat, not named";
        if (why != null) { MicDoctor.log("Chat replies: skipped a " + app + " message (" + why + ")"); return; }
        long wait = ChatReply.threadWaitMs(key);
        if (wait > 0) {                                                    // one reply per thread per 20 s: answer when it's up
            handler.post(() -> {
                if (pending.containsKey(key)) return;                      // a newer message is already queued
                pending.put(key, sbn);
                Runnable r = () -> { timers.remove(key); StatusBarNotification s = pending.remove(key); if (s != null) handle(key, s); };
                timers.put(key, r);
                handler.postDelayed(r, wait + 200);
            });
            return;
        }
        if (!ChatReply.firstTime(c, fp)) return;                           // already answered this exact message
        if (!ChatReply.hourAllows(c)) { MicDoctor.log("Chat replies: 30 replies this hour reached; not answering"); return; }
        if (!StoreAgent.aiReady(c)) { MicDoctor.log("Chat replies: no AI key, can't answer"); return; }
        ChatReply.countReply(c, key);                                      // reserve the slot now so a second burst can't double up

        boolean spoke = spokeIn.contains(key);
        String contact = group ? lastSender + " in " + chatTitle : lastSender;
        String finalLastText = lastText;
        boolean finalGroup = group;
        String finalTitle = chatTitle;
        ai.execute(() -> {
            try {
                String reply, level = "";
                if (ChatReply.asksSensitive(finalLastText)) { reply = ChatReply.SAUL_LATER; level = "L4 Deep think (canned, sensitive ask)"; }
                else {
                    // 4.4.17: through the agent levels (Quick / Main gpt-4o / messages specialist / plan + review).
                    String prev = history.size() >= 2 ? history.get(history.size() - 2)[1] : "";
                    AgentLevels.TextResult r = AgentLevels.textReply(c, ChatReply.systemPrompt(c),
                            ChatReply.userPrompt(app, finalTitle, finalGroup, history, spoke), finalLastText, prev, "messages");
                    reply = ChatReply.safeReply(c, r.text);
                    level = r.label;
                }
                if (!ChatReply.active(c)) return;                          // paused while the AI was thinking
                send(c, action, reply);
                spokeIn.add(key);
                ChatReply.logReply(c, app, contact, finalLastText, reply, level);
            } catch (Exception e) {
                MicDoctor.log("Chat replies: couldn't answer on " + app + ": " + EmailAutoReply.safe(c, e));
            }
        });
    }

    private static boolean isMine(NotificationCompat.MessagingStyle.Message m, CharSequence me) {
        Person p = m.getPerson();
        if (p == null || p.getName() == null) return true;                // MessagingStyle: no sender = the device owner
        return me != null && me.toString().contentEquals(p.getName());
    }

    private static String who(NotificationCompat.MessagingStyle.Message m) {
        Person p = m.getPerson();
        return p == null || p.getName() == null ? "Saul" : p.getName().toString();
    }

    static void send(Context c, Notification.Action action, String reply) throws Exception {
        Intent fill = new Intent();
        Bundle b = new Bundle();
        RemoteInput[] inputs = action.getRemoteInputs();
        for (RemoteInput r : inputs) b.putCharSequence(r.getResultKey(), reply);
        RemoteInput.addResultsToIntent(inputs, fill, b);
        if (android.os.Build.VERSION.SDK_INT >= 28) RemoteInput.setResultsSource(fill, RemoteInput.SOURCE_FREE_FORM_INPUT);
        try {
            action.actionIntent.send(c, 0, fill);
        } catch (PendingIntent.CanceledException e) {
            throw new Exception("the chat app withdrew the reply button");
        }
    }
}
