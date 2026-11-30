package com.kholil.muslimpath.notify;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;

/** Fires at a jamaat silent window's start (silence) and end (restore). */
public class JamaatSilentReceiver extends BroadcastReceiver {
    public static final String ACTION_START = "com.kholil.muslimpath.JAMAAT_SILENT_START";
    public static final String ACTION_END = "com.kholil.muslimpath.JAMAAT_SILENT_END";
    /* v2.5: daily 03:00 watchdog — regenerates every window from the
       saved rules so a broken alarm chain heals itself within a day. */
    public static final String ACTION_WATCHDOG = "com.kholil.muslimpath.JAMAAT_WATCHDOG";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        /* v2.7: stamp every delivery before anything else runs, so the
           Settings diagnose line can prove whether alarms reach this
           receiver at all (and when one last did). */
        JamaatSilentScheduler.recordFiring(context, action);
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
            // Jamaat reminder page (v2.3): jamaat windows only — never the
            // madrasa class window — and only when the start alarm was not
            // delivered long after the window ended (the same late-delivery
            // guard applyStart uses). The ringer change above has already
            // happened; showing the page must never affect it.
            if ("jamaat".equals(intent.getStringExtra("kind"))
                    && (endMs <= 0
                        || System.currentTimeMillis() <= endMs + 60000)) {
                JamaatReminder.show(context, intent.getStringExtra("label"));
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
