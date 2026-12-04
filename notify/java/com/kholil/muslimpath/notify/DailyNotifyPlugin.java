package com.kholil.muslimpath.notify;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import com.kholil.muslimpath.widget.ColorfulPrayerWidgetProvider;
import com.kholil.muslimpath.widget.CompactPrayerWidgetProvider;
import com.kholil.muslimpath.widget.PrayerWidgetProvider;
import org.json.JSONObject;

/**
 * Daily ayah & hadith notifications (v2.9).
 * JS calls via Capacitor.nativePromise('DailyNotify', ...):
 *   schedule({items:[{id, epochMs, title, body, bigText}]}) — stores the
 *     items and (re)schedules one AlarmManager alarm per item.
 *   cancelAll() — cancels every stored alarm.
 *   checkPermission() / requestPermission() — POST_NOTIFICATIONS (API 33+).
 *   setMosqueJamaat({fajr, dhuhr, asr, maghrib, isha, jumuah,
 *     enabled}) —
 *     v3.6: the "আমার মসজিদ" (My Mosque) save. The six jamaat times
 *     from that form ("HH:MM", empty = not set) become the jamaat
 *     reminder rules and the schedule is rebuilt natively. v4.0:
 *     the save also carries the reminder's master switch state
 *     ("enabled"; absent = keep the stored switch state).
 *   setJamaatReminderEnabled({enabled}) —
 *     v4.0: the master ON/OFF switch for the jamaat reminder in the
 *     "আমার মসজিদ" section (default OFF for everyone). Flips the
 *     native enabled flag and regenerates at once: OFF cancels
 *     every scheduled reminder alarm; ON rebuilds the schedule
 *     from the currently saved rules.
 *   consumePendingView() — returns (and clears) a pending "open this
 *     view" request stashed by MainActivity from a notification launch
 *     intent (e.g. "amal" from the 21:30 Amal Tracker reminder).
 *     Moved here in the v3.5 repair: it used to live on the deleted
 *     auto-silent plugin, but was never part of that feature.
 *   scheduleAzanAlarms({items:[{id, epochMs, waqt, sound, label}]}) —
 *     v3.8: native waqt azan alarms. Stores the items and registers
 *     one exact AlarmManager alarm per item (AzanAlarmScheduler);
 *     resolves {scheduled, exact} — exact=false means the platform
 *     withheld exact-alarm permission and inexact alarms were used
 *     instead (the azan still fires; JS may then ask for the
 *     permission via requestExactAlarm).
 *   cancelAzanAlarms() — cancels every native azan alarm.
 *   stopAzan() — stops a currently playing native azan.
 *   checkExactAlarm() / requestExactAlarm() — the exact-alarm
 *     permission state / the system settings screen for it
 *     (API 31+; USE_EXACT_ALARM in the manifest normally makes this
 *     unnecessary on API 33+).
 *   setWidgetLocation({name, lat, lng}) —
 *     v4.5: the home-screen widgets keep their OWN location in the
 *     "daily_islam_widget" prefs (written until now only by the
 *     widget district picker), so they ignored the app's location —
 *     GPS included. JS now pushes the app's CURRENT location here on
 *     every location change (and once at start); this writes the
 *     same three prefs and refreshes every placed widget of all
 *     three providers, making the app the single source of truth.
 *     A manual pick in WidgetConfigActivity still works until the
 *     next app-location change overwrites it.
 */
@CapacitorPlugin(name = "DailyNotify", permissions = {
        @Permission(alias = DailyNotifyPlugin.PERM_ALIAS, strings = { Manifest.permission.POST_NOTIFICATIONS })
})
public class DailyNotifyPlugin extends Plugin {
    static final String PERM_ALIAS = "notifications";

    @PluginMethod
    public void schedule(PluginCall call) {
        JSArray items = call.getArray("items");
        if (items == null) {
            call.reject("items missing");
            return;
        }
        DailyNotifyScheduler.saveAndSchedule(getContext(), items.toString());
        JSObject ret = new JSObject();
        ret.put("scheduled", DailyNotifyScheduler.countStored(getContext()));
        call.resolve(ret);
    }

