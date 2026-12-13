package com.snjackson.callvars;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * 4.4: keeps a live stream (and the Conversation tracker) running with a visible notification while he switches apps.
 * Foreground service types camera + microphone, started only from his tap while the app is on screen. The notification
 * has a Stop button.
 */
public final class StudioService extends Service {
    static final String ACTION_STOP = "com.snjackson.callvars.STOP_STUDIO";
    static final String EXTRA_TEXT = "text", EXTRA_TITLE = "title", EXTRA_CAMERA = "camera";
    private static final String CHANNEL = "live_studio";
    private static final int NOTIFICATION = 4404;

    /** What the Stop button does (set by Live Studio or the tracker). */
    static volatile Runnable onStop;
    static volatile boolean running;

    static boolean start(Context c, String text) { return start(c, "Live Studio is on", text, true); }

    /** Returns false when Android refused the foreground service (4.4.7: the caller tells the user instead of failing silently). */
    static boolean start(Context c, String title, String text, boolean camera) {
        Intent i = new Intent(c, StudioService.class).putExtra(EXTRA_TEXT, text).putExtra(EXTRA_TITLE, title).putExtra(EXTRA_CAMERA, camera);
        try {
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i); else c.startService(i);
            return true;
        } catch (Exception e) {
            // Android refused a foreground service (e.g. started from the background); the stream still runs while the app is open.
            MicDoctor.log("Studio service refused: " + e.getClass().getSimpleName());
            return false;
        }
    }

    static void stop(Context c) {
        try { c.stopService(new Intent(c, StudioService.class)); } catch (Exception ignored) { }
        running = false;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            Runnable r = onStop;
            if (r != null) r.run();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            running = false;
            return START_NOT_STICKY;
        }
        String text = intent == null ? null : intent.getStringExtra(EXTRA_TEXT);
        String title = intent == null ? null : intent.getStringExtra(EXTRA_TITLE);
        boolean cam = intent != null && intent.getBooleanExtra(EXTRA_CAMERA, true);
        Notification n = notification(title == null ? "Live Studio is on" : title, text == null ? "" : text);
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
                if (cam && checkSelfPermission("android.permission.CAMERA") == PackageManager.PERMISSION_GRANTED) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
                startForeground(NOTIFICATION, n, type);
            } else {
                startForeground(NOTIFICATION, n);
            }
            running = true;
        } catch (Exception e) {
            MicDoctor.log("Studio service couldn't show its notification: " + e.getClass().getSimpleName());
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> android.widget.Toast.makeText(getApplicationContext(),
                    "Live Studio couldn't keep running in the background (" + e.getClass().getSimpleName() + "). Keep CallVars open while live.",
                    android.widget.Toast.LENGTH_LONG).show());
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private Notification notification(String title, String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Live Studio and listening", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 3, new Intent(this, StudioService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent open = PendingIntent.getActivity(this, 4, new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.presence_video_online)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }
}
