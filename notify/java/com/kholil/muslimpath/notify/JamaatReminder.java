package com.kholil.muslimpath.notify;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Posts the jamaat reminder as a high-importance notification whose
 * full-screen intent opens JamaatReminderActivity (v2.3). If the user
 * has not granted full-screen intent access (Android 14+), the system
 * simply shows the notification in the shade instead — the ringer
 * change has already been applied by the caller and is unaffected
 * either way. Everything is wrapped so this can never crash the
 * alarm receiver.
 */
public class JamaatReminder {
    public static final String CHANNEL_ID = "jamaat_reminder";
    public static final int NOTIFICATION_ID = 720001;
    private static final int REQUEST_CODE = 720001;
    /* v3.5: request code of the reminder-expiry alarm. */
    private static final int EXPIRY_REQUEST_CODE = 720002;

    /* v3.1: double-announcement guard. The spoken announcement is now
       started by JamaatAnnounceService at alarm time; the reminder
       page keeps its own playback only as a fallback. Whoever starts
       speaking for a jamaat stamps it, and the other side stays
       quiet for that jamaat.
       v4.1 (Khalilur's replay report): the stamp is now PERSISTENT
       (SharedPreferences) and has no expiry window. The old static
       in-memory marker with its 90-second window failed exactly the
       way he described: tap the notification later — after the app
       process was recreated, or simply more than 90 s after firing —
       and the page spoke the announcement again. A jamaatMs uniquely
       identifies one jamaat, so "already announced for this jamaat"
       is a permanent fact once stamped. */
    public static volatile long lastAnnounceJamaatMs = 0;
    public static volatile long lastAnnounceAtMs = 0;
    private static final String ANNOUNCE_PREFS = "jamaat_announce";
    private static final String KEY_LAST_JAMAAT = "last_jamaat_ms";
    /* v4.1: request code of the notification's content intent. */
    private static final int CONTENT_REQUEST_CODE = 720004;

    public static void markAnnounceStarted(Context ctx, long jamaatMs) {
        lastAnnounceJamaatMs = jamaatMs;
        lastAnnounceAtMs = System.currentTimeMillis();
        if (ctx != null && jamaatMs > 0) {
            try {
                ctx.getSharedPreferences(ANNOUNCE_PREFS, Context.MODE_PRIVATE)
                        .edit().putLong(KEY_LAST_JAMAAT, jamaatMs).apply();
            } catch (Exception ignored) {
            }
        }
    }

    public static boolean announceAlreadyStarted(Context ctx, long jamaatMs) {
        if (jamaatMs <= 0) return false;
        if (lastAnnounceJamaatMs == jamaatMs) return true;
        if (ctx != null) {
            try {
                return ctx.getSharedPreferences(ANNOUNCE_PREFS,
                        Context.MODE_PRIVATE)
                        .getLong(KEY_LAST_JAMAAT, 0) == jamaatMs;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /**
     * v2.9: maps a window's waqt name (as stored in the rules —
     * ফজর / যোহর / জুম'আ / আসর / মাগরিব / এশা) to its spoken
     * announcement asset. The five files live in assets/announce/
     * and are interchangeable: replacing a file (same name) changes
     * the announcement with no code change. Returns null when the
     * waqt is unknown, in which case the page simply stays silent.
     */
    public static String announceAssetFor(String waqt) {
        if (waqt == null) return null;
        if (waqt.contains("ফজর")) return "announce/fajr.mp3";
        if (waqt.contains("যোহর") || waqt.contains("জুম")) return "announce/dhuhr.mp3";
        if (waqt.contains("আসর")) return "announce/asr.mp3";
        if (waqt.contains("মাগরিব")) return "announce/maghrib.mp3";
        if (waqt.contains("এশা") || waqt.contains("ইশা")) return "announce/isha.mp3";
        return null;
    }

    public static void show(Context ctx, String label, String waqt) {
        show(ctx, label, waqt, 0);
    }

    public static void show(Context ctx, String label, String waqt, long jamaatMs) {
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                        "জামাতের রিমাইন্ডার", NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("জামাতের ৫ মিনিট আগে পূর্ণ-স্ক্রিন রিমাইন্ডার");
                nm.createNotificationChannel(ch);
            }
            Intent page = new Intent(ctx, JamaatReminderActivity.class);
            page.putExtra("label", label == null ? "" : label);
            page.putExtra("waqt", waqt == null ? "" : waqt);
            page.putExtra("jamaatMs", jamaatMs);
            page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, REQUEST_CODE, page,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(ctx.getApplicationInfo().icon)
                    .setContentTitle("জামাতের আর মাত্র ৫ মিনিট বাকি")
                    .setContentText(label == null ? "" : label)
                    .setFullScreenIntent(pi, true)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setAutoCancel(true);
            /* v4.1 (Khalilur's replay report): give the notification
               its own CONTENT intent to the main app. Until now it
               had only the full-screen intent, so tapping the shade
               notification re-opened the reminder page — and the
               page spoke the announcement again. A tap now just
               opens the app (and autoCancel clears the shade entry);
               the full-screen intent remains for the fire-time card
               only. */
            try {
                Intent launch = ctx.getPackageManager()
                        .getLaunchIntentForPackage(ctx.getPackageName());
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    b.setContentIntent(PendingIntent.getActivity(ctx,
                            CONTENT_REQUEST_CODE, launch,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE));
                }
            } catch (Exception ignored) {
            }
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_HIGH);
            }
            /* v3.5: the reminder must not linger in the shade past
               the jamaat time (Khalilur's stale-notification
               report). Two mechanisms: the system timeout removes
               it at the jamaat time on API 26+, and an exact alarm
               at the same moment dismisses it on every level. */
            long remainMs = jamaatMs - System.currentTimeMillis();
            if (Build.VERSION.SDK_INT >= 26 && remainMs > 0) {
                b.setTimeoutAfter(remainMs);
            }
            nm.notify(NOTIFICATION_ID, b.build());
            if (remainMs > 0) {
                scheduleExpiry(ctx, jamaatMs);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * v3.5: schedules automatic removal of the reminder notification
     * at the jamaat time itself. Delivered as an explicit broadcast
     * to JamaatReminderReceiver, which is registered in the
     * manifest. Uses the same exact-alarm fallback pattern as the
     * other schedulers.
     */
    private static void scheduleExpiry(Context ctx, long jamaatMs) {
        try {
            AlarmManager am = (AlarmManager)
                    ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(ctx, JamaatReminderReceiver.class);
            i.setAction(JamaatReminderReceiver.ACTION_REMINDER_EXPIRE);
            PendingIntent pi = PendingIntent.getBroadcast(ctx,
                    EXPIRY_REQUEST_CODE, i,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    am.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, jamaatMs, pi);
                } catch (Exception e) {
                    am.setAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, jamaatMs, pi);
                }
            } else if (Build.VERSION.SDK_INT >= 19) {
                am.setExact(AlarmManager.RTC_WAKEUP, jamaatMs, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, jamaatMs, pi);
            }
        } catch (Exception ignored) {
        }
    }

    /** Removes the reminder notification (the page's "ঠিক আছে" button). */
    public static void dismiss(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NOTIFICATION_ID);
        } catch (Exception ignored) {
        }
    }
}
