package com.kholil.muslimpath.notify;

import android.app.AlarmManager;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Build;
import java.util.Calendar;
import java.util.TimeZone;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Stores the jamaat auto-silent windows and (re)schedules their alarms.
 *
 * Each window is {id, startMs, endMs, mode}. At startMs the phone is put
 * into the requested ringer mode (silent or vibrate); the mode the phone
 * had before is remembered and restored exactly at endMs. If Do Not
 * Disturb access has not been granted, everything silently no-ops —
 * Android forbids ringer-mode changes without it.
 *
 * v2.5 — self-healing: besides the JS-computed windows ("items"), the
 * user's settings themselves ("rules": master switch, per-waqt on/off,
 * jamaat times and durations, class start/end/days) are mirrored into
 * native preferences by the plugin. From the rules alone the native
 * side can rebuild the next 8 days of windows (regenerate), so the
 * schedule no longer depends on the WebView ever running again:
 * boot, app update (MY_PACKAGE_REPLACED), clock changes, every app
 * launch and a daily 03:00 watchdog all re-register everything. The
 * rules are only ever written when the user himself changes a setting
 * in the app — no code path resets or turns off his choices.
 */
public class JamaatSilentScheduler {
    private static final String PREFS = "jamaat_silent";
    private static final String KEY_ITEMS = "items";
    private static final String KEY_RULES = "rules";
    private static final String KEY_ACTIVE = "active";
    private static final String KEY_SAVED_MODE = "saved_mode";
    private static final String KEY_SET_MODE = "set_mode";
    private static final int CODE_BASE = 710000;
    private static final int WATCHDOG_CODE = 719999;

    private static final String[] WAQT_KEYS = {"fajr", "dhuhr", "asr", "maghrib", "isha"};
    private static final String[] WAQT_NAMES = {"ফজর", "যোহর", "আসর", "মাগরিব", "এশা"};

    public static boolean hasDndAccess(Context ctx) {
        if (Build.VERSION.SDK_INT < 23) return true;
        NotificationManager nm =
                (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        return nm != null && nm.isNotificationPolicyAccessGranted();
    }

    public static void saveAndSchedule(Context ctx, String itemsJson) {
        cancelAlarms(ctx);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_ITEMS, itemsJson).apply();
        scheduleStored(ctx);
        reconcile(ctx);
    }

