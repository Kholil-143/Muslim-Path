package com.kholil.muslimpath.notify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * v3.8 — plays a bundled azan for a native waqt alarm.
 *
 * Modelled on JamaatAnnounceService: a foreground (mediaPlayback)
 * service started by AzanAlarmReceiver at the exact alarm instant,
 * playing from the app assets on the ALARM stream
 * (USAGE_ALARM), so the azan sounds at alarm volume with the phone
 * asleep and the app closed. The five azan mp3s are decoded into
 * assets/azan/ at build time by notify/install-notify.sh, from the
 * same base64 chunks the web layer decodes for in-app playback.
 *
 * The foreground notification ("আজান চলছে") carries a বন্ধ করুন
 * (stop) action; tapping the notification opens the app, and
 * MainActivity stops this service whenever the app comes to the
 * front — so opening the app silences a playing azan. Playback also
 * ends on completion / error, and the DailyNotify plugin's stopAzan
 * method stops it from JS.
 */
public class AzanPlayService extends Service {

    private static final int FG_ID = 720038;
    private static final String CHANNEL_ID = "azan_alarms";
    private static final String ACTION_STOP = "com.kholil.muslimpath.notify.AZAN_STOP";

    private MediaPlayer player;
    private AudioManager audioManager;
    private int savedAlarmVolume = -1;

    /** Starts playback of one azan (no-op on an unmapped sound). */
    public static void start(Context ctx, String waqt, String sound, String label) {
        if (sound == null || sound.isEmpty()) return;
        Intent i = new Intent(ctx, AzanPlayService.class);
        i.putExtra("waqt", waqt == null ? "" : waqt);
        i.putExtra("sound", sound);
        i.putExtra("label", label == null ? "" : label);
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    /** Stops any playing azan (safe when nothing is playing). */
    public static void stop(Context ctx) {
        try {
            ctx.stopService(new Intent(ctx, AzanPlayService.class));
        } catch (Exception ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            finishPlayback();
            return START_NOT_STICKY;
        }
        String sound = intent == null ? null : intent.getStringExtra("sound");
        String label = intent == null ? "" : intent.getStringExtra("label");
        if (sound == null || sound.isEmpty()) {
            stopSelf();
            return START_NOT_STICKY;
        }
        goForeground(label);
        vibrate();
        play("azan/" + sound + ".mp3");
        return START_NOT_STICKY;
    }

    private void goForeground(String label) {
        try {
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "আজান অ্যালার্ম",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("ওয়াক্তের আজান অ্যালার্ম");
                ch.setSound(null, null);
                nm.createNotificationChannel(ch);
            }
            Intent open = getPackageManager()
                    .getLaunchIntentForPackage(getPackageName());
            PendingIntent contentPi = null;
            if (open != null) {
                open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                contentPi = PendingIntent.getActivity(this, 0, open,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE);
            }
            Intent stopIntent = new Intent(this, AzanPlayService.class);
            stopIntent.setAction(ACTION_STOP);
            PendingIntent stopPi = PendingIntent.getService(this, 1, stopIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);
            b.setSmallIcon(getApplicationInfo().icon)
                    .setContentTitle("আজান চলছে")
                    .setContentText(label == null || label.isEmpty()
                            ? "ওয়াক্তের আজান বাজছে"
                            : label + "র আজান বাজছে")
                    .setOngoing(true)
                    .addAction(0, "বন্ধ করুন", stopPi);
            if (contentPi != null) b.setContentIntent(contentPi);
            if (Build.VERSION.SDK_INT < 26) {
                b.setPriority(Notification.PRIORITY_HIGH);
            }
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(FG_ID, b.build(),
                        android.content.pm.ServiceInfo
                                .FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(FG_ID, b.build());
            }
        } catch (Exception ignored) {
        }
    }

    /** Same buzz pattern the in-app alarm banner uses. */
    private void vibrate() {
        try {
            Vibrator v = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v == null || !v.hasVibrator()) return;
            long[] pattern = { 0, 220, 110, 220 };
            if (Build.VERSION.SDK_INT >= 26) {
                v.vibrate(VibrationEffect.createWaveform(pattern, -1));
            } else {
                v.vibrate(pattern, -1);
            }
        } catch (Exception ignored) {
        }
    }

    /** Alarm-stream playback recipe (as JamaatAnnounceService):
     *  USAGE_ALARM, wake mode held so the CPU cannot sleep mid-azan,
     *  and a temporary volume raise if the alarm volume is very low. */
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
            mp.setWakeMode(getApplicationContext(),
                    PowerManager.PARTIAL_WAKE_LOCK);
            if (Build.VERSION.SDK_INT >= 21) {
                mp.setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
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
