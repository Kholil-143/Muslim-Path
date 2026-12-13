package com.kholil.muslimpath.notify;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.ComponentName;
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
 * Schedules the jamaat reminder (v2.3; renamed in the v3.5 repair).
 *
 * From the settings mirrored natively by earlier versions (the
 * "rules": master switch, per-waqt on/off, jamaat times and
 * durations) it builds the next 8 days of jamaat windows and
 * registers ONE alarm per window, at jamaat time − leadMinutes
 * (1.0.0: the rules' top-level "leadMinutes" int, default 5,
 * clamped 1–30 — before 1.0.0 this was a fixed 5), whose
 * firing brings up the reminder announcement + full-screen card via
 * JamaatReminderReceiver. There are no end/restore alarms and no
 * class windows, and nothing in this class ever changes the ringer
 * mode.
 *
 * Until v3.4 the same storage also drove the auto-silent feature,
 * which Khalilur ordered removed entirely — it never worked
 * reliably on his phone. The prefs file keeps its historical name
 * ("jamaat_silent") purely as a storage key, so the jamaat times
 * the user saved before the update are read as-is and the reminder
 * survives the update untouched.
 *
 * Self-healing: boot, app update (MY_PACKAGE_REPLACED), clock
 * changes, every app launch and a daily 03:00 watchdog all re-run
 * regenerate(), so the reminder schedule restores itself without
 * the WebView.
 *
 * v3.6: the rules are now written by the "আমার মসজিদ" (My Mosque)
 * save via DailyNotifyPlugin.setMosqueJamaat, and may carry an
 * optional top-level "jumuah" entry ({on, time, dur}): on Fridays
 * the dhuhr slot runs at the জুম'আ time when one is set. Rules
 * written before v3.6 have no "jumuah" entry and behave exactly
 * as they always did; nothing rewrites them until the user saves
 * in My Mosque.
 *
 * The first regenerate() after the update also runs a one-time
 * legacy sweep of the removed auto-silent: every alarm the pre-fix
 * builds registered at the old receiver component (window starts,
 * window ends/restores, the watchdog, the reminder-expiry alarm and
 * the one-minute self-test pair) is cancelled, the legacy silence
 * state is cleared, and if the old version left the phone inside a
 * silence window its saved ringer mode is restored — once. The old
 * component is addressed by its class-name string only, because the
 * class itself no longer exists in the app.
 *
 * v4.0: a master switch in the "আমার মসজিদ" section gates the
 * whole reminder. The state lives in KEY_ENABLED in the same prefs
 * and DEFAULTS TO OFF — including for upgraders whose saved rules
 * predate the switch — so after the update nobody gets the
 * card/announcement until they turn the switch on. regenerate()
 * checks the flag before anything else: off means every reminder
 * alarm is cancelled and no windows are stored, while the saved
 * rules are kept untouched so turning the switch on rebuilds the
 * schedule from them exactly as before. The azan alarms run on a
 * separate scheduler and are NOT gated by this flag.
 */
public class JamaatReminderScheduler {
    private static final String PREFS = "jamaat_silent";
    private static final String KEY_ITEMS = "items";
    private static final String KEY_RULES = "rules";
    private static final String KEY_RULES_BACKUP = "rules_backup";
    /* v4.0: the "আমার মসজিদ" master switch for this reminder.
       Absent = OFF (the default for everyone, upgraders included);
       written only via DailyNotifyPlugin (the in-app switch). */
    private static final String KEY_ENABLED = "reminder_enabled";
    /* Legacy auto-silent state keys — read only by the one-time
       neutralisation in regenerate(); never written anymore. */
    private static final String KEY_ACTIVE = "active";
    private static final String KEY_SAVED_MODE = "saved_mode";
    private static final String KEY_SET_MODE = "set_mode";
    private static final int CODE_BASE = 710000;
    private static final int WATCHDOG_CODE = 719999;
    /* Legacy one-minute self-test alarm codes (v3.2) — cancelled by
       the neutralisation so a pending test can never fire. */
    private static final int TEST_START_CODE = 880001;
    private static final int TEST_END_CODE = 880002;
    /* The pre-fix builds delivered every window alarm to a receiver
       class that no longer exists in the app. The legacy sweep in
       regenerate() cancels those PendingIntents by addressing the
       old component through its class-name string (extras play no
       part in PendingIntent equality, so action + component + code
       reproduce the registered identities exactly). */
    private static final String LEGACY_RECEIVER_CLASS =
            "com.kholil.muslimpath.notify.JamaatSilentReceiver";
    private static final String LEGACY_ACTION_START =
            "com.kholil.muslimpath.JAMAAT_SILENT_START";
    private static final String LEGACY_ACTION_END =
            "com.kholil.muslimpath.JAMAAT_SILENT_END";
    private static final String LEGACY_ACTION_WATCHDOG =
            "com.kholil.muslimpath.JAMAAT_WATCHDOG";
    private static final String LEGACY_ACTION_EXPIRE =
            "com.kholil.muslimpath.JAMAAT_REMINDER_EXPIRE";
    private static final int LEGACY_EXPIRY_CODE = 720002;

