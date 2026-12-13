package com.kholil.muslimpath.widget;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Always-enabled receiver for the Ramadan widget's seasonal gate
 * (1.0.0). The RamadanWidgetProvider itself ships disabled outside
 * Ramadan, so it cannot watch for Ramadan to begin; this receiver
 * can. It is registered in the manifest for BOOT_COMPLETED /
 * MY_PACKAGE_REPLACED / TIME_SET / TIMEZONE_CHANGED, and the gate's
 * daily Maghrib alarm also targets it (explicit intent, custom
 * action). Every delivery simply re-checks the season and re-arms
 * the next Maghrib check — see RamadanWidgetGate for the full
 * design and its limits. Triggering it from another app (it is
 * exported, as BOOT_COMPLETED receivers are) is harmless: the
 * outcome depends only on the date.
 */
public class RamadanWidgetGateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        RamadanWidgetGate.syncAndSchedule(context);
    }
}
