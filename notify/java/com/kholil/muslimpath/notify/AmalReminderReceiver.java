package com.kholil.muslimpath.notify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * v2.9 (Change 16): posts the daily 21:30 Amal Tracker reminder and chains
 * the next day's alarm. Tapping the notification opens the app at the Amal
 * Tracker section (the launch intent carries mp_open_view=amal, which
 * MainActivity stashes for the WebView to consume).
 */
public class AmalReminderReceiver extends BroadcastReceiver {
    public static final String CHANNEL_ID = "amal_reminder";
    private static final int NOTIFY_ID = 2130;

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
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
        } catch (Exception ignored) {}
        // Chain tomorrow's reminder regardless of notification outcome.
        AmalReminderScheduler.ensure(context);
    }
}
