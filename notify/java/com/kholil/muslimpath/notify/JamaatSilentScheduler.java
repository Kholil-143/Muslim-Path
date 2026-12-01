package com.kholil.muslimpath.notify;

import android.app.AlarmManager;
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
 * Schedules the jamaat reminder (v3.5).
 *
 * Until v3.4 this class ran the auto-silent feature: at each window's
 * start it silenced the phone and at its end it restored the previous
 * ringer mode. Khalilur ordered auto-silent removed entirely — it
 * never worked reliably on his phone — so from v3.5 on, NOTHING in
 * this class (or anywhere in the app) ever changes the ringer mode.
 * What remains is the part he wants kept: the jamaat reminder. From
 * the settings mirrored natively before v3.5 (the "rules": master
 * switch, per-waqt on/off, jamaat times and durations) it builds the
 * next 8 days of jamaat windows and registers ONE alarm per window,
 * at jamaat time − 5 minutes, whose firing brings up the reminder
 * announcement + full-screen card via JamaatSilentReceiver. There
 * are no end/restore alarms anymore, and no class windows.
 *
 * Self-healing is unchanged: boot, app update (MY_PACKAGE_REPLACED),
 * clock changes, every app launch and a daily 03:00 watchdog all
 * re-run regenerate(), so the reminder schedule restores itself
 * without the WebView. Regeneration also neutralises the removed
 * auto-silent on the first run after the update: if the old version
 * left the phone inside a silence window, the saved ringer mode is
 * restored once, and the legacy self-test alarms are cancelled.
 * (Legacy window END alarms are cancelled by cancelAlarms() whenever
 * the stored windows are replaced, and any that still fire are
 * no-ops in the receiver.)
 *
 * The class and prefs keep their historical names ("JamaatSilent",
 * "jamaat_silent") so the rules stored by earlier versions are read
 * as-is — the user's chosen jamaat times survive the update.
 */
public class JamaatSilentScheduler {
    private static final String PREFS = "jamaat_silent";
    private static final String KEY_ITEMS = "items";
    private static final String KEY_RULES = "rules";
    private static final String KEY_RULES_BACKUP = "rules_backup";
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
     * v3.5 one-time neutralisation of the removed auto-silent. If the
     * pre-v3.5 app left the phone inside a silence window (KEY_ACTIVE
     * set), the ringer mode it saved is restored — once, here — and
     * the legacy state is cleared so it can never happen again. The
     * pending one-minute self-test alarms are cancelled as well.
     * Window start/end alarms of the stored items are cancelled by
     * cancelAlarms() in the regenerate paths above.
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
                cancelOne(ctx, am, TEST_START_CODE,
                        JamaatSilentReceiver.ACTION_START);
                cancelOne(ctx, am, TEST_END_CODE,
                        JamaatSilentReceiver.ACTION_END);
            }
        } catch (Exception ignored) {
        }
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
        } catch (Exception ignored) {
        }
        return false;
    }

    /**
     * The next 8 days of jamaat reminder windows from the rules, in
     * device-local wall time. A window starts 5 minutes before the
     * jamaat time (the reminder moment) and its endMs is start +
     * duration — kept only as the receiver's late-delivery guard;
     * nothing is silenced and no end alarm is registered. Friday's
     * Dhuhr window is labelled জুমা, exactly as before.
     */
    private static JSONArray buildItems(JSONObject rules) throws Exception {
        JSONArray items = new JSONArray();
        JSONObject waqts = rules.optJSONObject("waqts");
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
                    it.put("kind", "jamaat");
                    it.put("waqt", wn);
                    it.put("jamaatMs", jamaat);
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
                                JamaatSilentReceiver.ACTION_START, end,
                                o.optString("kind", ""), o.optString("waqt", ""),
                                o.optString("label", ""), o.optLong("jamaatMs", 0));
                    }
                } catch (Exception ignored) {
                }
            }
        }
        scheduleWatchdog(ctx);
    }

    /**
     * Cancels the alarms of every currently stored window — both the
     * START code and the legacy END code, so a pre-v3.5 restore alarm
     * can never fire after the windows are replaced.
     */
    private static void cancelAlarms(Context ctx) {
        String json = prefs(ctx).getString(KEY_ITEMS, null);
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

    /**
     * Window START alarms carry the reminder-page data
     * (kind/waqt/label/jamaatMs) so the receiver can pop the
     * full-screen "5 minutes to jamaat" page for the right waqt.
     * Extras do not take part in PendingIntent equality, so
     * cancellation is unaffected. Delivery is via setAlarmClock —
     * the most deferral-resistant path Android offers — with the
     * exact / inexact path as fallback.
     */
    private static void setAlarm(Context ctx, AlarmManager am, int code, long t,
                                 String action, long endMs,
                                 String kind, String waqt, String label,
                                 long jamaatMs) {
        Intent intent = new Intent(ctx, JamaatSilentReceiver.class);
        intent.setAction(action);
        intent.putExtra("endMs", endMs);
        intent.putExtra("kind", kind);
        intent.putExtra("waqt", waqt);
        intent.putExtra("label", label);
        intent.putExtra("jamaatMs", jamaatMs);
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
        Intent intent = new Intent(ctx, JamaatSilentReceiver.class);
        intent.setAction(action);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, code, intent,
                PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
        if (pi != null) {
            if (am != null) am.cancel(pi);
            pi.cancel();
        }
    }
}
