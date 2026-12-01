package com.kholil.muslimpath.notify;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/**
 * Fires at a jamaat window's start (jamaat time − 5 minutes) and,
 * historically, at its end. Since v3.5 the end firing is a no-op:
 * auto-silent was removed at Khalilur's order, so a window start
 * now ONLY brings up the jamaat reminder (announcement + card) and
 * never touches the ringer.
 */
public class JamaatSilentReceiver extends BroadcastReceiver {
    public static final String ACTION_START = "com.kholil.muslimpath.JAMAAT_SILENT_START";
    public static final String ACTION_END = "com.kholil.muslimpath.JAMAAT_SILENT_END";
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
           can drop back to sleep before the ringer change and the
           follow-up re-registration have run, which showed up on
           Khalilur's phone as a silent that landed "much later". The
           lock is timeout-capped (15 s) so it can never drain the
           battery even if something below hangs. */
        PowerManager.WakeLock lock = null;
        try {
            PowerManager pm = (PowerManager)
                    context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                        "muslimpath:jamaat-silent");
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
               the "৫ মিনিট বাকি" reminder is stale; remove it. */
            JamaatReminder.dismiss(context);
            return;
        }
        if (ACTION_WATCHDOG.equals(action)) {
            JamaatSilentScheduler.regenerate(context);
            JamaatSilentScheduler.scheduleWatchdog(context);
            return;
        }
        if (ACTION_START.equals(action)) {
            long endMs = intent.getLongExtra("endMs", 0);
            /* v3.5: auto-silent is REMOVED — a window start no longer
               changes the ringer mode. Only the reminder below
               remains at this moment. */
            // Jamaat reminder page (v2.3): jamaat windows only — never the
            // madrasa class window — and only when the start alarm was not
            // delivered long after the window ended (late-delivery guard).
            if ("jamaat".equals(intent.getStringExtra("kind"))
                    && (endMs <= 0
                        || System.currentTimeMillis() <= endMs + 60000)) {
                long jamaatMs = intent.getLongExtra("jamaatMs", 0);
                /* v3.1: the spoken announcement starts HERE, at alarm
                   time, via JamaatAnnounceService — not inside the
                   reminder page. The page opens through a full-screen
                   intent, which Android only honours immediately when
                   the screen is off/locked; with the screen on (or the
                   Android 14 full-screen permission missing) the voice
                   used to wait for a notification tap — Khalilur's
                   "announcement plays late" report. The service speaks
                   at jamaat −5:00 sharp in every screen state; the
                   card below is unchanged. A failure to start the
                   service leaves the old page playback as fallback. */
                try {
                    JamaatAnnounceService.start(context,
                            intent.getStringExtra("waqt"), jamaatMs);
                } catch (Exception ignored) {
                }
                JamaatReminder.show(context, intent.getStringExtra("label"),
                        intent.getStringExtra("waqt"), jamaatMs);
            }
        } else if (ACTION_END.equals(action)) {
            /* v3.5: legacy restore alarms of the removed auto-silent.
               Nothing to restore — the ringer is never changed now.
               Pending legacy END alarms are cancelled by the
               scheduler's regeneration; any that still fire end here. */
        }
        // v2.5: every firing also re-registers the stored future windows
        // (and re-arms the watchdog), so a single delivered alarm pulls
        // the whole chain back into place.
        JamaatSilentScheduler.scheduleStored(context);
    }
}
