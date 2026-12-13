package com.kholil.muslimpath.notify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.IBinder;

/**
 * v3.1 — plays the spoken jamaat announcement ("জামাতের আর মাত্র পাঁচ
 * মিনিট বাকি আছে") the moment a jamaat silent window starts.
 *
 * Why this exists: until v3.0 the announcement was played only by
 * JamaatReminderActivity, which opens through the reminder
 * notification's full-screen intent. That made the voice hostage to
 * the full-screen path: with the screen on, Android shows a heads-up
 * notification instead of opening the page (no voice at all until the
 * notification is tapped), and on Android 14+ a missing full-screen
 * permission degrades it the same way. Khalilur reported the voice
 * arriving late. The alarm itself (setAlarmClock) fires on time, so
 * the receiver now starts THIS service at fire time: the voice speaks
 * at jamaat −5:00 sharp whatever the screen state, while the card
 * still appears through the usual full-screen intent. The activity
 * keeps its own playback as a fallback but stays quiet when this
 * service already announced the same jamaat (see JamaatReminder's
 * markers), so the announcement is never spoken twice.
 *
 * Started from the alarm broadcast receiver; exact-alarm delivery is
 * one of Android 12+'s exemptions for starting a foreground service
 * from the background. Any failure to start is swallowed by the
 * caller — the card/activity path then behaves exactly as before.
 *
 * 1.0.0 changes:
 *  - Custom lead time: the announcement fires leadMinutes before
 *    jamaat (rules field "leadMinutes", default 5, clamp 1–30) and
 *    the wording/audio match that number.
 *  - Dynamic audio: intro-<waqt>.mp3 + num-<lead>.mp3 + outro.mp3
 *    from assets/announce/parts/ played back-to-back, falling back
 *    to the old single announce/<waqt>.mp3 at the 5-minute lead
 *    when the parts are not installed (see
 *    JamaatReminder.announceSequenceFor).
 *  - Silent phone, silent announcement: when the ringer mode is
 *    silent or vibrate, NO announcement audio plays (the card /
 *    notification still appears). This is the opposite of the
 *    azan, which deliberately sounds on the alarm stream even
 *    when the phone is silent — AzanPlayService is unchanged.
 */
public class JamaatAnnounceService extends Service {

    private static final int FG_ID = 720003;

    private MediaPlayer player;
    private AudioManager audioManager;
    private int savedAlarmVolume = -1;
    /* 1.0.0: the ordered announcement parts being played. */
    private String[] sequence;
    private int sequenceIndex;

    /** Starts the announcement for a waqt at the default lead. */
    public static void start(Context ctx, String waqt, long jamaatMs) {
        start(ctx, waqt, jamaatMs, JamaatReminder.DEFAULT_LEAD_MINUTES);
    }

