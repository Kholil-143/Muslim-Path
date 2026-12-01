package com.kholil.muslimpath.notify;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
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

    /* v2.7 — diagnostics: every alarm firing, every applied/skipped
       window and every regeneration leaves a trace in the same prefs,
       readable through the plugin's diagnose() and shown in the app's
       auto-silent Settings card. Until v2.6 every failure path in this
       class returned silently, so a broken chain was invisible: the
       settings screen showed everything green while nothing ever
       fired. These keys are the fix for that blindness — they never
       influence scheduling, they only record what actually happened. */
    private static final String KEY_LAST_FIRING_AT = "last_firing_at";
    private static final String KEY_LAST_FIRING_ACTION = "last_firing_action";
    private static final String KEY_LAST_START_AT = "last_start_at";
    private static final String KEY_LAST_START_RESULT = "last_start_result";
    private static final String KEY_LAST_END_AT = "last_end_at";
    private static final String KEY_LAST_END_RESULT = "last_end_result";
    private static final String KEY_LAST_SKIP_REASON = "last_skip_reason";
    private static final String KEY_LAST_SKIP_AT = "last_skip_at";
    private static final String KEY_LAST_REGEN_AT = "last_regen_at";
    private static final String KEY_LAST_REGEN_WINDOWS = "last_regen_windows";
    private static final String KEY_RULES_PRESENT = "rules_present";
    /* v2.7 Prong A: a redundant second copy of the rules, written on
       every validated saveRules(). If the primary copy is ever
       unreadable (partial write, storage corruption, format drift),
       regenerate() falls back to this copy — and heals the primary
       from it — instead of silently scheduling zero windows. */
    private static final String KEY_RULES_BACKUP = "rules_backup";
    private static final String KEY_LAST_RECOVERY_AT = "last_recovery_at";
    private static final String KEY_LAST_RECOVERY_SOURCE = "last_recovery_source";
    private static final String KEY_LAST_ALERT_AT = "last_alert_at";
    private static final String KEY_LAST_ALERT_REASON = "last_alert_reason";
    private static final String ALERT_CHANNEL = "auto_silent_alerts";
    private static final int ALERT_ID = 720002;
    private static final long ALERT_THROTTLE_MS = 6L * 3600L * 1000L;

    public static final String RESULT_APPLIED = "APPLIED";
    public static final String RESULT_NO_DND = "NO_DND";
    public static final String RESULT_LATE = "LATE_DISCARDED";
    public static final String RESULT_EXCEPTION = "EXCEPTION";
    public static final String RESULT_NO_RULES = "NO_RULES";
    public static final String RESULT_ZERO_WINDOWS = "ZERO_WINDOWS";
    public static final String RESULT_PARSE_FAIL = "PARSE_FAIL";
    public static final String RESULT_RESTORED = "RESTORED";
    public static final String RESULT_KEPT_OVERLAP = "KEPT_BY_OVERLAP";
    /* v3.2 (FIX 13): the restore was skipped because the user changed
       the ringer mode by hand during the window. Until now this path
       recorded nothing, so the diagnose line kept showing an older,
       misleading end result. */
    public static final String RESULT_SKIPPED_MANUAL = "SKIPPED_MANUAL";

    /* v3.2 (FIX 13): one-minute self-test window stamps. The Settings
       card's test button schedules a REAL window through the identical
       alarm-clock path (dedicated request codes below, kind="test"),
       so the whole chain — alarm delivery, receiver, ringer change,
       restore — can be proven in two minutes instead of waiting for
       the next jamaat. These stamps let diagnose() report whether
       the test alarm actually arrived and what the start did. The
       codes sit far outside the window-code range (CODE_BASE +
       id * 2 with day-derived ids) and can never collide with a
       real window's PendingIntent. */
    private static final String KEY_TEST_SCHEDULED_AT = "test_scheduled_at";
    private static final String KEY_TEST_START_MS = "test_start_ms";
    private static final String KEY_TEST_END_MS = "test_end_ms";
    private static final int TEST_START_CODE = 880001;
    private static final int TEST_END_CODE = 880002;

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** v2.7: the receiver stamps every delivery it actually gets. */
    public static void recordFiring(Context ctx, String action) {
        try {
            prefs(ctx).edit()
                    .putLong(KEY_LAST_FIRING_AT, System.currentTimeMillis())
                    .putString(KEY_LAST_FIRING_ACTION,
                            action == null ? "" : action)
                    .apply();
        } catch (Exception ignored) {
        }
    }

    private static void recordStart(Context ctx, String result) {
        try {
            SharedPreferences.Editor e = prefs(ctx).edit()
                    .putLong(KEY_LAST_START_AT, System.currentTimeMillis())
                    .putString(KEY_LAST_START_RESULT, result);
            if (!RESULT_APPLIED.equals(result)) {
                e.putLong(KEY_LAST_SKIP_AT, System.currentTimeMillis())
                        .putString(KEY_LAST_SKIP_REASON, result);
            }
            e.apply();
        } catch (Exception ignored) {
        }
    }

    private static void recordEnd(Context ctx, String result) {
        try {
            prefs(ctx).edit()
                    .putLong(KEY_LAST_END_AT, System.currentTimeMillis())
                    .putString(KEY_LAST_END_RESULT, result)
                    .apply();
        } catch (Exception ignored) {
        }
    }

    private static void recordSkip(Context ctx, String reason) {
        try {
            prefs(ctx).edit()
                    .putLong(KEY_LAST_SKIP_AT, System.currentTimeMillis())
                    .putString(KEY_LAST_SKIP_REASON, reason)
                    .apply();
        } catch (Exception ignored) {
        }
    }

    /** v2.7 Prong A: stamps a fallback recovery so the Settings card
     *  can show that the backup copy saved the schedule. */
    private static void recordRecovery(Context ctx, String source) {
        try {
            prefs(ctx).edit()
                    .putLong(KEY_LAST_RECOVERY_AT, System.currentTimeMillis())
                    .putString(KEY_LAST_RECOVERY_SOURCE, source)
                    .apply();
        } catch (Exception ignored) {
        }
    }

    /**
     * v2.7: a failure the user can SEE. Posted when a firing finds Do
     * Not Disturb access missing, when the native side holds no rules
     * and no windows at all, or when the saved rules cannot be parsed.
     * Throttled to one alert per reason per 6 hours so a broken state
     * informs without spamming. If the app lacks notification
     * permission the system drops this quietly — the in-app diagnose
     * line in Settings remains the primary surface.
     */
    public static void postAlert(Context ctx, String reason, String text) {
        try {
            SharedPreferences sp = prefs(ctx);
            long now = System.currentTimeMillis();
            if (reason.equals(sp.getString(KEY_LAST_ALERT_REASON, ""))
                    && now - sp.getLong(KEY_LAST_ALERT_AT, 0) < ALERT_THROTTLE_MS) {
                return;
            }
            sp.edit().putLong(KEY_LAST_ALERT_AT, now)
                    .putString(KEY_LAST_ALERT_REASON, reason).apply();
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(ALERT_CHANNEL,
                        "অটো সাইলেন্ট সতর্কবার্তা",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("অটো সাইলেন্ট কাজ করতে না পারলে জানানো হয়");
                nm.createNotificationChannel(ch);
            }
            Intent open = ctx.getPackageManager()
                    .getLaunchIntentForPackage(ctx.getPackageName());
            PendingIntent pi = null;
            if (open != null) {
                open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                pi = PendingIntent.getActivity(ctx, ALERT_ID, open,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, ALERT_CHANNEL)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(ctx.getApplicationInfo().icon)
                    .setContentTitle("অটো সাইলেন্ট কাজ করতে পারেনি")
                    .setContentText(text)
                    .setStyle(new Notification.BigTextStyle().bigText(text))
                    .setAutoCancel(true);
            if (pi != null) b.setContentIntent(pi);
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_HIGH);
            }
            nm.notify(ALERT_ID, b.build());
        } catch (Exception ignored) {
        }
    }

    /**
     * v2.7: everything the Settings card needs to show what the native
     * side actually holds and what it last did — stored window count,
     * next window, last alarm firing, last start/end outcomes, last
     * skip reason and last regeneration stats.
     */
    public static JSONObject diagnoseData(Context ctx) {
        JSONObject d = new JSONObject();
        SharedPreferences sp = prefs(ctx);
        try {
            d.put("storedWindows", countStored(ctx));
            d.put("rulesPresent", sp.getBoolean(KEY_RULES_PRESENT, false)
                    || sp.getString(KEY_RULES, null) != null);
            d.put("lastFiringAt", sp.getLong(KEY_LAST_FIRING_AT, 0));
            d.put("lastFiringAction", sp.getString(KEY_LAST_FIRING_ACTION, ""));
            d.put("lastStartAt", sp.getLong(KEY_LAST_START_AT, 0));
            d.put("lastStartResult", sp.getString(KEY_LAST_START_RESULT, ""));
            d.put("lastEndAt", sp.getLong(KEY_LAST_END_AT, 0));
            d.put("lastEndResult", sp.getString(KEY_LAST_END_RESULT, ""));
            d.put("lastSkipReason", sp.getString(KEY_LAST_SKIP_REASON, ""));
            d.put("lastSkipAt", sp.getLong(KEY_LAST_SKIP_AT, 0));
            d.put("lastRegenAt", sp.getLong(KEY_LAST_REGEN_AT, 0));
            d.put("lastRegenWindows", sp.getInt(KEY_LAST_REGEN_WINDOWS, -1));
            d.put("lastRecoveryAt", sp.getLong(KEY_LAST_RECOVERY_AT, 0));
            d.put("lastRecoverySource", sp.getString(KEY_LAST_RECOVERY_SOURCE, ""));
            d.put("testScheduledAt", sp.getLong(KEY_TEST_SCHEDULED_AT, 0));
            d.put("testStartMs", sp.getLong(KEY_TEST_START_MS, 0));
            d.put("testEndMs", sp.getLong(KEY_TEST_END_MS, 0));
            long nextStart = 0, nextEnd = 0;
            String json = sp.getString(KEY_ITEMS, null);
            if (json != null) {
                long now = System.currentTimeMillis();
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    long s = o.optLong("startMs", 0);
                    long e = o.optLong("endMs", 0);
                    if (e > now && (nextStart == 0 || s < nextStart)) {
                        nextStart = s;
                        nextEnd = e;
                    }
                }
            }
            d.put("nextStartMs", nextStart);
            d.put("nextEndMs", nextEnd);
        } catch (Exception ignored) {
        }
        return d;
    }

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
        /* v2.7 Prong A: validate BEFORE storing, and keep a redundant
           backup copy. A payload that does not parse is refused (and
           the refusal recorded) so one bad write can never destroy
           the last good settings; regenerate() falls back to the
           backup copy if the primary copy is ever unreadable. */
        try {
            new JSONObject(rulesJson);
        } catch (Exception e) {
            recordSkip(ctx, RESULT_PARSE_FAIL);
            return;
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_RULES, rulesJson)
                .putString(KEY_RULES_BACKUP, rulesJson)
                .putBoolean(KEY_RULES_PRESENT, true).apply();
    }

    /**
     * Rebuilds the stored windows from the saved rules and (re)registers
     * every alarm. v2.7 Prong A — defensive by design, because the exact
     * culprit behind the silent failures could not be pinned to one
     * line: the rules are re-read and re-parsed on every call; a
     * primary copy that fails to parse falls back to the redundant
     * backup copy (and is healed from it); if both copies are
     * unreadable the last stored windows are re-registered rather than
     * dropped; and a rebuild yielding zero windows while at least one
     * waqt or the class is enabled is treated as a failure
     * (ZERO_WINDOWS) — the previous windows are kept — instead of
     * silently replacing a working schedule with nothing. Falls back
     * to re-registering the previously stored windows when no rules
     * have been saved yet (e.g. first boot after updating from an
     * older version, before the app is opened once).
     */
    public static void regenerate(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String rulesJson = sp.getString(KEY_RULES, null);
        JSONObject rules = null;
        if (rulesJson != null) {
            try {
                rules = new JSONObject(rulesJson);
            } catch (Exception e) {
                /* The primary copy is unreadable: record and alert,
                   then try the backup copy instead of giving up. */
                recordSkip(ctx, RESULT_PARSE_FAIL);
                postAlert(ctx, RESULT_PARSE_FAIL,
                        "অটো সাইলেন্টের সংরক্ষিত সেটিংস পড়া যায়নি। Muslim Path "
                                + "অ্যাপটি একবার খুলুন — সেটিংস আবার সংরক্ষিত হবে।");
                String backup = sp.getString(KEY_RULES_BACKUP, null);
                if (backup != null) {
                    try {
                        rules = new JSONObject(backup);
                        /* Heal the primary copy from the backup. */
                        sp.edit().putString(KEY_RULES, backup).apply();
                        recordRecovery(ctx, "backup");
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        if (rules == null) {
            if (rulesJson == null) {
                /* v2.7: no rules mirrored yet. If there are also no stored
                   windows, the native side holds nothing at all — record it
                   (and, throttled, alert) instead of staying silent. */
                if (countStored(ctx) == 0) {
                    recordSkip(ctx, RESULT_NO_RULES);
                    postAlert(ctx, RESULT_NO_RULES,
                            "অটো সাইলেন্টের সেটিংস ফোনে সংরক্ষিত হয়নি। Muslim Path "
                                    + "অ্যাপটি একবার খুলুন — সেটিংস সংরক্ষিত হলেই "
                                    + "অটো সাইলেন্ট কাজ শুরু করবে।");
                }
            }
            /* No usable rules (none saved, or both copies unreadable):
               re-register whatever windows are already stored rather
               than dropping to zero. */
            scheduleStored(ctx);
            return;
        }
        try {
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
            /* v2.7 Prong A: validate the window count before trusting
               it. Zero windows while a waqt or the class is enabled
               means the rules did not yield what they describe — keep
               the previously stored windows, record ZERO_WINDOWS and
               alert, instead of replacing the schedule with nothing. */
            if (items.length() == 0 && anyEnabled(rules)) {
                sp.edit()
                        .putLong(KEY_LAST_REGEN_AT, System.currentTimeMillis())
                        .putInt(KEY_LAST_REGEN_WINDOWS, 0)
                        .apply();
                recordSkip(ctx, RESULT_ZERO_WINDOWS);
                postAlert(ctx, RESULT_ZERO_WINDOWS,
                        "অটো সাইলেন্টের সেটিংস থেকে কোনো সময়সূচি তৈরি হয়নি। Muslim Path "
                                + "অ্যাপটি একবার খুলুন — সেটিংস আবার সংরক্ষিত হবে।");
                scheduleStored(ctx);
                return;
            }
            cancelAlarms(ctx);
            sp.edit().putString(KEY_ITEMS, items.toString()).apply();
            /* v2.7: regeneration leaves a trace — when it ran and how
               many windows it produced. */
            sp.edit()
                    .putLong(KEY_LAST_REGEN_AT, System.currentTimeMillis())
                    .putInt(KEY_LAST_REGEN_WINDOWS, items.length())
                    .apply();
            if (items.length() == 0) {
                recordSkip(ctx, RESULT_ZERO_WINDOWS);
            }
            scheduleStored(ctx);
            reconcile(ctx);
        } catch (Exception e) {
            /* v2.7: a failure while rebuilding used to vanish into
               this catch — now it is recorded and alerted, and the
               previously stored windows are re-registered. */
            recordSkip(ctx, RESULT_PARSE_FAIL);
            postAlert(ctx, RESULT_PARSE_FAIL,
                    "অটো সাইলেন্টের সংরক্ষিত সেটিংস পড়া যায়নি। Muslim Path "
                            + "অ্যাপটি একবার খুলুন — সেটিংস আবার সংরক্ষিত হবে।");
            scheduleStored(ctx);
        }
    }

    /** v2.7 Prong A: does the rules JSON enable at least one window
     *  source (any waqt, or the madrasa class)? */
    private static boolean anyEnabled(JSONObject rules) {
        try {
            JSONObject waqts = rules.optJSONObject("waqts");
            if (waqts != null) {
                for (int i = 0; i < WAQT_KEYS.length; i++) {
                    JSONObject w = waqts.optJSONObject(WAQT_KEYS[i]);
                    if (w != null && w.optBoolean("on", false)) return true;
                }
            }
            JSONObject cls = rules.optJSONObject("cls");
            if (cls != null && cls.optBoolean("on", false)) return true;
        } catch (Exception ignored) {
        }
        return false;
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
                        /* v2.9: the restore (END) alarm is registered
                           in this same pass, together with the START
                           alarm below — never chained to be set later
                           when the window starts. */
                        setAlarm(ctx, am, CODE_BASE + id * 2, end,
                                JamaatSilentReceiver.ACTION_END, mode, end);
                        if (start > now) {
                            setAlarm(ctx, am, CODE_BASE + id * 2 + 1, start,
                                    JamaatSilentReceiver.ACTION_START, mode, end,
                                    o.optString("kind", ""), o.optString("waqt", ""),
                                    o.optString("label", ""), o.optLong("jamaatMs", 0));
                        }
                    }
                } catch (Exception e) {
                    /* v2.7: stored windows that cannot be parsed are a
                       finding, not a shrug — record the skip. */
                    recordSkip(ctx, RESULT_PARSE_FAIL);
                }
            }
        }
        scheduleWatchdog(ctx);
    }

    /**
     * v3.2 (FIX 13): schedules the one-minute self-test window —
     * START one minute from now, END one minute after that — through
     * the very same setAlarm() path real windows use (alarm-clock
     * delivery included), in the user's chosen ringer mode. The test
     * window is NOT added to the stored items: its END alarm is
     * registered directly here, and the receiver's reminder-page
     * branch ignores it because its kind is "test", not "jamaat".
     * Every firing stamps the usual diagnostics (recordFiring /
     * recordStart / recordEnd), so the Settings diagnose line can
     * afterwards state exactly how far the chain got.
     */
    public static JSONObject scheduleTestWindow(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            int mode = AudioManager.RINGER_MODE_SILENT;
            String rulesJson = prefs(ctx).getString(KEY_RULES, null);
            if (rulesJson != null) {
                try {
                    if ("vibrate".equals(
                            new JSONObject(rulesJson).optString("mode"))) {
                        mode = AudioManager.RINGER_MODE_VIBRATE;
                    }
                } catch (Exception ignored) {
                }
            }
            long start = System.currentTimeMillis() + 60000L;
            long end = start + 60000L;
            prefs(ctx).edit()
                    .putLong(KEY_TEST_SCHEDULED_AT, System.currentTimeMillis())
                    .putLong(KEY_TEST_START_MS, start)
                    .putLong(KEY_TEST_END_MS, end)
                    .apply();
            AlarmManager am = (AlarmManager)
                    ctx.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                setAlarm(ctx, am, TEST_END_CODE, end,
                        JamaatSilentReceiver.ACTION_END, mode, end);
                setAlarm(ctx, am, TEST_START_CODE, start,
                        JamaatSilentReceiver.ACTION_START, mode, end,
                        "test", "", "", 0);
            }
            out.put("startMs", start);
            out.put("endMs", end);
        } catch (Exception ignored) {
        }
        return out;
    }

    /**
     * v2.9: called by the receiver when a window's START alarm fires —
     * re-registers that same window's restore (END) alarm on the spot,
     * so the restore is guaranteed to be in place for the whole silent
     * period even if an earlier registration was lost. The END alarm
     * is always first scheduled together with its START alarm in
     * scheduleStored(); this is a belt-and-braces confirmation, using
     * the identical PendingIntent identity (CODE_BASE + id * 2), so it
     * can only ever refresh the same alarm, never duplicate it.
     */
    public static void ensureRestoreAlarm(Context ctx, long endMs) {
        if (endMs <= 0) return;
        try {
            String json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_ITEMS, null);
            if (json == null) return;
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            JSONArray arr = new JSONArray(json);
            long now = System.currentTimeMillis();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                long end = o.optLong("endMs", 0);
                if (end == endMs && end > now) {
                    int id = o.optInt("id", i);
                    int mode = o.optInt("mode", AudioManager.RINGER_MODE_SILENT);
                    setAlarm(ctx, am, CODE_BASE + id * 2, end,
                            JamaatSilentReceiver.ACTION_END, mode, end);
                    return;
                }
            }
        } catch (Exception ignored) {
        }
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
        /* v2.7: window START alarms also go through setAlarmClock —
           the most deferral-resistant delivery Android offers (it is
           the API alarm-clock apps use; it fires through Doze and is
           not subject to the allow-while-idle rate limits that can
           push an inexact start past a short jamaat window). The
           show intent opens the app, like an alarm clock's.
           v2.9: END (restore) alarms now take the SAME alarm-clock
           path. On Khalilur's phone the v2.8 diagnostics showed the
           chain firing but restores/starts sometimes landing late
           (Doze / OEM throttling of the exact path), so both edges
           of every window get the highest-priority delivery. The
           watchdog keeps the exact path below. Any failure of the
           alarm-clock call falls through to that same path. */
        if (JamaatSilentReceiver.ACTION_START.equals(action)
                || JamaatSilentReceiver.ACTION_END.equals(action)) {
            try {
                Intent show = ctx.getPackageManager()
                        .getLaunchIntentForPackage(ctx.getPackageName());
                PendingIntent showPi = null;
                if (show != null) {
                    show.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    showPi = PendingIntent.getActivity(ctx, code, show,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE);
                }
                am.setAlarmClock(new AlarmManager.AlarmClockInfo(t, showPi), pi);
                return;
            } catch (Exception ignored) {
                // fall through to the exact / inexact path
            }
        }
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
        if (endMs > 0 && System.currentTimeMillis() > endMs + 60000) {
            /* v2.7: the late-delivery discard used to be invisible —
               now it is the recorded skip reason. */
            recordStart(ctx, RESULT_LATE);
            return;
        }
        applyStart(ctx, mode);
    }

    /** Puts the phone into the given ringer mode, remembering the old one. */
    public static void applyStart(Context ctx, int mode) {
        if (!hasDndAccess(ctx)) {
            /* v2.7: THE silent no-op of the old code — Android forbids
               ringer changes without Do Not Disturb access, and until
               now that produced no trace and no message anywhere. */
            recordStart(ctx, RESULT_NO_DND);
            postAlert(ctx, RESULT_NO_DND,
                    "Do Not Disturb অনুমতি না থাকায় ফোন সাইলেন্ট করা যায়নি। "
                            + "Muslim Path অ্যাপের সেটিংস থেকে অনুমতিটি দিয়ে দিন।");
            return;
        }
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            recordStart(ctx, RESULT_EXCEPTION);
            return;
        }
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
            recordStart(ctx, RESULT_APPLIED);
        } catch (Exception e) {
            /* v2.7: was SecurityException-only and swallowed; any
               failure to change the ringer is now recorded. */
            recordStart(ctx, RESULT_EXCEPTION);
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
        if (coveringMode(ctx, System.currentTimeMillis() + 3000) >= 0) {
            recordEnd(ctx, RESULT_KEPT_OVERLAP);
            return;
        }
        int saved = sp.getInt(KEY_SAVED_MODE, AudioManager.RINGER_MODE_NORMAL);
        int set = sp.getInt(KEY_SET_MODE, AudioManager.RINGER_MODE_SILENT);
        sp.edit().putBoolean(KEY_ACTIVE, false).apply();
        if (!hasDndAccess(ctx)) {
            recordEnd(ctx, RESULT_NO_DND);
            return;
        }
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) {
            /* v3.2: was an unrecorded return — the end outcome is now
               always on the record. */
            recordEnd(ctx, RESULT_EXCEPTION);
            return;
        }
        try {
            // Only restore if the phone is still in the mode we set — if the
            // user changed it by hand meanwhile, leave their choice alone.
            if (am.getRingerMode() == set) {
                am.setRingerMode(saved);
                recordEnd(ctx, RESULT_RESTORED);
            } else {
                /* v3.2 (FIX 13): this branch used to record NOTHING,
                   leaving the diagnose line showing a stale earlier
                   result — now the manual change is the named reason. */
                recordEnd(ctx, RESULT_SKIPPED_MANUAL);
            }
        } catch (Exception ignored) {
            // v2.7: was SecurityException-only; the restore outcome is
            // recorded above on success, failures stay silent here
            // because the end path must never crash the receiver.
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
