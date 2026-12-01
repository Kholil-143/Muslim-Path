package com.kholil.muslimpath.notify;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.os.PowerManager;

/** Fires at a jamaat silent window's start (silence) and end (restore). */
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
        /* v2.7: stamp every delivery before anything else runs, so the
           Settings diagnose line can prove whether alarms reach this
           receiver at all (and when one last did). */
        JamaatSilentScheduler.recordFiring(context, action);
        if (ACTION_REMINDER_EXPIRE.equals(action)) {
            /* v3.5: the jamaat time has arrived — from this moment
               the "৫ মিনিট বাকি" reminder is stale; remove it. */
            JamaatReminder.dismiss(context);
            return;
        }
        if (ACTION_WATCHDOG.equals(action)) {
            JamaatSilentScheduler.regenerate(context);
            JamaatSilentScheduler.reconcile(context);
            JamaatSilentScheduler.scheduleWatchdog(context);
            return;
        }
        if (ACTION_START.equals(action)) {
            int mode = intent.getIntExtra("mode", AudioManager.RINGER_MODE_SILENT);
            long endMs = intent.getLongExtra("endMs", 0);
            JamaatSilentScheduler.applyStart(context, mode, endMs);
            /* v2.9: the window is now silent — confirm on the spot
               that its paired restore alarm is registered, so the
               phone can never be left silent by a lost END alarm. */
            JamaatSilentScheduler.ensureRestoreAlarm(context, endMs);
            // Jamaat reminder page (v2.3): jamaat windows only — never the
            // madrasa class window — and only when the start alarm was not
            // delivered long after the window ended (the same late-delivery
            // guard applyStart uses). The ringer change above has already
            // happened; showing the page must never affect it.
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
            JamaatSilentScheduler.applyEnd(context);
        }
        // v2.5: every firing also re-registers the stored future windows
        // (and re-arms the watchdog), so a single delivered alarm pulls
        // the whole chain back into place.
        JamaatSilentScheduler.scheduleStored(context);
    }
}
