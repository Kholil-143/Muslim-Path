package com.kholil.muslimpath.notify;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Reschedules the stored daily notifications after a device reboot. */
public class DailyNotifyBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            DailyNotifyScheduler.scheduleStored(context);
            /* v3.8: also re-register the native azan alarms from
               their stored instants (the web layer refreshes the
               7-day window on the next app start). */
            AzanAlarmScheduler.scheduleStored(context);
            /* v2.9: also re-register the daily 21:30 Amal Tracker reminder. */
            AmalReminderScheduler.ensure(context);
            /* Also rebuild the jamaat reminder schedule: after an
               app update (MY_PACKAGE_REPLACED) or a clock / timezone
               change, an update can drop every registered alarm, and
               the schedule must restore itself without the app being
               opened. Regeneration also runs the one-time legacy
               sweep of the removed auto-silent (v3.5 repair): every
               alarm the old builds registered is cancelled and a
               ringer left silenced mid-window is restored once. */
            JamaatReminderScheduler.regenerate(context);
        }
    }
}
