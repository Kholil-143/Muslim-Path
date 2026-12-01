package com.kholil.muslimpath.notify;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * Auto-silent at jamaat time (v2.21).
 * JS calls via Capacitor.nativePromise('JamaatSilent', ...):
 *   schedule({items:[{id, startMs, endMs, mode}]}) — stores the silent
 *     windows and (re)schedules one start + one end alarm per window.
 *     mode is an AudioManager ringer-mode constant (0 = silent,
 *     1 = vibrate). startMs is already jamaat time minus the 5-minute
 *     lead; endMs is when the previous ringer mode is restored.
 *   cancelAll() — cancels every window and restores the ringer mode if a
 *     window is currently active.
 *   checkDndAccess() — whether the user has granted Do Not Disturb
 *     (notification policy) access, without which Android will not let
 *     the app change the ringer mode.
 *   openDndSettings() — opens the system Do Not Disturb access page.
 *   checkExactAlarm() — whether the app may schedule exact alarms
 *     (v2.3). Without this, Android 12+ only allows inexact alarms,
 *     which the system may defer past a whole silent window while the
 *     phone is idle — the window then silently never happens.
 *   openExactAlarmSettings() — opens the "Alarms & reminders" page.
 *   checkFullScreenIntent() — whether the app may use full-screen
 *     intents (v2.3), which is how the jamaat reminder page pops up
 *     when a silent window starts. On Android 14+ this is a separate
 *     per-app permission the user grants once.
 *   openFullScreenIntentSettings() — opens that permission page.
 *   saveRules({rules}) — v2.5: mirrors the user's auto-silent settings
 *     natively, so boot / app-update / watchdog receivers can rebuild
 *     the windows without the WebView. schedule() also accepts the
 *     rules alongside the items and stores them the same way.
 *   checkBatteryOpt() — v2.5: whether the app is exempt from battery
 *     optimisation, without which the system may kill the scheduler.
 *   openBatteryOptSettings() — asks for that exemption.
 */
@CapacitorPlugin(name = "JamaatSilent")
public class JamaatSilentPlugin extends Plugin {

    @PluginMethod
    public void schedule(PluginCall call) {
        JSArray items = call.getArray("items");
        if (items == null) {
            call.reject("items missing");
            return;
        }
        JSObject rules = call.getObject("rules");
        if (rules != null) {
            JamaatSilentScheduler.saveRules(getContext(), rules.toString());
        }
        JamaatSilentScheduler.saveAndSchedule(getContext(), items.toString());
        JSObject ret = new JSObject();
        ret.put("scheduled", JamaatSilentScheduler.countStored(getContext()));
        call.resolve(ret);
    }

    @PluginMethod
    public void saveRules(PluginCall call) {
        JSObject rules = call.getObject("rules");
        if (rules == null) {
            call.reject("rules missing");
            return;
        }
        JamaatSilentScheduler.saveRules(getContext(), rules.toString());
        call.resolve();
    }

    @PluginMethod
    public void checkBatteryOpt(PluginCall call) {
        boolean granted = true;
        if (Build.VERSION.SDK_INT >= 23) {
            PowerManager pm = (PowerManager) getContext()
                    .getSystemService(Context.POWER_SERVICE);
            granted = pm != null && pm.isIgnoringBatteryOptimizations(
                    getContext().getPackageName());
        }
        JSObject ret = new JSObject();
        ret.put("granted", granted);
        call.resolve(ret);
    }

