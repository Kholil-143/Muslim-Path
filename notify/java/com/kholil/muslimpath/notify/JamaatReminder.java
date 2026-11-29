package com.kholil.muslimpath.notify;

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

    public static void show(Context ctx, String label) {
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
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_HIGH);
            }
            nm.notify(NOTIFICATION_ID, b.build());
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
