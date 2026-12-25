package com.bliss.headless;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;

/** Upgrade recovery state for a user-started foldable session. Never starts a service. */
public final class SessionRecovery {
    static final String ACTION_DEFER = "com.bliss.headless.session.DEFER_RECOVERY";
    static final String ACTION_CANCEL = "com.bliss.headless.session.CANCEL_RECOVERY";
    private static final String PREFS = "session_recovery";
    private static final String CHANNEL = "session_recovery";
    private static final int NOTICE_ID = 2411;
    private static final String DESIRED = "desired";
    private static final String PENDING = "pending";
    private static final String DISMISSED_VERSION = "dismissed_version";
    private static final String VERSION = "version";

    private SessionRecovery() { }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static long version(Context context) {
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (Exception ignored) { return -1; }
    }

    /** Called only by an explicit start action in a visible Activity. */
    public static void noteUserStartRequested(Context context) {
        long current = version(context);
        prefs(context).edit().putBoolean(DESIRED, true).putBoolean(PENDING, false)
                .putLong(VERSION, current).remove(DISMISSED_VERSION).apply();
        cancelNotice(context);
    }

    /** Called on the protected package-replaced broadcast; it never launches UI or a service. */
    static void onPackageReplaced(Context context) {
        SharedPreferences p = prefs(context);
        if (!p.getBoolean(DESIRED, false)) return;
        long current = version(context);
        if (current < 0 || current == p.getLong(VERSION, -1)) return;
        p.edit().putLong(VERSION, current).putBoolean(PENDING, true)
                .remove(DISMISSED_VERSION).commit();
        showNotice(context);
    }

    /** Also catches a missed package-replaced broadcast when the user next opens the app. */
    public static boolean reconcile(Context context) {
        SharedPreferences p = prefs(context);
        long current = version(context);
        if (current >= 0 && p.getBoolean(DESIRED, false)
                && current != p.getLong(VERSION, -1)) {
            p.edit().putLong(VERSION, current).putBoolean(PENDING, true)
                    .remove(DISMISSED_VERSION).apply();
            showNotice(context);
        }
        boolean pending = p.getBoolean(PENDING, false)
                && p.getLong(DISMISSED_VERSION, -1) != current;
        if (!pending) cancelNotice(context);
        return pending;
    }

    /** Called only after the existing isolated display has produced a usable frame. */
    public static void markRecovered(Context context) {
        prefs(context).edit().putBoolean(PENDING, false).putLong(VERSION, version(context))
                .remove(DISMISSED_VERSION).apply();
        cancelNotice(context);
    }

    /** Explicit stop ends the recovery intent as well as the current session. */
    public static void clear(Context context) {
        prefs(context).edit().putBoolean(DESIRED, false).putBoolean(PENDING, false)
                .remove(DISMISSED_VERSION).apply();
        cancelNotice(context);
    }

    static void defer(Context context) {
        long current = version(context);
        prefs(context).edit().putLong(DISMISSED_VERSION, current).apply();
        cancelNotice(context);
    }

    static void cancel(Context context) { clear(context); }

    private static void showNotice(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(new NotificationChannel(
                CHANNEL, "Foldable session recovery", NotificationManager.IMPORTANCE_LOW));
        Intent open = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        if (open == null) return;
        open.putExtra("com.bliss.headless.SHOW_SESSION_RECOVERY", true);
        PendingIntent openIntent = PendingIntent.getActivity(context, 2411, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent defer = new Intent(context, SessionRecoveryReceiver.class).setAction(ACTION_DEFER);
        PendingIntent deferIntent = PendingIntent.getBroadcast(context, 2412, defer,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent cancel = new Intent(context, SessionRecoveryReceiver.class).setAction(ACTION_CANCEL);
        PendingIntent cancelIntent = PendingIntent.getBroadcast(context, 2413, cancel,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        Notification notification = builder.setSmallIcon(R.drawable.ic_nav_cover)
                .setContentTitle("虚拟屏会话需要恢复")
                .setContentText("打开应用后可手动恢复专用虚拟屏")
                .setContentIntent(openIntent).setAutoCancel(true).setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .addAction(new Notification.Action.Builder(null, "稍后", deferIntent).build())
                .addAction(new Notification.Action.Builder(null, "取消恢复", cancelIntent).build()).build();
        manager.notify(NOTICE_ID, notification);
    }

    private static void cancelNotice(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(NOTICE_ID);
    }
}