    @PluginMethod
    public void consumePendingView(PluginCall call) {
        SharedPreferences sp =
                getContext().getSharedPreferences("mp_nav", Context.MODE_PRIVATE);
        String v = sp.getString("pending_view", "");
        if (v != null && !v.isEmpty()) {
            sp.edit().remove("pending_view").apply();
        }
        JSObject ret = new JSObject();
        ret.put("view", v == null ? "" : v);
        call.resolve(ret);
    }

    /**
     * v3.6: writes the My Mosque jamaat times into the reminder
     * rules (primary + backup copies in the "jamaat_silent" prefs)
     * and regenerates the schedule. A waqt with a valid time is on,
     * an empty/invalid one is off; master follows the v4.0 switch
     * (the "enabled" argument, or the stored switch state when the
     * argument is absent). Durations are the
     * old settings UI's per-waqt defaults (fajr 25, dhuhr 20,
     * asr 15, maghrib 15, isha 20, jumuah 20 minutes) — in the
     * reminder-only world the duration is just the receiver's
     * late-delivery guard window. Friday's window uses the জুম'আ
     * time when one is set (see JamaatReminderScheduler).
     *
     * This is the only writer of the rules since the old settings
     * UI was removed, and it runs ONLY on an explicit My Mosque
     * save — never on upgrade or app start — so rules saved by the
     * old UI keep working untouched until the user saves here.
     */
    @PluginMethod
    public void setMosqueJamaat(PluginCall call) {
        try {
            JSONObject waqts = new JSONObject();
            waqts.put("fajr", waqtRule(call, "fajr", 25));
            waqts.put("dhuhr", waqtRule(call, "dhuhr", 20));
            waqts.put("asr", waqtRule(call, "asr", 15));
            waqts.put("maghrib", waqtRule(call, "maghrib", 15));
            waqts.put("isha", waqtRule(call, "isha", 20));
            JSONObject rules = new JSONObject();
            Boolean enabledArg = call.getBoolean("enabled");
            boolean enabled = enabledArg != null ? enabledArg
                    : JamaatReminderScheduler.isEnabled(getContext());
            rules.put("master", enabled);
            rules.put("waqts", waqts);
            rules.put("jumuah", waqtRule(call, "jumuah", 20));
            String json = rules.toString();
            SharedPreferences sp = getContext().getSharedPreferences(
                    "jamaat_silent", Context.MODE_PRIVATE);
            sp.edit().putString("rules", json)
                    .putString("rules_backup", json).apply();
            JamaatReminderScheduler.setEnabled(getContext(), enabled);
            JamaatReminderScheduler.regenerate(getContext());
            JSObject ret = new JSObject();
            ret.put("ok", true);
            call.resolve(ret);
        } catch (Exception e) {
            call.reject("setMosqueJamaat failed: " + e.getMessage());
        }
    }

    /**
     * v4.0: the master switch for the jamaat reminder. Records the
     * new state natively (which also keeps the stored rules' master
     * field in step) and regenerates immediately, so toggling takes
     * effect at once without a My Mosque form re-save: OFF cancels
     * every scheduled reminder alarm, ON rebuilds the schedule from
     * the currently saved rules exactly as a save would.
     */
    @PluginMethod
    public void setJamaatReminderEnabled(PluginCall call) {
        Boolean enabled = call.getBoolean("enabled");
        if (enabled == null) {
            call.reject("enabled missing");
            return;
        }
        JamaatReminderScheduler.setEnabled(getContext(), enabled);
        JamaatReminderScheduler.regenerate(getContext());
        JSObject ret = new JSObject();
        ret.put("ok", true);
        ret.put("enabled", enabled);
        call.resolve(ret);
    }

    /** One waqt's rule entry from a "HH:MM" plugin argument. */
    private static JSONObject waqtRule(PluginCall call, String key, int dur)
            throws Exception {
        String t = call.getString(key, "");
        boolean ok = isHm(t);
        JSONObject w = new JSONObject();
        w.put("on", ok);
        w.put("time", ok ? t.trim() : "");
        w.put("dur", dur);
        return w;
    }

