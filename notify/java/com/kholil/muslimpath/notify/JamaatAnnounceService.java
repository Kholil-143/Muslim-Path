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
 */
public class JamaatAnnounceService extends Service {

    private static final int FG_ID = 720003;

    private MediaPlayer player;
    private AudioManager audioManager;
    private int savedAlarmVolume = -1;

    /** Starts the announcement for a waqt (no-op if unmapped). */
    public static void start(Context ctx, String waqt, long jamaatMs) {
        String asset = JamaatReminder.announceAssetFor(waqt);
        if (asset == null) return;
        Intent i = new Intent(ctx, JamaatAnnounceService.class);
        i.putExtra("asset", asset);
        i.putExtra("jamaatMs", jamaatMs);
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
        String asset = intent == null ? null : intent.getStringExtra("asset");
        long jamaatMs = intent == null ? 0 : intent.getLongExtra("jamaatMs", 0);
        if (asset == null) {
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
        goForeground();
        /* Mark BEFORE playback so the reminder page, opening through
           its full-screen intent at the same moment, does not speak
           the same announcement a second time. */
        JamaatReminder.markAnnounceStarted(this, jamaatMs);
        play(asset);
        return START_NOT_STICKY;
    }

    private void goForeground() {
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        JamaatReminder.CHANNEL_ID, "জামাতের রিমাইন্ডার",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("জামাতের ৫ মিনিট আগে পূর্ণ-স্ক্রিন রিমাইন্ডার");
                nm.createNotificationChannel(ch);
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, JamaatReminder.CHANNEL_ID)
                    : new Notification.Builder(this);
            b.setSmallIcon(getApplicationInfo().icon)
                    .setContentTitle("জামাতের ঘোষণা চলছে")
                    .setContentText("জামাতের আর মাত্র ৫ মিনিট বাকি আছে")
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

    /** Same playback recipe as the reminder page: ALARM stream (stays
     *  audible over the just-applied silent mode), with a temporary
     *  volume raise if the alarm volume is very low. */
    private void play(String asset) {
        releasePlayer();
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
                    finishPlayback();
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

    private void finishPlayback() {
        releasePlayer();
        if (audioManager != null && savedAlarmVolume >= 0) {
            try {
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM,
                        savedAlarmVolume, 0);
            } catch (Exception ignored) {
            }
            savedAlarmVolume = -1;
        }
        try {
            stopForeground(true);
        } catch (Exception ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        releasePlayer();
        super.onDestroy();
    }
}
