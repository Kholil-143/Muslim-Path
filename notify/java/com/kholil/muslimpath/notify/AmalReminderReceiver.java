package com.kholil.muslimpath.notify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * v2.9 (Change 16): posts the daily 21:30 Amal Tracker reminder and chains
 * the next day's alarm. Tapping the notification opens the app at the Amal
 * Tracker section (the launch intent carries mp_open_view=amal, which
 * MainActivity stashes for the WebView to consume).
 *
 * 1.0.0 (smart reminder): if today's amal is already complete — the
 * JS side pushes DailyNotify.setAmalDone({date, done}), stored in the
 * "amal_state" prefs as done_date/done — tonight's notification is
 * skipped. Tomorrow's alarm is chained either way.
 */
public class AmalReminderReceiver extends BroadcastReceiver {
    public static final String CHANNEL_ID = "amal_reminder";
    private static final int NOTIFY_ID = 2130;
    static final String PREFS = "amal_state";
    static final String KEY_DONE_DATE = "done_date";
    static final String KEY_DONE = "done";

    /** True when the JS tracker reported today (device-local date,
        "yyyy-MM-dd") as fully done. */
    static boolean amalDoneToday(Context context) {
        try {
            SharedPreferences sp =
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (!sp.getBoolean(KEY_DONE, false)) return false;
            String today = new SimpleDateFormat("yyyy-MM-dd", Locale.US)
                    .format(new Date());
            return today.equals(sp.getString(KEY_DONE_DATE, ""));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (amalDoneToday(context)) {
                // Amal already complete today: stay silent tonight,
                // but still chain tomorrow below.
            } else {
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                if (Build.VERSION.SDK_INT >= 26) {
                    NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                            "আমল ট্র্যাকার", NotificationManager.IMPORTANCE_DEFAULT);
                    ch.setDescription("প্রতিদিন রাত ৯:৩০-এ আমল ট্র্যাকারের রিমাইন্ডার");
                    nm.createNotificationChannel(ch);
                }
                PendingIntent content = null;
                Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
                if (launch != null) {
                    launch.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    launch.putExtra("mp_open_view", "amal");
                    content = PendingIntent.getActivity(context, NOTIFY_ID, launch,
                            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                }
                Notification.Builder b = Build.VERSION.SDK_INT >= 26
                        ? new Notification.Builder(context, CHANNEL_ID)
                        : new Notification.Builder(context);
                b.setSmallIcon(context.getApplicationInfo().icon)
                        .setContentTitle("আমল ট্র্যাকার")
                        .setContentText("আজকের আমলগুলো ট্র্যাকারে টিক দিয়ে রাখুন।")
                        .setStyle(new Notification.BigTextStyle()
                                .bigText("আজকের আমলগুলো ট্র্যাকারে টিক দিয়ে রাখুন।"))
                        .setAutoCancel(true);
                if (content != null) b.setContentIntent(content);
                nm.notify(NOTIFY_ID, b.build());
            }
            }
        } catch (Exception ignored) {}
        // Chain tomorrow's reminder regardless of notification outcome.
        AmalReminderScheduler.ensure(context);
    }
}