    /** Strict "H:MM"/"HH:MM" 24-hour check (mirrors the scheduler's
        parseHm acceptance). */
    private static boolean isHm(String t) {
        if (t == null) return false;
        String[] p = t.trim().split(":");
        if (p.length < 2) return false;
        try {
            int h = Integer.parseInt(p[0].trim());
            int m = Integer.parseInt(p[1].trim());
            return h >= 0 && h <= 23 && m >= 0 && m <= 59;
        } catch (Exception e) {
            return false;
        }
    }

    /* ---------------- v4.5: widgets follow the app location ---------------- */

    @PluginMethod
    public void setWidgetLocation(PluginCall call) {
        String name = call.getString("name", "");
        Double lat = call.getDouble("lat");
        Double lng = call.getDouble("lng");
        if (lat == null || lng == null) {
            call.reject("lat/lng missing");
            return;
        }
        Context ctx = getContext();
        SharedPreferences sp = ctx.getSharedPreferences(
                PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
        sp.edit()
                .putString(PrayerWidgetProvider.KEY_DISTRICT, name == null ? "" : name)
                .putFloat(PrayerWidgetProvider.KEY_LATITUDE, lat.floatValue())
                .putFloat(PrayerWidgetProvider.KEY_LONGITUDE, lng.floatValue())
                .apply();
        PrayerWidgetProvider.refreshAll(ctx);
        CompactPrayerWidgetProvider.refreshAll(ctx);
        ColorfulPrayerWidgetProvider.refreshAll(ctx);
        JSObject ret = new JSObject();
        ret.put("ok", true);
        call.resolve(ret);
    }

    @PluginMethod
    public void cancelAll(PluginCall call) {
        DailyNotifyScheduler.cancelAll(getContext());
        call.resolve();
    }

    /* ---------------- v3.8: native azan alarms ---------------- */

    @PluginMethod
    public void scheduleAzanAlarms(PluginCall call) {
        JSArray items = call.getArray("items");
        if (items == null) {
            call.reject("items missing");
            return;
        }
        AzanAlarmScheduler.saveAndSchedule(getContext(), items.toString());
        JSObject ret = new JSObject();
        ret.put("scheduled", AzanAlarmScheduler.countStored(getContext()));
        ret.put("exact", AzanAlarmScheduler.canScheduleExact(getContext()));
        call.resolve(ret);
    }

    @PluginMethod
    public void cancelAzanAlarms(PluginCall call) {
        AzanAlarmScheduler.cancelAll(getContext());
        call.resolve();
    }

    @PluginMethod
    public void stopAzan(PluginCall call) {
        AzanPlayService.stop(getContext());
        call.resolve();
    }

    @PluginMethod
    public void checkExactAlarm(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("granted", AzanAlarmScheduler.canScheduleExact(getContext()));
        call.resolve(ret);
    }

    @PluginMethod
    public void requestExactAlarm(PluginCall call) {
        boolean can = AzanAlarmScheduler.canScheduleExact(getContext());
        if (!can && Build.VERSION.SDK_INT >= 31) {
            try {
                Intent i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
                i.setData(Uri.parse("package:" + getContext().getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                getContext().startActivity(i);
            } catch (Exception ignored) {
            }
        }
        JSObject ret = new JSObject();
        ret.put("granted", can);
        call.resolve(ret);
    }

    @PluginMethod
    public void checkPermission(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("granted", hasPermission());
        call.resolve(ret);
    }

    @PluginMethod
    public void requestPermission(PluginCall call) {
        if (Build.VERSION.SDK_INT < 33 || hasPermission()) {
            JSObject ret = new JSObject();
            ret.put("granted", hasPermission());
            call.resolve(ret);
            return;
        }
        requestPermissionForAlias(PERM_ALIAS, call, "permCallback");
    }

    @PermissionCallback
    private void permCallback(PluginCall call) {
        JSObject ret = new JSObject();
        ret.put("granted", hasPermission());
        call.resolve(ret);
    }

    private boolean hasPermission() {
        Context ctx = getContext();
        if (Build.VERSION.SDK_INT >= 33) {
            return ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        android.app.NotificationManager nm =
                (android.app.NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.areNotificationsEnabled();
    }
}