    /**
     * Starts the announcement for a waqt (no-op if unmapped, if no
     * audio is available for this lead, or — 1.0.0 — if the phone
     * is in silent/vibrate ringer mode: then the announcement is
     * silent by design and only the card/notification appears.
     * The announce marker is still stamped in the silent case, so
     * the reminder page's fallback does not speak it either, and
     * un-silencing the phone moments later does not replay it.)
     */
    public static void start(Context ctx, String waqt, long jamaatMs,
                             int leadMinutes) {
        int lead = JamaatReminder.clampLeadMinutes(leadMinutes);
        if (JamaatReminder.waqtKeyFor(waqt) == null) return;
        if (JamaatReminder.isPhoneSilent(ctx)) {
            JamaatReminder.markAnnounceStarted(ctx, jamaatMs);
            return;
        }
        if (JamaatReminder.announceSequenceFor(ctx, waqt, lead) == null) {
            return;
        }
        Intent i = new Intent(ctx, JamaatAnnounceService.class);
        i.putExtra("waqt", waqt);
        i.putExtra("jamaatMs", jamaatMs);
        i.putExtra("leadMinutes", lead);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String waqt = intent == null ? null : intent.getStringExtra("waqt");
        long jamaatMs = intent == null ? 0 : intent.getLongExtra("jamaatMs", 0);
        int lead = JamaatReminder.clampLeadMinutes(intent == null
                ? JamaatReminder.DEFAULT_LEAD_MINUTES
                : intent.getIntExtra("leadMinutes",
                        JamaatReminder.DEFAULT_LEAD_MINUTES));
        if (waqt == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        /* v3.5: never announce a jamaat whose time has already
           passed (e.g. a heavily delayed service start). */
        if (jamaatMs > 0 && System.currentTimeMillis() >= jamaatMs) {
            stopSelf();
            return START_NOT_STICKY;
        }
        /* v4.1: if the reminder page's fallback already announced
           this jamaat (it can win the race to open first), stay
           silent — the announcement is spoken exactly once. */
        if (JamaatReminder.announceAlreadyStarted(this, jamaatMs)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        /* 1.0.0: silent/vibrate ringer -> no announcement audio at
           all (checked again here in case the mode changed between
           the receiver firing and this start). The marker is
           stamped so the page fallback stays quiet too; the card
           itself is unaffected. */
        if (JamaatReminder.isPhoneSilent(this)) {
            JamaatReminder.markAnnounceStarted(this, jamaatMs);
            stopSelf();
            return START_NOT_STICKY;
        }
        String[] seq = JamaatReminder.announceSequenceFor(this, waqt, lead);
        if (seq == null || seq.length == 0) {
            /* No parts installed for a non-5-minute lead (or unknown
               waqt): stay silent rather than speak the wrong
               number of minutes. */
            JamaatReminder.markAnnounceStarted(this, jamaatMs);
            stopSelf();
            return START_NOT_STICKY;
        }
        goForeground(lead);
        /* Mark BEFORE playback so the reminder page, opening through
           its full-screen intent at the same moment, does not speak
           the same announcement a second time. */
        JamaatReminder.markAnnounceStarted(this, jamaatMs);
        playSequence(seq);
        return START_NOT_STICKY;
    }

    private void goForeground(int leadMinutes) {
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        JamaatReminder.CHANNEL_ID, "জামাতের রিমাইন্ডার",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("জামাতের আগে পূর্ণ-স্ক্রিন রিমাইন্ডার");
                nm.createNotificationChannel(ch);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, JamaatReminder.CHANNEL_ID)
                    : new Notification.Builder(this);
            b.setSmallIcon(getApplicationInfo().icon)
                    .setContentTitle("জামাতের ঘোষণা চলছে")
                    .setContentText("জামাতের আর মাত্র "
                            + JamaatReminder.bnDigits(leadMinutes)
                            + " মিনিট বাকি আছে")
                    .setOngoing(true);
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_LOW);
            }
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(FG_ID, b.build(),
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(FG_ID, b.build());
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Same playback recipe as the reminder page: ALARM stream, with
     * a temporary volume raise if the alarm volume is very low.
     * (1.0.0: this is only reached when the ringer is NOT
     * silent/vibrate — see the silent check in onStartCommand. The
     * alarm stream is kept so the announcement is clearly audible
     * at its set volume, exactly as before.)
     *
     * 1.0.0: plays the announcement parts back-to-back
     * (intro -> num -> outro, or the single old file). A fresh
     * MediaPlayer per part keeps the sequencing simple and robust;
     * the gap between parts is a few tens of milliseconds. An
     * error mid-sequence ends the announcement rather than
     * skipping ahead and speaking a broken sentence.
     */
    private void playSequence(String[] assets) {
        releasePlayer();
        sequence = assets;
        sequenceIndex = 0;
        try {
            audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (audioManager != null) {
                int max = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                int cur = audioManager.getStreamVolume(AudioManager.STREAM_ALARM);
                if (max > 0 && cur < Math.round(max * 0.3f)) {
                    savedAlarmVolume = cur;
                    audioManager.setStreamVolume(AudioManager.STREAM_ALARM,
                            Math.round(max * 0.7f), 0);
                }
            }
        } catch (Exception ignored) {
        }
        playNextPart();
    }

    private void playNextPart() {
        if (sequence == null || sequenceIndex >= sequence.length) {
            finishPlayback();
            return;
        }
        String asset = sequence[sequenceIndex++];
        try {
            AssetFileDescriptor afd = getAssets().openFd(asset);
            MediaPlayer mp = new MediaPlayer();
            player = mp;
            if (Build.VERSION.SDK_INT >= 21) {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build());
            } else {
                mp.setAudioStreamType(AudioManager.STREAM_ALARM);
            }
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(),
                    afd.getLength());
            afd.close();
            mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer p) {
                    releasePlayer();
                    playNextPart();
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer p, int what, int extra) {
                    finishPlayback();
                    return true;
                }
            });
            mp.prepare();
            mp.start();
        } catch (Exception e) {
            finishPlayback();
        }
    }

    private void releasePlayer() {
        try {
            if (player != null) {
                if (player.isPlaying()) player.stop();
                player.release();
                player = null;
            }
        } catch (Exception ignored) {
        }
    }

    private void restoreVolume() {
        if (audioManager != null && savedAlarmVolume >= 0) {
            try {
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM,
                        savedAlarmVolume, 0);
            } catch (Exception ignored) {
            }
            savedAlarmVolume = -1;
        }
    }

    private void finishPlayback() {
        sequence = null;
        releasePlayer();
        restoreVolume();
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        sequence = null;
        releasePlayer();
        restoreVolume();
        super.onDestroy();
    }
}
