package com.kholil.muslimpath.notify;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import java.util.Calendar;

/**
 * v2.9 (Change 16): schedules the daily 21:30 Amal Tracker reminder with
 * the same highest-reliability delivery as the auto-silent alarms
 * (setAlarmClock). Re-registered on every app launch (MainActivity), after
 * boot / app update / clock changes (DailyNotifyBootReceiver), and by the
 * receiver itself each time it fires (chaining the next day).
 */
public class AmalReminderScheduler {
    private static final int CODE = 0x2130;

    public static void ensure(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent intent = new Intent(ctx, AmalReminderReceiver.class);
            PendingIntent pi = PendingIntent.getBroadcast(ctx, CODE, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Intent show = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
            PendingIntent showPi = null;
            if (show != null) {
                showPi = PendingIntent.getActivity(ctx, CODE, show,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            }
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(next2130(), showPi), pi);
        } catch (Exception ignored) {}
    }

    static long next2130() {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 21);
        c.set(Calendar.MINUTE, 30);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) {
            c.add(Calendar.DAY_OF_YEAR, 1);
        }
        return c.getTimeInMillis();
    }
}
