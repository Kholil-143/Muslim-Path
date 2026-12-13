package com.kholil.muslimpath.notify;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Build;
import java.util.HashSet;
import java.util.Set;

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
    /* v3.5: request code of the reminder-expiry alarm. */
    private static final int EXPIRY_REQUEST_CODE = 720002;

    /* v3.1: double-announcement guard. The spoken announcement is now
       started by JamaatAnnounceService at alarm time; the reminder
       page keeps its own playback only as a fallback. Whoever starts
       speaking for a jamaat stamps it, and the other side stays
       quiet for that jamaat.
       v4.1 (Khalilur's replay report): the stamp is now PERSISTENT
       (SharedPreferences) and has no expiry window. The old static
       in-memory marker with its 90-second window failed exactly the
       way he described: tap the notification later — after the app
       process was recreated, or simply more than 90 s after firing —
       and the page spoke the announcement again. A jamaatMs uniquely
       identifies one jamaat, so "already announced for this jamaat"
       is a permanent fact once stamped. */
    public static volatile long lastAnnounceJamaatMs = 0;
    public static volatile long lastAnnounceAtMs = 0;
    private static final String ANNOUNCE_PREFS = "jamaat_announce";
    private static final String KEY_LAST_JAMAAT = "last_jamaat_ms";
    /* v4.1: request code of the notification's content intent. */
    private static final int CONTENT_REQUEST_CODE = 720004;

    public static void markAnnounceStarted(Context ctx, long jamaatMs) {
        lastAnnounceJamaatMs = jamaatMs;
        lastAnnounceAtMs = System.currentTimeMillis();
        if (ctx != null && jamaatMs > 0) {
            try {
                ctx.getSharedPreferences(ANNOUNCE_PREFS, Context.MODE_PRIVATE)
                        .edit().putLong(KEY_LAST_JAMAAT, jamaatMs).apply();
            } catch (Exception ignored) {
            }
        }
    }

    public static boolean announceAlreadyStarted(Context ctx, long jamaatMs) {
        if (jamaatMs <= 0) return false;
        if (lastAnnounceJamaatMs == jamaatMs) return true;
        if (ctx != null) {
            try {
                return ctx.getSharedPreferences(ANNOUNCE_PREFS,
                        Context.MODE_PRIVATE)
                        .getLong(KEY_LAST_JAMAAT, 0) == jamaatMs;
            } catch (Exception ignored) {
            }
        }
        return false;
    }

    /* ---- 1.0.0: custom lead time ("leadMinutes" in the rules) ---- */

    /** Default minutes before jamaat the reminder fires. */
    public static final int DEFAULT_LEAD_MINUTES = 5;
    public static final int MIN_LEAD_MINUTES = 1;
    public static final int MAX_LEAD_MINUTES = 30;

    /** Clamps a lead-minutes value to the supported 1–30 range. */
    public static int clampLeadMinutes(int leadMinutes) {
        if (leadMinutes < MIN_LEAD_MINUTES) return MIN_LEAD_MINUTES;
        if (leadMinutes > MAX_LEAD_MINUTES) return MAX_LEAD_MINUTES;
        return leadMinutes;
    }

    /* Bengali number words for 1–30 (index 0 unused), used to keep
       the spoken/written announcement wording in step with the
       configured lead time: "জামাতের আর মাত্র নয় মিনিট বাকি". */
    private static final String[] BN_NUMBER_WORDS = {
            "", "এক", "দুই", "তিন", "চার", "পাঁচ", "ছয়", "সাত", "আট",
            "নয়", "দশ", "এগারো", "বারো", "তেরো", "চৌদ্দ", "পনেরো",
            "ষোলো", "সতেরো", "আঠারো", "উনিশ", "বিশ", "একুশ", "বাইশ",
            "তেইশ", "চব্বিশ", "পঁচিশ", "ছাব্বিশ", "সাতাশ", "আটাশ",
            "ঊনত্রিশ", "ত্রিশ"
    };

    /** Bengali number word for 1–30 (values are clamped first). */
    public static String bnNumberWord(int n) {
        return BN_NUMBER_WORDS[clampLeadMinutes(n)];
    }

    /** Bengali digits for a number, e.g. 9 -> "৯", 15 -> "১৫". */
    public static String bnDigits(int n) {
        String digits = "০১২৩৪৫৬৭৮৯";
        String s = String.valueOf(n);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            b.append(c >= '0' && c <= '9' ? digits.charAt(c - '0') : c);
        }
        return b.toString();
    }

    /**
     * 1.0.0: is the phone in silent or vibrate ringer mode? The
     * jamaat announcement must then stay silent too (the card /
     * notification may still appear, just without sound) — unlike
     * the azan, which deliberately plays on the alarm stream even
     * when the phone is silent. There is no auto-silent feature
     * anymore, so a silent/vibrate ringer here is the user's own
     * choice and is respected.
     */
    public static boolean isPhoneSilent(Context ctx) {
        try {
            AudioManager am = (AudioManager)
                    ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return false;
            int mode = am.getRingerMode();
            return mode == AudioManager.RINGER_MODE_SILENT
                    || mode == AudioManager.RINGER_MODE_VIBRATE;
        } catch (Exception ignored) {
            return false;
        }
    }

    /**
     * v2.9: maps a window's waqt name (as stored in the rules —
     * ফজর / যোহর / জুম'আ / আসর / মাগরিব / এশা) to its asset key
     * (fajr / dhuhr / asr / maghrib / isha; জুম'আ uses dhuhr).
     * Returns null when the waqt is unknown.
     */
    public static String waqtKeyFor(String waqt) {
        if (waqt == null) return null;
        if (waqt.contains("ফজর")) return "fajr";
        if (waqt.contains("যোহর") || waqt.contains("জুম")) return "dhuhr";
        if (waqt.contains("আসর")) return "asr";
        if (waqt.contains("মাগরিব")) return "maghrib";
        if (waqt.contains("এশা") || waqt.contains("ইশা")) return "isha";
        return null;
    }

    /**
     * The original single-file announcement asset
     * (assets/announce/<waqt>.mp3). Its recording says "পাঁচ মিনিট",
     * so it is only correct when the lead time is 5 minutes; it is
     * now just the fallback for when the dynamic parts (below) are
     * not installed. Returns null when the waqt is unknown.
     */
    public static String announceAssetFor(String waqt) {
        String key = waqtKeyFor(waqt);
        return key == null ? null : "announce/" + key + ".mp3";
    }

    /**
     * 1.0.0: the ordered list of announcement audio assets to play
     * back-to-back for this waqt + lead time, or null to stay
     * silent.
     *
     * Dynamic parts (installed by notify/install-notify.sh from
     * announce-parts.zip.b64.part-* into assets/announce/parts/):
     *   intro-<waqt>.mp3  "আসসালামু আলাইকুম। ফজরের জামাতের আর মাত্র"
     *   num-<minutes>.mp3 "নয় মিনিট বাকি আছে।"   (minutes = lead,
     *                      plain integer, e.g. num-9.mp3; a
     *                      zero-padded num-09.mp3 is also accepted)
     *   outro.mp3         "এখনই অজু করে নামাজের জন্য মসজিদের
     *                      দিকে রওনা হোন।"
     * All three must exist; if any is missing the old single file
     * announce/<waqt>.mp3 is used instead — but only at the
     * default 5-minute lead, because that recording says "পাঁচ
     * মিনিট". At any other lead with the parts missing, speaking
     * the wrong number of minutes would mislead, so the
     * announcement stays silent (the card/notification text still
     * shows the correct lead time).
     */
    public static String[] announceSequenceFor(Context ctx, String waqt,
                                               int leadMinutes) {
        String key = waqtKeyFor(waqt);
        if (key == null) return null;
        int lead = clampLeadMinutes(leadMinutes);
        try {
            Set<String> parts = new HashSet<String>();
            String[] names = ctx.getAssets().list("announce/parts");
            if (names != null) {
                for (int i = 0; i < names.length; i++) parts.add(names[i]);
            }
            String intro = "intro-" + key + ".mp3";
            String num = "num-" + lead + ".mp3";
            if (!parts.contains(num) && lead < 10
                    && parts.contains("num-0" + lead + ".mp3")) {
                num = "num-0" + lead + ".mp3";
            }
            if (parts.contains(intro) && parts.contains(num)
                    && parts.contains("outro.mp3")) {
                return new String[]{
                        "announce/parts/" + intro,
                        "announce/parts/" + num,
                        "announce/parts/outro.mp3"
                };
            }
        } catch (Exception ignored) {
            // fall through to the single-file fallback below
        }
        if (lead == DEFAULT_LEAD_MINUTES) {
            return new String[]{"announce/" + key + ".mp3"};
        }
        return null;
    }

    public static void show(Context ctx, String label, String waqt) {
        show(ctx, label, waqt, 0, DEFAULT_LEAD_MINUTES);
    }

    public static void show(Context ctx, String label, String waqt, long jamaatMs) {
        show(ctx, label, waqt, jamaatMs, DEFAULT_LEAD_MINUTES);
    }

    /** 1.0.0: leadMinutes is the configured minutes-before-jamaat
        this reminder fired at; it drives the title wording and is
        passed on to the reminder page. */
    public static void show(Context ctx, String label, String waqt,
                            long jamaatMs, int leadMinutes) {
        int lead = clampLeadMinutes(leadMinutes);
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                        "জামাতের রিমাইন্ডার", NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("জামাতের আগে পূর্ণ-স্ক্রিন রিমাইন্ডার");
                nm.createNotificationChannel(ch);
            }
            Intent page = new Intent(ctx, JamaatReminderActivity.class);
            page.putExtra("label", label == null ? "" : label);
            page.putExtra("waqt", waqt == null ? "" : waqt);
            page.putExtra("jamaatMs", jamaatMs);
            page.putExtra("leadMinutes", lead);
            page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(ctx, REQUEST_CODE, page,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, CHANNEL_ID)
                    : new Notification.Builder(ctx);
            b.setSmallIcon(ctx.getApplicationInfo().icon)
                    .setContentTitle("জামাতের আর মাত্র " + bnDigits(lead)
                            + " মিনিট বাকি")
                    .setContentText(label == null ? "" : label)
                    .setFullScreenIntent(pi, true)
                    .setCategory(Notification.CATEGORY_ALARM)
                    .setAutoCancel(true);
            /* v4.1 (Khalilur's replay report): give the notification
               its own CONTENT intent to the main app. Until now it
               had only the full-screen intent, so tapping the shade
               notification re-opened the reminder page — and the
               page spoke the announcement again. A tap now just
               opens the app (and autoCancel clears the shade entry);
               the full-screen intent remains for the fire-time card
               only. */
            try {
                Intent launch = ctx.getPackageManager()
                        .getLaunchIntentForPackage(ctx.getPackageName());
                if (launch != null) {
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                            | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    b.setContentIntent(PendingIntent.getActivity(ctx,
                            CONTENT_REQUEST_CODE, launch,
                            PendingIntent.FLAG_UPDATE_CURRENT
                                    | PendingIntent.FLAG_IMMUTABLE));
                }
            } catch (Exception ignored) {
            }
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_HIGH);
            }
            /* v3.5: the reminder must not linger in the shade past
               the jamaat time (Khalilur's stale-notification
               report). Two mechanisms: the system timeout removes
               it at the jamaat time on API 26+, and an exact alarm
               at the same moment dismisses it on every level. */
            long remainMs = jamaatMs - System.currentTimeMillis();
            if (Build.VERSION.SDK_INT >= 26 && remainMs > 0) {
                b.setTimeoutAfter(remainMs);
            }
            nm.notify(NOTIFICATION_ID, b.build());
            if (remainMs > 0) {
                scheduleExpiry(ctx, jamaatMs);
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * v3.5: schedules automatic removal of the reminder notification
     * at the jamaat time itself. Delivered as an explicit broadcast
     * to JamaatReminderReceiver, which is registered in the
     * manifest. Uses the same exact-alarm fallback pattern as the
     * other schedulers.
     */
    private static void scheduleExpiry(Context ctx, long jamaatMs) {
        try {
            AlarmManager am = (AlarmManager)
                    ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(ctx, JamaatReminderReceiver.class);
            i.setAction(JamaatReminderReceiver.ACTION_REMINDER_EXPIRE);
            PendingIntent pi = PendingIntent.getBroadcast(ctx,
                    EXPIRY_REQUEST_CODE, i,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            if (Build.VERSION.SDK_INT >= 23) {
                try {
                    am.setExactAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, jamaatMs, pi);
                } catch (Exception e) {
                    am.setAndAllowWhileIdle(
                            AlarmManager.RTC_WAKEUP, jamaatMs, pi);
                }
            } else if (Build.VERSION.SDK_INT >= 19) {
                am.setExact(AlarmManager.RTC_WAKEUP, jamaatMs, pi);
            } else {
                am.set(AlarmManager.RTC_WAKEUP, jamaatMs, pi);
            }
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
