package com.kholil.muslimpath.notify;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v3.8 — native azan alarms.
 *
 * Until v3.7 the waqt azan alarms lived only in a WebView
 * setInterval: they could ring solely while the app was open, so an
 * enabled Fajr alarm stayed silent all night with the app closed
 * and the phone asleep. The web layer now hands the enabled alarms'
 * exact trigger instants for the next 7 days to the DailyNotify
 * plugin (scheduleAzanAlarms), which stores them here; this class
 * registers one exact AlarmManager alarm per item, aimed at
 * AzanAlarmReceiver. The stored copy lets DailyNotifyBootReceiver
 * re-register everything after a reboot / app update / clock change
 * without the app being opened.
 *
 * Items: [{id, epochMs, waqt, sound, label}] — sound is the bundled
 * azan's base name ("makkah", "madinah", "alafasy", "alafasyfajr",
 * "fakhry"); label is the Bengali waqt name for the notification.
 * Scheduling mirrors DailyNotifyScheduler: exact when the platform
 * allows (SCHEDULE_EXACT_ALARM / USE_EXACT_ALARM are both already in
 * the manifest), inexact-while-idle otherwise — never a silent drop.
 */
public class AzanAlarmScheduler {
    private static final String PREFS = "azan_alarms";
    private static final String KEY_ITEMS = "items";

    public static void saveAndSchedule(Context ctx, String itemsJson) {
        cancelAll(ctx);
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_ITEMS, itemsJson).apply();
        scheduleStored(ctx);
    }

    public static int countStored(Context ctx) {
        String json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ITEMS, null);
        if (json == null) return 0;
        try {
            return new JSONArray(json).length();
        } catch (Exception e) {
            return 0;
        }
    }

    /** True when exact alarms may be scheduled on this device. */
    public static boolean canScheduleExact(Context ctx) {
        if (Build.VERSION.SDK_INT < 31) return true;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        return am != null && am.canScheduleExactAlarms();
    }

    public static void scheduleStored(Context ctx) {
        String json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ITEMS, null);
        if (json == null) return;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try {
            JSONArray arr = new JSONArray(json);
            long now = System.currentTimeMillis();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                long t = o.optLong("epochMs", 0);
                if (t <= now) continue;
                int id = o.optInt("id", i);
                Intent intent = new Intent(ctx, AzanAlarmReceiver.class);
                intent.putExtra("waqt", o.optString("waqt", ""));
                intent.putExtra("sound", o.optString("sound", "makkah"));
                intent.putExtra("label", o.optString("label", ""));
                intent.putExtra("epochMs", t);
                PendingIntent pi = PendingIntent.getBroadcast(ctx, id, intent,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                try {
                    if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
                    } else {
                        am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
                    }
                } catch (SecurityException e) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pi);
                }
            }
        } catch (Exception ignored) {
        }
    }

    public static void cancelAll(Context ctx) {
        String json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ITEMS, null);
        if (json != null) {
            try {
                JSONArray arr = new JSONArray(json);
                AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
                for (int i = 0; i < arr.length(); i++) {
                    int id = arr.getJSONObject(i).optInt("id", i);
                    Intent intent = new Intent(ctx, AzanAlarmReceiver.class);
                    PendingIntent pi = PendingIntent.getBroadcast(ctx, id, intent,
                            PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
                    if (pi != null) {
                        if (am != null) am.cancel(pi);
                        pi.cancel();
                    }
                }
            } catch (Exception ignored) {
            }
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_ITEMS).apply();
    }
}