    /**
     * Stores the user's auto-silent settings (the "rules") natively.
     * Called by the plugin whenever the user changes any setting; the
     * stored copy lets boot / update / watchdog receivers rebuild the
     * windows without the WebView. Never modified by any other path.
     */
    public static void saveRules(Context ctx, String rulesJson) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_RULES, rulesJson).apply();
    }

    /**
     * Rebuilds the stored windows from the saved rules and (re)registers
     * every alarm. Falls back to re-registering the previously stored
     * windows when no rules have been saved yet (e.g. first boot after
     * updating from an older version, before the app is opened once).
     */
    public static void regenerate(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String rulesJson = sp.getString(KEY_RULES, null);
        if (rulesJson == null) {
            scheduleStored(ctx);
            return;
        }
        try {
            JSONObject rules = new JSONObject(rulesJson);
            if (!rules.optBoolean("master", true)) {
                /* The user himself turned the master switch off: clear
                   the windows and alarms and restore the ringer, but
                   KEEP the rules untouched — turning it back on later
                   restores every window exactly as he left it. */
                cancelAlarms(ctx);
                sp.edit().remove(KEY_ITEMS).apply();
                applyEnd(ctx);
                scheduleWatchdog(ctx);
                return;
            }
            JSONArray items = buildItems(rules);
            cancelAlarms(ctx);
            sp.edit().putString(KEY_ITEMS, items.toString()).apply();
            scheduleStored(ctx);
            reconcile(ctx);
        } catch (Exception e) {
            scheduleStored(ctx);
        }
    }

    /**
     * Native port of the JS buildItems(): the next 8 days of windows
     * from the rules, in device-local wall time (the JS frame matches
     * device time whenever the selected district shares the device
     * timezone, as in normal use; whenever the app is opened the JS
     * recomputes and overwrites these anyway). Jamaat windows start
     * 5 minutes before the jamaat time and run for the set duration;
     * Friday's Dhuhr window is labelled জুমা, exactly as in the app.
     * The class window runs from the class start to the class end on
     * the selected days only (no early lead).
     */
    private static JSONArray buildItems(JSONObject rules) throws Exception {
        JSONArray items = new JSONArray();
        int mode = "vibrate".equals(rules.optString("mode"))
                ? AudioManager.RINGER_MODE_VIBRATE : AudioManager.RINGER_MODE_SILENT;
        JSONObject waqts = rules.optJSONObject("waqts");
        JSONObject cls = rules.optJSONObject("cls");
        long now = System.currentTimeMillis();
        Calendar base = Calendar.getInstance();
        for (int k = 0; k < 8; k++) {
            Calendar day = (Calendar) base.clone();
            day.add(Calendar.DATE, k);
            long dayNum = utcDayNum(day);
            if (waqts != null) {
                for (int wi = 0; wi < WAQT_KEYS.length; wi++) {
                    JSONObject s = waqts.optJSONObject(WAQT_KEYS[wi]);
                    if (s == null || !s.optBoolean("on", false)) continue;
                    int[] hm = parseHm(s.optString("time", ""));
                    if (hm == null) continue;
                    int dur = s.optInt("dur", 0);
                    if (dur < 5 || dur > 180) continue;
                    Calendar fr = (Calendar) day.clone();
                    fr.set(Calendar.HOUR_OF_DAY, hm[0]);
                    fr.set(Calendar.MINUTE, hm[1]);
                    fr.set(Calendar.SECOND, 0);
                    fr.set(Calendar.MILLISECOND, 0);
                    long jamaat = fr.getTimeInMillis();
                    long start = jamaat - 5 * 60000L;
                    long end = start + dur * 60000L;
                    if (end <= now) continue;
                    boolean friday = day.get(Calendar.DAY_OF_WEEK) == Calendar.FRIDAY;
                    String wn = (wi == 1 && friday) ? "জুমা" : WAQT_NAMES[wi];
                    JSONObject it = new JSONObject();
                    it.put("id", (int) ((dayNum % 100000) * 10 + wi));
                    it.put("startMs", start);
                    it.put("endMs", end);
                    it.put("mode", mode);
                    it.put("kind", "jamaat");
                    it.put("waqt", wn);
                    it.put("jamaatMs", jamaat);
                    it.put("label", possName(wn) + " জামাত — "
                            + dayPart(fr.get(Calendar.HOUR_OF_DAY)) + " " + bnTime(fr));
                    items.put(it);
                }
            }
            if (cls != null && cls.optBoolean("on", false)) {
                JSONArray days = cls.optJSONArray("days");
                int idx = day.get(Calendar.DAY_OF_WEEK) - 1; // 0 = Sunday
                if (days != null && days.length() == 7 && days.optBoolean(idx, false)) {
                    int[] sp2 = parseHm(cls.optString("start", ""));
                    int[] ep2 = parseHm(cls.optString("end", ""));
                    if (sp2 != null && ep2 != null) {
                        Calendar csC = (Calendar) day.clone();
                        csC.set(Calendar.HOUR_OF_DAY, sp2[0]);
                        csC.set(Calendar.MINUTE, sp2[1]);
                        csC.set(Calendar.SECOND, 0);
                        csC.set(Calendar.MILLISECOND, 0);
                        Calendar ceC = (Calendar) day.clone();
                        ceC.set(Calendar.HOUR_OF_DAY, ep2[0]);
                        ceC.set(Calendar.MINUTE, ep2[1]);
                        ceC.set(Calendar.SECOND, 0);
                        ceC.set(Calendar.MILLISECOND, 0);
                        long cs = csC.getTimeInMillis();
                        long ce = ceC.getTimeInMillis();
                        if (ce <= cs) ce += 86400000L;
                        if (ce > now) {
                            JSONObject it = new JSONObject();
                            it.put("id", (int) ((dayNum % 100000) * 10 + 5));
                            it.put("startMs", cs);
                            it.put("endMs", ce);
                            it.put("mode", mode);
                            it.put("kind", "class");
                            items.put(it);
                        }
                    }
                }
            }
        }
        return items;
    }

    private static int[] parseHm(String t) {
        if (t == null) return null;
        String[] p = t.split(":");
        if (p.length < 2) return null;
        try {
            int h = Integer.parseInt(p[0].trim());
            int m = Integer.parseInt(p[1].trim());
            if (h < 0 || h > 23 || m < 0 || m > 59) return null;
            return new int[]{h, m};
        } catch (Exception e) {
            return null;
        }
    }

    /** Days since epoch of the calendar's local date (matches JS dayNum). */
    private static long utcDayNum(Calendar day) {
        Calendar u = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        u.set(day.get(Calendar.YEAR), day.get(Calendar.MONTH),
                day.get(Calendar.DAY_OF_MONTH), 0, 0, 0);
        u.set(Calendar.MILLISECOND, 0);
        return u.getTimeInMillis() / 86400000L;
    }

    private static String possName(String n) {
        if ("ফজর".equals(n)) return "ফজরের";
        if ("যোহর".equals(n)) return "যোহরের";
        if ("জুমা".equals(n)) return "জুমার";
        if ("আসর".equals(n)) return "আসরের";
        if ("মাগরিব".equals(n)) return "মাগরিবের";
        if ("এশা".equals(n)) return "এশার";
        return n;
    }

    private static String dayPart(int h) {
        if (h >= 5 && h < 12) return "সকাল";
        if (h >= 12 && h < 15) return "দুপুর";
        if (h >= 15 && h < 18) return "বিকাল";
        if (h >= 18 && h < 19) return "সন্ধ্যা";
        return "রাত";
    }

    private static String bnTime(Calendar fr) {
        int h = fr.get(Calendar.HOUR_OF_DAY);
        int m = fr.get(Calendar.MINUTE);
        int h12 = h % 12;
        if (h12 == 0) h12 = 12;
        return bnD(h12) + ":" + bnD((m < 10 ? "0" : "") + m);
    }

    private static String bnD(String s) {
        String digits = "০১২৩৪৫৬৭৮৯";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= '0' && c <= '9' ? digits.charAt(c - '0') : c);
        }
        return b.toString();
    }

    private static String bnD(int n) {
        return bnD(String.valueOf(n));
    }

    /**
     * Daily watchdog (v2.5): an alarm at the next 03:00 local time.
     * When it fires, the receiver regenerates every window from the
     * saved rules and re-arms the watchdog for the following day — so
     * even if every other registration is somehow lost, the schedule
     * heals itself within a day at worst, without the app being opened.
     */
    public static void scheduleWatchdog(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, 3);
        c.set(Calendar.MINUTE, 0);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) {
            c.add(Calendar.DATE, 1);
        }
        Intent intent = new Intent(ctx, JamaatSilentReceiver.class);
        intent.setAction(JamaatSilentReceiver.ACTION_WATCHDOG);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, WATCHDOG_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.getTimeInMillis(), pi);
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.getTimeInMillis(), pi);
            }
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, c.getTimeInMillis(), pi);
        }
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

    public static void scheduleStored(Context ctx) {
        String json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ITEMS, null);
        if (json != null) {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                try {
                    JSONArray arr = new JSONArray(json);
                    long now = System.currentTimeMillis();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.getJSONObject(i);
                        int id = o.optInt("id", i);
                        long start = o.optLong("startMs", 0);
                        long end = o.optLong("endMs", 0);
                        int mode = o.optInt("mode", AudioManager.RINGER_MODE_SILENT);
                        if (end <= now) continue;
                        setAlarm(ctx, am, CODE_BASE + id * 2, end,
                                JamaatSilentReceiver.ACTION_END, mode, end);
                        if (start > now) {
                            setAlarm(ctx, am, CODE_BASE + id * 2 + 1, start,
                                    JamaatSilentReceiver.ACTION_START, mode, end,
                                    o.optString("kind", ""), o.optString("waqt", ""),
                                    o.optString("label", ""), o.optLong("jamaatMs", 0));
                        }
                    }
                } catch (Exception ignored) {
                }
            }
        }
        scheduleWatchdog(ctx);
    }

    public static void cancelAll(Context ctx) {
        cancelAlarms(ctx);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().remove(KEY_ITEMS).apply();
        applyEnd(ctx);
    }

    private static void cancelAlarms(Context ctx) {
        String json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ITEMS, null);
        if (json == null) return;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                int id = arr.getJSONObject(i).optInt("id", i);
                cancelOne(ctx, am, CODE_BASE + id * 2, JamaatSilentReceiver.ACTION_END);
                cancelOne(ctx, am, CODE_BASE + id * 2 + 1, JamaatSilentReceiver.ACTION_START);
            }
        } catch (Exception ignored) {
        }
    }

    private static void setAlarm(Context ctx, AlarmManager am, int code, long t,
                                 String action, int mode, long endMs) {
        setAlarm(ctx, am, code, t, action, mode, endMs, "", "", "", 0);
    }

    /**
     * Start alarms for jamaat windows also carry the reminder-page data
     * (kind/waqt/label/jamaatMs) so the receiver can pop the full-screen
     * "5 minutes to jamaat" page for the right waqt. Extras do not take
     * part in PendingIntent equality, so cancellation is unaffected.
     */
    private static void setAlarm(Context ctx, AlarmManager am, int code, long t,
                                 String action, int mode, long endMs,
                                 String kind, String waqt, String label,
                                 long jamaatMs) {
        Intent intent = new Intent(ctx, JamaatSilentReceiver.class);
        intent.setAction(action);
        intent.putExtra("mode", mode);
        intent.putExtra("endMs", endMs);
        if (JamaatSilentReceiver.ACTION_START.equals(action)) {
            intent.putExtra("kind", kind);
            intent.putExtra("waqt", waqt);
            intent.putExtra("label", label);
            intent.putExtra("jamaatMs", jamaatMs);
        }
        PendingIntent pi = PendingIntent.getBroadcast(ctx, code, intent,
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

    private static void cancelOne(Context ctx, AlarmManager am, int code, String action) {
        Intent intent = new Intent(ctx, JamaatSilentReceiver.class);
        intent.setAction(action);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, code, intent,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) {
            if (am != null) am.cancel(pi);
            pi.cancel();
        }
    }

    /**
     * Start-of-window entry point used by the alarm receiver (v2.3).
     * Late-delivery guard: if the system delivered this start alarm long
     * after the window already ended (inexact alarms can be deferred
     * while the phone is idle), do NOT silence the phone now — the
     * moment has passed. A one-minute grace covers trivial delays.
     */
    public static void applyStart(Context ctx, int mode, long endMs) {
        if (endMs > 0 && System.currentTimeMillis() > endMs + 60000) return;
        applyStart(ctx, mode);
    }

    /** Puts the phone into the given ringer mode, remembering the old one. */
    public static void applyStart(Context ctx, int mode) {
        if (!hasDndAccess(ctx)) return;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_ACTIVE, false)) {
            // First window to start: remember the pre-silent mode. Later,
            // overlapping windows must NOT overwrite it, so the phone goes
            // back to the mode it had before the FIRST window began.
            sp.edit()
                    .putInt(KEY_SAVED_MODE, am.getRingerMode())
                    .putBoolean(KEY_ACTIVE, true)
                    .apply();
        }
        sp.edit().putInt(KEY_SET_MODE, mode).apply();
        try {
            am.setRingerMode(mode);
        } catch (SecurityException ignored) {
        }
    }

    /** Restores the ringer mode saved by applyStart, exactly as it was. */
    public static void applyEnd(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_ACTIVE, false)) return;
        // Overlap rule: if another stored window (e.g. madrasa class time)
        // still covers this moment, stay silent — the later window's end
        // restores. The small tolerance keeps a window whose end alarm is
        // firing right now from counting as "still covering".
        if (coveringMode(ctx, System.currentTimeMillis() + 3000) >= 0) return;
        int saved = sp.getInt(KEY_SAVED_MODE, AudioManager.RINGER_MODE_NORMAL);
        int set = sp.getInt(KEY_SET_MODE, AudioManager.RINGER_MODE_SILENT);
        sp.edit().putBoolean(KEY_ACTIVE, false).apply();
        if (!hasDndAccess(ctx)) return;
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        try {
            // Only restore if the phone is still in the mode we set — if the
            // user changed it by hand meanwhile, leave their choice alone.
            if (am.getRingerMode() == set) {
                am.setRingerMode(saved);
            }
        } catch (SecurityException ignored) {
        }
    }

    /** Ringer mode of a stored window covering the given moment, or -1. */
    private static int coveringMode(Context ctx, long now) {
        String json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ITEMS, null);
        if (json == null) return -1;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                if (o.optLong("startMs", 0) <= now && now < o.optLong("endMs", 0)) {
                    return o.optInt("mode", AudioManager.RINGER_MODE_SILENT);
                }
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    /**
     * Brings the ringer state in line with the stored windows right now:
     * silences if a window currently covers this moment (e.g. after a
     * reboot mid-window), restores if a window ended while we were away.
     */
    public static void reconcile(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        boolean active = sp.getBoolean(KEY_ACTIVE, false);
        int mode = coveringMode(ctx, System.currentTimeMillis());
        if (mode >= 0) {
            applyStart(ctx, mode);
        } else if (active) {
            applyEnd(ctx);
        }
    }
}
