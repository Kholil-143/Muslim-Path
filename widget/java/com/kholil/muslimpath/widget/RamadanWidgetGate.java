package com.kholil.muslimpath.widget;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Seasonal gate for the Ramadan special widget (1.0.0).
 *
 * The RamadanWidgetProvider component ships in the manifest with
 * android:enabled="false", so outside Ramadan it does not appear
 * in the widget picker at all. This gate flips the component with
 * PackageManager.setComponentEnabledSetting exactly when the
 * effective Hijri month (Bangladesh reckoning: Umm al-Qura − 1,
 * with the Maghrib rollover — see
 * RamadanWidgetProvider.effectiveHijri) enters or leaves Ramadan
 * (month index 8):
 *
 *   - enabled at the Maghrib that begins 1 Ramadan, so the widget
 *     can be placed that first night, before the first sehri;
 *   - disabled at the Maghrib that ends the last fast (1 Shawwal
 *     begins). Disabling a widget provider makes the launcher
 *     remove any placed instance, so the widget disappears for
 *     the rest of the year and is re-added from the picker next
 *     Ramadan. That is the intended seasonal behaviour.
 *
 * Who checks, and when — no single path is trusted alone:
 *   1. A self-rescheduling alarm at every Maghrib (the shared
 *      district's Maghrib + 45s), armed by every sync. Maghrib is
 *      the only instant the effective Hijri day flips, so a daily
 *      Maghrib check can never miss the Ramadan boundary by more
 *      than the alarm's own delivery delay. Exact when the app may
 *      schedule exact alarms (it declares SCHEDULE_EXACT_ALARM /
 *      USE_EXACT_ALARM for the azan alarms), otherwise
 *      setAndAllowWhileIdle.
 *   2. RamadanWidgetGateReceiver on BOOT_COMPLETED /
 *      MY_PACKAGE_REPLACED / TIME_SET / TIMEZONE_CHANGED — covers
 *      the phone being off at Maghrib, app updates, clock changes.
 *   3. App launch (MainActivity.onCreate calls syncAndSchedule) —
 *      covers a fresh install during Ramadan and a force-stop,
 *      which cancels alarms and blocks boot delivery until the
 *      app is opened once.
 *   4. The Twilight widget's per-minute tick calls maybeSync
 *      (throttled to hourly) when that widget is placed — a backup
 *      if the alarm chain was ever broken.
 *   5. The Ramadan widget's own per-minute tick disables itself
 *      if it ever finds Ramadan already over.
 *
 * Known limits: after a fresh install the app must be opened once
 * (or the phone rebooted after an update) before any check can
 * run — Android gives a never-launched app no way to wake itself.
 * The same applies after a force-stop. And once enabled, whether
 * the widget appears in an already-open picker immediately is up
 * to the launcher; reopening the picker shows it.
 *
 * On API &lt; 24 there is no Umm al-Qura calendar, hijriParts
 * returns null, and the gate leaves the component as it is (the
 * widget then never appears — the same limit the existing
 * widgets' Hijri date and Ramadan row already have).
 */
public final class RamadanWidgetGate {

    private static final String ACTION_CHECK =
            "com.kholil.muslimpath.widget.ACTION_RAMADAN_GATE_CHECK";
    private static final int CHECK_REQUEST_CODE = 4248;

    private static final String GATE_PREFS = "ramadan_widget_gate";
    private static final String KEY_LAST_SYNC_MS = "last_sync_ms";
    private static final long MAYBE_SYNC_INTERVAL_MS = 55L * 60L * 1000L;

    private RamadanWidgetGate() {
    }

    /** Check the season now and (re)arm the next Maghrib check. */
    public static void syncAndSchedule(Context context) {
        sync(context);
        scheduleNextCheck(context);
    }

    /** Throttled sync for the Twilight widget's per-minute tick. */
    public static void maybeSync(Context context) {
        SharedPreferences prefs =
                context.getSharedPreferences(GATE_PREFS, Context.MODE_PRIVATE);
        long last = prefs.getLong(KEY_LAST_SYNC_MS, 0L);
        if (System.currentTimeMillis() - last < MAYBE_SYNC_INTERVAL_MS) {
            return;
        }
        syncAndSchedule(context);
    }

    /** Enable/disable the component to match the current season. */
    static void sync(Context context) {
        context.getSharedPreferences(GATE_PREFS, Context.MODE_PRIVATE)
                .edit().putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis()).apply();
        Calendar now = Calendar.getInstance();
        double maghrib = maghribHours(context, now);
        int[] hijri = RamadanWidgetProvider.effectiveHijri(now, maghrib);
        if (hijri == null) {
            return; // No Umm al-Qura calendar: leave the state untouched.
        }
        applyDesiredState(context, hijri[1] == 8);
    }

    /**
     * Flip the provider component if it is not already in the
     * desired state. The manifest default is disabled, so
     * COMPONENT_ENABLED_STATE_DEFAULT counts as disabled.
     * DONT_KILL_APP: flipping our own component must not kill the
     * process that is doing the flipping (the Ramadan widget's own
     * tick can be the caller).
     */
    static void applyDesiredState(Context context, boolean desiredEnabled) {
        PackageManager pm = context.getPackageManager();
        ComponentName component = new ComponentName(context, RamadanWidgetProvider.class);
        int setting = pm.getComponentEnabledSetting(component);
        boolean enabled = setting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        if (enabled == desiredEnabled) {
            return;
        }
        pm.setComponentEnabledSetting(component,
                desiredEnabled
                        ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP);
        if (desiredEnabled) {
            // Normally nothing is placed yet (it was unplaceable
            // while disabled); refresh anyway in case a launcher
            // kept an instance across the disable.
            RamadanWidgetProvider.refreshAll(context);
        } else {
            RamadanWidgetProvider.cancelMinuteTick(context);
        }
    }

    // ------------------------------------------------------------------
    // The daily Maghrib check alarm
    // ------------------------------------------------------------------

    private static PendingIntent checkIntent(Context context) {
        Intent intent = new Intent(context, RamadanWidgetGateReceiver.class);
        intent.setAction(ACTION_CHECK);
        return PendingIntent.getBroadcast(context, CHECK_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void scheduleNextCheck(Context context) {
        AlarmManager alarmManager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        long triggerMs = nextMaghribMs(context);
        PendingIntent pending = checkIntent(context);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    && (Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                            || alarmManager.canScheduleExactAlarms())) {
                alarmManager.setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, triggerMs, pending);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, triggerMs, pending);
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, triggerMs, pending);
            }
        } catch (Exception e) {
            // Exact-alarm permission revoked between check and set,
            // etc.: fall back to an inexact idle-proof alarm so the
            // chain never dies silently.
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    alarmManager.setAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, triggerMs, pending);
                }
            } catch (Exception ignored) {
                // Boot / app-launch / Twilight-tick checks still apply.
            }
        }
    }

    /** Next Maghrib instant (+45s, so the rollover has happened),
     *  for the shared district. Falls back to tomorrow 00:05 when
     *  Maghrib cannot be computed (e.g. polar day/night). */
    private static long nextMaghribMs(Context context) {
        Calendar now = Calendar.getInstance();
        long nowMs = now.getTimeInMillis();
        for (int addDays = 0; addDays <= 1; addDays++) {
            Calendar day = (Calendar) now.clone();
            day.add(Calendar.DAY_OF_MONTH, addDays);
            double maghrib = maghribHours(context, day);
            if (Double.isNaN(maghrib)) {
                continue;
            }
            Calendar startOfDay = (Calendar) day.clone();
            startOfDay.set(Calendar.HOUR_OF_DAY, 0);
            startOfDay.set(Calendar.MINUTE, 0);
            startOfDay.set(Calendar.SECOND, 0);
            startOfDay.set(Calendar.MILLISECOND, 0);
            long trigger = startOfDay.getTimeInMillis()
                    + Math.round(maghrib * 3600000.0) + 45000L;
            if (trigger > nowMs + 60000L) {
                return trigger;
            }
        }
        Calendar fallback = (Calendar) now.clone();
        fallback.add(Calendar.DAY_OF_MONTH, 1);
        fallback.set(Calendar.HOUR_OF_DAY, 0);
        fallback.set(Calendar.MINUTE, 5);
        fallback.set(Calendar.SECOND, 0);
        fallback.set(Calendar.MILLISECOND, 0);
        return fallback.getTimeInMillis();
    }

    /** The shared district's Maghrib (fractional hours) for a day. */
    private static double maghribHours(Context context, Calendar day) {
        SharedPreferences prefs = context.getSharedPreferences(
                PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
        double latitude = prefs.getFloat(PrayerWidgetProvider.KEY_LATITUDE,
                (float) PrayerWidgetProvider.DEFAULT_LATITUDE);
        double longitude = prefs.getFloat(PrayerWidgetProvider.KEY_LONGITUDE,
                (float) PrayerWidgetProvider.DEFAULT_LONGITUDE);
        double timeZone = TimeZone.getDefault().getOffset(day.getTimeInMillis()) / 3600000.0;
        PrayerTimes.Result times = PrayerTimes.compute(
                day.get(Calendar.YEAR), day.get(Calendar.MONTH) + 1,
                day.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);
        return times.maghrib;
    }
}
