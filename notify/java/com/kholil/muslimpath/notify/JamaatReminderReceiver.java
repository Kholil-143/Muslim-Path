package com.kholil.muslimpath.notify;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/**
 * Delivers the jamaat reminder (v2.3; renamed in the v3.5 repair —
 * this receiver used to double as the auto-silent actuator until
 * that feature was removed at Khalilur's order; it has never changed
 * the ringer since, and the old class is gone entirely).
 *
 * ACTION_START fires at jamaat time − leadMinutes (1.0.0 custom
 * lead, default 5): it starts the
 * spoken announcement (JamaatAnnounceService) and posts the
 * full-screen reminder card (JamaatReminder). ACTION_REMINDER_EXPIRE
 * fires at the jamaat time itself and removes the reminder
 * notification so it never lingers in the shade. ACTION_WATCHDOG is
 * the daily 03:00 self-heal that rebuilds the schedule from the
 * saved rules.
 */
public class JamaatReminderReceiver extends BroadcastReceiver {
    public static final String ACTION_START = "com.kholil.muslimpath.JAMAAT_REMINDER_START";
    /* v2.5: daily 03:00 watchdog — regenerates every window from the
       saved rules so a broken alarm chain heals itself within a day. */
    public static final String ACTION_WATCHDOG = "com.kholil.muslimpath.JAMAAT_WATCHDOG";
    /* v3.5: fires at the jamaat time itself — removes the reminder
       notification so it never lingers in the shade afterwards. */
    public static final String ACTION_REMINDER_EXPIRE = "com.kholil.muslimpath.JAMAAT_REMINDER_EXPIRE";

    @Override
    public void onReceive(Context context, Intent intent) {
        /* v2.9: hold a brief partial wake lock for the whole handling.
           The alarm wakes the device, but on some OEM builds the CPU
           can drop back to sleep before the announcement starts and
           the follow-up re-registration has run. The
           lock is timeout-capped (15 s) so it can never drain the
           battery even if something below hangs. */
        PowerManager.WakeLock lock = null;
        try {
            PowerManager pm = (PowerManager)
                    context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                        "muslimpath:jamaat-reminder");
                lock.setReferenceCounted(false);
                lock.acquire(15000);
            }
        } catch (Exception ignored) {
            lock = null;
        }
        try {
            handle(context, intent);
        } finally {
            if (lock != null) {
                try {
                    if (lock.isHeld()) lock.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void handle(Context context, Intent intent) {
        String action = intent.getAction();
        if (ACTION_REMINDER_EXPIRE.equals(action)) {
            /* v3.5: the jamaat time has arrived — from this moment
               the "মিনিট বাকি" reminder is stale; remove it. */
            JamaatReminder.dismiss(context);
            return;
        }
        if (ACTION_WATCHDOG.equals(action)) {
            JamaatReminderScheduler.regenerate(context);
            JamaatReminderScheduler.scheduleWatchdog(context);
            return;
        }
        if (ACTION_START.equals(action)) {
            long endMs = intent.getLongExtra("endMs", 0);
            /* A window start only brings up the reminder below —
               nothing here ever changes the ringer mode. */
            // Jamaat reminder page (v2.3): jamaat windows only — never the
            // madrasa class window — and only when the start alarm was not
            // delivered long after the window ended (late-delivery guard).
            if ("jamaat".equals(intent.getStringExtra("kind"))
                    && (endMs <= 0
                        || System.currentTimeMillis() <= endMs + 60000)) {
                long jamaatMs = intent.getLongExtra("jamaatMs", 0);
                /* 1.0.0: configured lead time (alarms registered
                   before 1.0.0 carry no extra -> default 5). */
                int leadMinutes = JamaatReminder.clampLeadMinutes(
                        intent.getIntExtra("leadMinutes",
                                JamaatReminder.DEFAULT_LEAD_MINUTES));
                /* v3.1: the spoken announcement starts HERE, at alarm
                   time, via JamaatAnnounceService — not inside the
                   reminder page. The page opens through a full-screen
                   intent, which Android only honours immediately when
                   the screen is off/locked; with the screen on (or the
                   Android 14 full-screen permission missing) the voice
                   used to wait for a notification tap — Khalilur's
                   "announcement plays late" report. The service speaks
                   at jamaat − leadMinutes sharp in every screen state;
                   the card below is unchanged. A failure to start the
                   service leaves the old page playback as fallback.
                   1.0.0: when the phone is silent/vibrate the service
                   stays silent (card still shows) — see
                   JamaatAnnounceService. */
                try {
                    JamaatAnnounceService.start(context,
                            intent.getStringExtra("waqt"), jamaatMs,
                            leadMinutes);
                } catch (Exception ignored) {
                }
                JamaatReminder.show(context, intent.getStringExtra("label"),
                        intent.getStringExtra("waqt"), jamaatMs,
                        leadMinutes);
            }
        }
        // v2.5: every firing also re-registers the stored future windows
        // (and re-arms the watchdog), so a single delivered alarm pulls
        // the whole chain back into place.
        JamaatReminderScheduler.scheduleStored(context);
    }
}
