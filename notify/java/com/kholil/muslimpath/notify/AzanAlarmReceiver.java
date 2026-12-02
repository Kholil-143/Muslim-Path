package com.kholil.muslimpath.notify;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * v3.8 — fires one native azan alarm: hands the waqt's chosen azan
 * to AzanPlayService, which plays it on the alarm stream as a
 * foreground service (the exact-alarm delivery is one of Android
 * 12+'s exemptions for starting a foreground service from the
 * background — the same path JamaatReminderReceiver relies on).
 *
 * A very stale delivery (e.g. an inexact fallback held back for a
 * long time by doze) is dropped instead of blasting an azan long
 * after its waqt.
 */
public class AzanAlarmReceiver extends BroadcastReceiver {
    private static final long MAX_LATE_MS = 10 * 60 * 1000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        String sound = intent.getStringExtra("sound");
        if (sound == null || sound.isEmpty()) return;
        long epochMs = intent.getLongExtra("epochMs", 0);
        if (epochMs > 0 && System.currentTimeMillis() - epochMs > MAX_LATE_MS) return;
        AzanPlayService.start(context,
                intent.getStringExtra("waqt"),
                sound,
                intent.getStringExtra("label"));
    }
}