    @PluginMethod
    public void openBatteryOptSettings(PluginCall call) {
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= 23) {
                i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getContext().getPackageName()));
            } else {
                i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getContext().getPackageName()));
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            try {
                Intent i2 = new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS);
                i2.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i2);
                call.resolve();
            } catch (Exception e2) {
                call.reject("settings unavailable");
            }
        }
    }

    /**
     * v3.2 (FIX 13): the Settings card's one-minute self-test. Schedules
     * a real silent window (start in 60 s, restore 60 s later) through
     * the identical alarm path as a jamaat window, so Khalilur can
     * prove the whole chain on the spot; the outcome lands in the
     * diagnose data (test stamps + the usual firing/start/end records).
     */
    @PluginMethod
    public void scheduleTest(PluginCall call) {
        org.json.JSONObject r =
                JamaatSilentScheduler.scheduleTestWindow(getContext());
        JSObject ret = new JSObject();
        try {
            ret.put("startMs", r.optLong("startMs", 0));
            ret.put("endMs", r.optLong("endMs", 0));
        } catch (Exception ignored) {
        }
        call.resolve(ret);
    }

    /**
     * v3.2 (FIX 13): opens this app's system details page — the place
     * where the OEM controls that have no Android API live (Samsung /
     * Vivo / Xiaomi battery mode, Autostart, "never sleeping apps").
     * The Settings card's guidance block points here.
     */
    @PluginMethod
    public void openAppDetails(PluginCall call) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getContext().getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            call.reject("settings unavailable");
        }
    }

    /**
     * v2.7: one-call diagnostics for the auto-silent Settings card —
     * the permission states plus everything the native side recorded
     * about itself (stored windows, next window, last alarm firing,
     * last start/end outcomes, last skip reason, regeneration stats).
     * Until v2.6 every native failure was invisible from the app.
     */
    @PluginMethod
    public void diagnose(PluginCall call) {
        JSObject ret = new JSObject();
        try {
            org.json.JSONObject d = JamaatSilentScheduler.diagnoseData(getContext());
            java.util.Iterator<String> keys = d.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                ret.put(k, d.get(k));
            }
        } catch (Exception ignored) {
        }
        ret.put("dndGranted", JamaatSilentScheduler.hasDndAccess(getContext()));
        boolean exact = true;
        if (Build.VERSION.SDK_INT >= 31) {
            AlarmManager am = (AlarmManager) getContext()
                    .getSystemService(Context.ALARM_SERVICE);
            exact = am != null && am.canScheduleExactAlarms();
        }
        ret.put("exactGranted", exact);
        boolean batt = true;
        if (Build.VERSION.SDK_INT >= 23) {
            PowerManager pm = (PowerManager) getContext()
                    .getSystemService(Context.POWER_SERVICE);
            batt = pm != null && pm.isIgnoringBatteryOptimizations(
                    getContext().getPackageName());
        }
        ret.put("batteryExempt", batt);
        call.resolve(ret);
    }

    @PluginMethod
    public void cancelAll(PluginCall call) {
        JamaatSilentScheduler.cancelAll(getContext());
        call.resolve();
    }

    /**
     * v2.9 (Change 16): returns (and clears) a pending "open this view"
     * request stashed by MainActivity from a notification launch intent —
     * e.g. "amal" from the 21:30 Amal Tracker reminder.
     */
    @PluginMethod
    public void consumePendingView(PluginCall call) {
        android.content.SharedPreferences sp =
                getContext().getSharedPreferences("mp_nav", android.content.Context.MODE_PRIVATE);
        String v = sp.getString("pending_view", "");
        if (v != null && !v.isEmpty()) {
            sp.edit().remove("pending_view").apply();
        }
        JSObject ret = new JSObject();
        ret.put("view", v == null ? "" : v);
        call.resolve(ret);
    }

    @PluginMethod
    public void checkDndAccess(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("granted", JamaatSilentScheduler.hasDndAccess(getContext()));
        call.resolve(ret);
    }

    @PluginMethod
    public void checkExactAlarm(PluginCall call) {
        boolean granted = true;
        if (Build.VERSION.SDK_INT >= 31) {
            AlarmManager am = (AlarmManager) getContext()
                    .getSystemService(Context.ALARM_SERVICE);
            granted = am != null && am.canScheduleExactAlarms();
        }
        JSObject ret = new JSObject();
        ret.put("granted", granted);
        call.resolve(ret);
    }

    @PluginMethod
    public void openExactAlarmSettings(PluginCall call) {
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= 31) {
                i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                        Uri.parse("package:" + getContext().getPackageName()));
            } else {
                i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getContext().getPackageName()));
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            call.reject("settings unavailable");
        }
    }

    @PluginMethod
    public void checkFullScreenIntent(PluginCall call) {
        boolean granted = true;
        if (Build.VERSION.SDK_INT >= 34) {
            NotificationManager nm = (NotificationManager) getContext()
                    .getSystemService(Context.NOTIFICATION_SERVICE);
            granted = nm != null && nm.canUseFullScreenIntent();
        }
        JSObject ret = new JSObject();
        ret.put("granted", granted);
        call.resolve(ret);
    }

    @PluginMethod
    public void openFullScreenIntentSettings(PluginCall call) {
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= 34) {
                i = new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        Uri.parse("package:" + getContext().getPackageName()));
            } else {
                i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getContext().getPackageName()));
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            call.reject("settings unavailable");
        }
    }

    @PluginMethod
    public void openDndSettings(PluginCall call) {
        try {
            Intent i = new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            getContext().startActivity(i);
            call.resolve();
        } catch (Exception e) {
            call.reject("settings unavailable");
        }
    }
}
