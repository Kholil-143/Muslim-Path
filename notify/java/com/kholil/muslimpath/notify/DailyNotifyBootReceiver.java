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
            /* v2.9: also re-register the daily 21:30 Amal Tracker reminder. */
            AmalReminderScheduler.ensure(context);
            /* v2.21: also restore the jamaat reminder schedule.
               v2.5: after an app update (MY_PACKAGE_REPLACED) or a clock /
               timezone change, rebuild the windows from the saved rules —
               an update can drop every registered alarm, and the schedule
               must restore itself without the app being opened.
               v3.5: regeneration also neutralises the removed
               auto-silent (restores the ringer once if the old version
               left the phone silenced, cancels legacy alarms). */
            JamaatSilentScheduler.regenerate(context);
        }
    }
}