    private static final String[] WAQT_KEYS = {"fajr", "dhuhr", "asr", "maghrib", "isha"};
    private static final String[] WAQT_NAMES = {"ফজর", "যোহর", "আসর", "মাগরিব", "এশা"};

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /**
     * Rebuilds the stored reminder windows from the saved rules and
     * (re)registers every alarm. Defensive by design (kept from the
     * auto-silent era): the rules are re-read and re-parsed on every
     * call; a primary copy that fails to parse falls back to the
     * redundant backup copy (and is healed from it); if both copies
     * are unreadable the last stored windows are re-registered rather
     * than dropped; and a rebuild yielding zero windows while at
     * least one waqt is enabled keeps the previous windows instead of
     * replacing a working schedule with nothing.
     */
    public static void regenerate(Context ctx) {
        neutralizeLegacySilence(ctx);
        if (!isEnabled(ctx)) {
            /* v4.0: the master switch is OFF (the default for
               everyone): cancel every reminder alarm and store no
               windows. The saved rules are NOT touched, so turning
               the switch on later rebuilds the schedule from them
               exactly as before. The daily watchdog stays armed so
               this gate re-applies itself every day and the chain
               still self-heals. */
            cancelAlarms(ctx);
            prefs(ctx).edit().remove(KEY_ITEMS).apply();
            scheduleWatchdog(ctx);
            return;
        }
        SharedPreferences sp = prefs(ctx);
        String rulesJson = sp.getString(KEY_RULES, null);
        JSONObject rules = null;
        if (rulesJson != null) {
            try {
                rules = new JSONObject(rulesJson);
            } catch (Exception e) {
                String backup = sp.getString(KEY_RULES_BACKUP, null);
                if (backup != null) {
                    try {
                        rules = new JSONObject(backup);
                        sp.edit().putString(KEY_RULES, backup).apply();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        if (rules == null) {
            /* No usable rules (none saved, or both copies unreadable):
               re-register whatever windows are already stored rather
               than dropping to zero. */
            scheduleStored(ctx);
            return;
        }
        try {
            if (!rules.optBoolean("master", true)) {
                /* The master switch was off before the update: no
                   windows, no alarms — and no ringer to restore,
                   because nothing is ever silenced anymore. The rules
                   themselves are kept untouched. */
                cancelAlarms(ctx);
                sp.edit().remove(KEY_ITEMS).apply();
                scheduleWatchdog(ctx);
                return;
            }
            JSONArray items = buildItems(rules);
            if (items.length() == 0 && anyEnabled(rules)) {
                /* The rules describe enabled waqts but yielded no
                   windows — keep the previously stored schedule. */
                scheduleStored(ctx);
                return;
            }
            cancelAlarms(ctx);
            sp.edit().putString(KEY_ITEMS, items.toString()).apply();
            scheduleStored(ctx);
        } catch (Exception e) {
            scheduleStored(ctx);
        }
    }

    /**
     * One-time legacy sweep of the removed auto-silent, run at the
     * top of every regenerate(). If the pre-fix app left the phone
     * inside a silence window (KEY_ACTIVE set), the ringer mode it
     * saved is restored — once — and the legacy state is cleared.
     * Every alarm the pre-fix builds registered at the old receiver
     * component is cancelled: the stored windows' start AND end
     * (restore) alarms, the daily watchdog, the reminder-expiry
     * alarm and the one-minute self-test pair — so nothing scheduled
     * by an older version can ever fire.
     */
    private static void neutralizeLegacySilence(Context ctx) {
        try {
            SharedPreferences sp = prefs(ctx);
            if (sp.getBoolean(KEY_ACTIVE, false)) {
                try {
                    AudioManager am = (AudioManager)
                            ctx.getSystemService(Context.AUDIO_SERVICE);
                    int saved = sp.getInt(KEY_SAVED_MODE,
                            AudioManager.RINGER_MODE_NORMAL);
                    int set = sp.getInt(KEY_SET_MODE,
                            AudioManager.RINGER_MODE_SILENT);
                    /* Restore only if the phone is still in the mode
                       the old auto-silent set — a mode the user chose
                       by hand meanwhile is left alone. */
                    if (am != null && am.getRingerMode() == set) {
                        am.setRingerMode(saved);
                    }
                } catch (Exception ignored) {
                }
                sp.edit().putBoolean(KEY_ACTIVE, false)
                        .remove(KEY_SAVED_MODE)
                        .remove(KEY_SET_MODE)
                        .apply();
            }
            AlarmManager am = (AlarmManager)
                    ctx.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                cancelLegacyOne(ctx, am, TEST_START_CODE,
                        LEGACY_ACTION_START);
                cancelLegacyOne(ctx, am, TEST_END_CODE,
                        LEGACY_ACTION_END);
                cancelLegacyOne(ctx, am, WATCHDOG_CODE,
                        LEGACY_ACTION_WATCHDOG);
                cancelLegacyOne(ctx, am, LEGACY_EXPIRY_CODE,
                        LEGACY_ACTION_EXPIRE);
                String json = sp.getString(KEY_ITEMS, null);
                if (json != null) {
                    try {
                        JSONArray arr = new JSONArray(json);
                        for (int i = 0; i < arr.length(); i++) {
                            int id = arr.getJSONObject(i).optInt("id", i);
                            cancelLegacyOne(ctx, am, CODE_BASE + id * 2,
                                    LEGACY_ACTION_END);
                            cancelLegacyOne(ctx, am, CODE_BASE + id * 2 + 1,
                                    LEGACY_ACTION_START);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** Cancels one alarm the pre-fix builds registered at the old
        receiver component (addressed by class-name string). */
    private static void cancelLegacyOne(Context ctx, AlarmManager am,
                                        int code, String action) {
        Intent intent = new Intent();
        intent.setComponent(new ComponentName(ctx.getPackageName(),
                LEGACY_RECEIVER_CLASS));
        intent.setAction(action);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, code, intent,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) {
            if (am != null) am.cancel(pi);
            pi.cancel();
        }
    }

    /** v4.0: is the "আমার মসজিদ" master switch for this reminder
        on? Defaults to OFF when the key is absent — the state every
        upgrader is in until they turn the switch on in the app. */
    public static boolean isEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ENABLED, false);
    }

    /**
     * v4.0: records the master switch state and keeps the stored
     * rules' "master" field in step with it (both copies), so the
     * pre-v4.0 master check inside regenerate() can never disagree
     * with the switch. The rest of the rules — the waqt times and
     * durations and the জুম'আ entry — is rewritten unchanged. The
     * caller runs regenerate() afterwards to apply the new state.
     */
    public static void setEnabled(Context ctx, boolean on) {
        SharedPreferences sp = prefs(ctx);
        sp.edit().putBoolean(KEY_ENABLED, on).apply();
        String[] keys = {KEY_RULES, KEY_RULES_BACKUP};
        for (int i = 0; i < keys.length; i++) {
            String json = sp.getString(keys[i], null);
            if (json == null) continue;
            try {
                JSONObject r = new JSONObject(json);
                r.put("master", on);
                sp.edit().putString(keys[i], r.toString()).apply();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 1.0.0: the lead time (minutes before jamaat) from a rules
     * JSON object: top-level "leadMinutes", default 5 when absent
     * (rules written before 1.0.0), clamped to 1–30.
     */
    public static int leadMinutesFromRules(JSONObject rules) {
        if (rules == null) return JamaatReminder.DEFAULT_LEAD_MINUTES;
        return JamaatReminder.clampLeadMinutes(rules.optInt(
                "leadMinutes", JamaatReminder.DEFAULT_LEAD_MINUTES));
    }

    /**
     * 1.0.0: the currently saved lead time, read from the stored
     * rules (primary copy, then backup). DailyNotifyPlugin uses
     * this to preserve the user's lead time when a My Mosque save
     * does not carry a "leadMinutes" argument. Default 5.
     */
    public static int savedLeadMinutes(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        String[] keys = {KEY_RULES, KEY_RULES_BACKUP};
        for (int i = 0; i < keys.length; i++) {
            String json = sp.getString(keys[i], null);
            if (json == null) continue;
            try {
                return leadMinutesFromRules(new JSONObject(json));
            } catch (Exception ignored) {
            }
        }
        return JamaatReminder.DEFAULT_LEAD_MINUTES;
    }

    /** Does the rules JSON enable at least one jamaat reminder? */
    private static boolean anyEnabled(JSONObject rules) {
        try {
            JSONObject waqts = rules.optJSONObject("waqts");
            if (waqts != null) {
                for (int i = 0; i < WAQT_KEYS.length; i++) {
                    JSONObject w = waqts.optJSONObject(WAQT_KEYS[i]);
                    if (w != null && w.optBoolean("on", false)) return true;
                }
            }
            /* v3.6: a জুম'আ-only setup (যোহর off, জুম'আ set) counts too. */
            JSONObject ju = rules.optJSONObject("jumuah");
            if (ju != null && ju.optBoolean("on", false)) return true;
        } catch (Exception ignored) {
        }
        return false;
    }

    /**
     * The next 8 days of jamaat reminder windows from the rules, in
     * device-local wall time. A window starts leadMinutes before
     * the jamaat time (the reminder moment; 1.0.0 custom lead,
     * default 5) and its endMs is kept only as the receiver's
     * late-delivery guard; nothing is silenced and no end alarm is
     * registered. Friday's Dhuhr window is labelled জুম'আ, exactly
     * as before — and since v3.6 it runs at the rules' separate
     * জুম'আ time when one is set.
     */
    private static JSONArray buildItems(JSONObject rules) throws Exception {
        JSONArray items = new JSONArray();
        JSONObject waqts = rules.optJSONObject("waqts");
        int leadMinutes = leadMinutesFromRules(rules);
        long now = System.currentTimeMillis();
        Calendar base = Calendar.getInstance();
        for (int k = 0; k < 8; k++) {
            Calendar day = (Calendar) base.clone();
            day.add(Calendar.DATE, k);
            long dayNum = utcDayNum(day);
            if (waqts != null) {
                for (int wi = 0; wi < WAQT_KEYS.length; wi++) {
                    JSONObject s = waqts.optJSONObject(WAQT_KEYS[wi]);
                    boolean friday = day.get(Calendar.DAY_OF_WEEK) == Calendar.FRIDAY;
                    /* v3.6: on Friday the যোহর slot runs at the জুম'আ
                       time when the rules carry one (the My Mosque
                       form has a separate জুম'আ field); it replaces
                       the যোহর entry for that day — even when যোহর
                       itself is off — and is labelled জুম'আ below.
                       Rules without a "jumuah" entry are unaffected. */
                    if (wi == 1 && friday) {
                        JSONObject ju = rules.optJSONObject("jumuah");
                        if (ju != null && ju.optBoolean("on", false)
                                && parseHm(ju.optString("time", "")) != null) {
                            s = ju;
                        }
                    }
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
                    /* 1.0.0: fire leadMinutes before jamaat (was a
                       fixed 5). endMs keeps its pre-1.0.0 instant
                       (jamaat + dur − 5) whatever the lead, so the
                       receiver's late-delivery guard window is
                       unchanged and always ends after the jamaat
                       time even at the maximum 30-minute lead. */
                    long start = jamaat - leadMinutes * 60000L;
                    long end = jamaat + Math.max(0, dur - 5) * 60000L;
                    if (end <= now) continue;
                    String wn = (wi == 1 && friday) ? "জুম'আ" : WAQT_NAMES[wi];
                    JSONObject it = new JSONObject();
                    it.put("id", (int) ((dayNum % 100000) * 10 + wi));
                    it.put("startMs", start);
                    it.put("endMs", end);
                    it.put("kind", "jamaat");
                    it.put("waqt", wn);
                    it.put("jamaatMs", jamaat);
                    it.put("leadMinutes", leadMinutes);
                    it.put("label", possName(wn) + " জামাত — "
                            + dayPart(fr.get(Calendar.HOUR_OF_DAY)) + " " + bnTime(fr));
                    items.put(it);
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
        if ("জুম'আ".equals(n)) return "জুম'আর";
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
     * Daily watchdog: an alarm at the next 03:00 local time. When it
     * fires, the receiver regenerates every window from the saved
     * rules and re-arms the watchdog for the following day — so even
     * if every other registration is somehow lost, the reminder
     * schedule heals itself within a day at worst.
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
        Intent intent = new Intent(ctx, JamaatReminderReceiver.class);
        intent.setAction(JamaatReminderReceiver.ACTION_WATCHDOG);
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

    /**
     * (Re)registers the START alarm of every stored window whose
     * reminder moment is still ahead. v3.5: no END alarms are
     * registered anymore — there is nothing to restore.
     */
    public static void scheduleStored(Context ctx) {
        String json = prefs(ctx).getString(KEY_ITEMS, null);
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
                        if (end <= now || start <= now) continue;
                        setAlarm(ctx, am, CODE_BASE + id * 2 + 1, start,
                                JamaatReminderReceiver.ACTION_START, end,
                                o.optString("kind", ""), o.optString("waqt", ""),
                                o.optString("label", ""), o.optLong("jamaatMs", 0),
                                JamaatReminder.clampLeadMinutes(o.optInt(
                                        "leadMinutes",
                                        JamaatReminder.DEFAULT_LEAD_MINUTES)));
                    }
                } catch (Exception ignored) {
                }
            }
        }
        scheduleWatchdog(ctx);
    }

    /**
     * Cancels the alarms of every currently stored window at the
     * current receiver component. (The same windows' alarms at the
     * pre-fix component are cancelled by the legacy sweep in
     * neutralizeLegacySilence, which always runs first.)
     */
    private static void cancelAlarms(Context ctx) {
        String json = prefs(ctx).getString(KEY_ITEMS, null);
        if (json == null) return;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                int id = arr.getJSONObject(i).optInt("id", i);
                cancelOne(ctx, am, CODE_BASE + id * 2 + 1, JamaatReminderReceiver.ACTION_START);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Window START alarms carry the reminder-page data
     * (kind/waqt/label/jamaatMs/leadMinutes) so the receiver can pop
     * the full-screen "X minutes to jamaat" page for the right waqt
     * with the right wording. Extras do not take part in
     * PendingIntent equality, so cancellation is unaffected.
     * Delivery is via setAlarmClock — the most deferral-resistant
     * path Android offers — with the exact / inexact path as
     * fallback.
     */
    private static void setAlarm(Context ctx, AlarmManager am, int code, long t,
                                 String action, long endMs,
                                 String kind, String waqt, String label,
                                 long jamaatMs, int leadMinutes) {
        Intent intent = new Intent(ctx, JamaatReminderReceiver.class);
        intent.setAction(action);
        intent.putExtra("endMs", endMs);
        intent.putExtra("kind", kind);
        intent.putExtra("waqt", waqt);
        intent.putExtra("label", label);
        intent.putExtra("jamaatMs", jamaatMs);
        intent.putExtra("leadMinutes", leadMinutes);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, code, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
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
        Intent intent = new Intent(ctx, JamaatReminderReceiver.class);
        intent.setAction(action);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, code, intent,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) {
            if (am != null) am.cancel(pi);
            pi.cancel();
        }
    }
}
