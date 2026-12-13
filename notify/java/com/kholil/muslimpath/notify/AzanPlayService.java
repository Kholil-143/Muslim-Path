package com.kholil.muslimpath.notify;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.AssetFileDescriptor;
import android.database.ContentObserver;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.VolumeProvider;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.KeyEvent;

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
 *
 * 1.0.0 — "pressing any button stops the azan":
 *  - Media / headset buttons: an active MediaSession (state
 *    PLAYING) receives onMediaButtonEvent and transport callbacks
 *    (play/pause/stop/skip); any of them stops the azan.
 *  - Volume buttons: Android never delivers volume-key events to
 *    a background service, and the keys normally just change a
 *    stream volume. Two mechanisms cover them as far as the
 *    platform allows:
 *      (a) the session uses a remote VolumeProvider, so while the
 *          azan session is the active media session, volume-key
 *          presses are routed to onAdjustVolume/onSetVolumeTo —
 *          which stops the azan (this also fires when the stream
 *          is already at max/min and the volume would not change);
 *      (b) a ContentObserver watches for actual volume changes on
 *          the alarm/music/ring streams as a fallback for devices
 *          where (a) is not routed to us. The baseline is captured
 *          AFTER this service's own start-of-azan volume raise, so
 *          the raise itself never triggers a stop.
 *  - Power button / screen: a dynamically registered receiver
 *    stops the azan on ACTION_SCREEN_OFF, and on ACTION_SCREEN_ON
 *    after a short start-up grace period (pressing power while the
 *    screen is off turns it on — that press must stop the azan;
 *    the grace period ignores the screen waking by itself for the
 *    azan notification right at the start).
 *
 * Android limits (why this is "as far as possible", not absolute):
 *  - There is no API for a background app to intercept the power
 *    button itself, or volume keys when another app's media
 *    session is the active one / the foreground app handles the
 *    keys itself. In those cases the volume simply changes and
 *    the azan keeps playing; the notification stop action and
 *    opening the app always work.
 *  - ACTION_SCREEN_OFF also fires on plain screen timeout, so if
 *    the screen times out mid-azan the azan stops — that is the
 *    requested "screen off stops the azan" behaviour.
 *  - The volume-change observer depends on the OEM writing volume
 *    changes through Settings; on a device that does not, only
 *    mechanism (a) covers the volume keys.
 *
 * The azan itself is unchanged: it still plays on the ALARM
 * stream (USAGE_ALARM) and therefore sounds even when the phone
 * is in silent/vibrate ringer mode. (The jamaat announcement is
 * the opposite — silent phone, silent announcement.)
 */
public class AzanPlayService extends Service {

    private static final int FG_ID = 720038;
    private static final String CHANNEL_ID = "azan_alarms";
    private static final String ACTION_STOP = "com.kholil.muslimpath.notify.AZAN_STOP";

    /* 1.0.0: ignore ACTION_SCREEN_ON this long after playback
       starts, so the screen waking for the azan notification
       itself does not stop the azan. A power press after that
       (screen was off -> on) stops it. */
    private static final long SCREEN_ON_GRACE_MS = 2500;

    private MediaPlayer player;
    private AudioManager audioManager;
    private int savedAlarmVolume = -1;

    /* 1.0.0: any-button-stop machinery. */
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private MediaSession mediaSession;
    private BroadcastReceiver screenReceiver;
    private ContentObserver volumeObserver;
    private long playbackStartedAtMs;
    /* Baseline stream volumes captured after our own volume raise;
       any later change means a volume button (or slider) was used. */
    private int baselineAlarmVolume = -1;
    private int baselineMusicVolume = -1;
    private int baselineRingVolume = -1;
    private boolean finishing;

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
        finishing = false;
        goForeground(label);
        vibrate();
        play("azan/" + sound + ".mp3", label);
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
     *  and a temporary volume raise if the alarm volume is very low.
     *  The alarm-stream behaviour is deliberately unchanged in
     *  1.0.0: the azan sounds even when the phone is silent. */
    private void play(String asset, String label) {
        releasePlayer();
        teardownStopMechanisms();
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
            /* 1.0.0: arm the any-button-stop mechanisms AFTER the
               volume raise above, with baselines taken from the
               raised volume, so our own raise can never be
               mistaken for a volume-button press. */
            playbackStartedAtMs = System.currentTimeMillis();
            setupStopMechanisms(label);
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

    /* ---------------- 1.0.0: any button stops the azan ---------------- */

    /** Thread-safe stop request (callbacks may arrive off the main
        thread); the actual teardown always runs on the main thread
        and is idempotent. */
    private void requestStop() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                finishPlayback();
            }
        });
    }

    private void setupStopMechanisms(String label) {
        setupMediaSession(label);
        setupScreenReceiver();
        setupVolumeObserver();
    }

    /**
     * Active MediaSession in STATE_PLAYING: receives hardware
     * media/headset button events and transport commands, and —
     * via the remote VolumeProvider — volume-key presses while
     * this session is the active media session. Every one of
     * these stops the azan. API 21+ only; older devices keep the
     * notification stop action / open-the-app behaviour.
     */
    private void setupMediaSession(String label) {
        if (Build.VERSION.SDK_INT < 21) return;
        try {
            final MediaSession session =
                    new MediaSession(this, "MuslimPathAzan");
            mediaSession = session;
            /* Required on older Android to receive media buttons;
               deprecated (assumed) on newer versions, harmless. */
            try {
                session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                        | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            } catch (Exception ignored) {
            }
            session.setCallback(new MediaSession.Callback() {
                @Override
                public boolean onMediaButtonEvent(Intent mediaButtonIntent) {
                    try {
                        KeyEvent ev = mediaButtonIntent == null ? null
                                : (KeyEvent) mediaButtonIntent.getParcelableExtra(
                                        Intent.EXTRA_KEY_EVENT);
                        /* Act on key-down only, so one press (down +
                           up) is one stop; any key counts. */
                        if (ev == null
                                || ev.getAction() == KeyEvent.ACTION_DOWN) {
                            requestStop();
                        }
                    } catch (Exception ignored) {
                        requestStop();
                    }
                    return true;
                }

                @Override
                public void onPlay() {
                    requestStop();
                }

                @Override
                public void onPause() {
                    requestStop();
                }

                @Override
                public void onStop() {
                    requestStop();
                }

                @Override
                public void onSkipToNext() {
                    requestStop();
                }

                @Override
                public void onSkipToPrevious() {
                    requestStop();
                }

                @Override
                public void onFastForward() {
                    requestStop();
                }

                @Override
                public void onRewind() {
                    requestStop();
                }
            }, mainHandler);
            /* Best-effort media-button receiver: if the system
               routes a media button through a PendingIntent instead
               of the callback, it lands back on this service as
               ACTION_STOP. (A manifest broadcast receiver would be
               the textbook target, but the callback above is the
               path used while the session is active and playing,
               which is the only time stopping matters.) */
            try {
                Intent stopIntent = new Intent(this, AzanPlayService.class);
                stopIntent.setAction(ACTION_STOP);
                session.setMediaButtonReceiver(PendingIntent.getService(
                        this, 2, stopIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT
                                | PendingIntent.FLAG_IMMUTABLE));
            } catch (Exception ignored) {
            }
            session.setMetadata(new MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE,
                            label == null || label.isEmpty()
                                    ? "আজান" : label + "র আজান")
                    .putString(MediaMetadata.METADATA_KEY_ARTIST,
                            "Muslim Path")
                    .build());
            session.setPlaybackState(new PlaybackState.Builder()
                    .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                    .setActions(PlaybackState.ACTION_PLAY
                            | PlaybackState.ACTION_PAUSE
                            | PlaybackState.ACTION_PLAY_PAUSE
                            | PlaybackState.ACTION_STOP
                            | PlaybackState.ACTION_SKIP_TO_NEXT
                            | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                    .build());
            /* Remote volume: while this session is active, the
               volume keys adjust THIS provider instead of a stream
               — so a press reaches us even at max/min volume,
               where no actual volume change would occur. The
               provider mirrors the alarm stream's range/current
               value so the system volume UI looks sane; any
               adjustment request stops the azan. Note this means
               volume keys do not change the real volume during
               the azan — pressing them stops it instead, which is
               exactly the requested behaviour. */
            try {
                int max = 15;
                int cur = 7;
                if (audioManager != null) {
                    max = Math.max(1, audioManager.getStreamMaxVolume(
                            AudioManager.STREAM_ALARM));
                    cur = audioManager.getStreamVolume(
                            AudioManager.STREAM_ALARM);
                }
                session.setPlaybackToRemote(new VolumeProvider(
                        VolumeProvider.VOLUME_CONTROL_ABSOLUTE, max, cur) {
                    @Override
                    public void onAdjustVolume(int direction) {
                        if (direction != 0) requestStop();
                    }

                    @Override
                    public void onSetVolumeTo(int volume) {
                        requestStop();
                    }
                });
            } catch (Exception ignored) {
            }
            session.setActive(true);
        } catch (Exception ignored) {
            mediaSession = null;
        }
    }

    /**
     * Power button / screen: ACTION_SCREEN_OFF stops the azan, and
     * so does ACTION_SCREEN_ON once the start-up grace period has
     * passed (that is the power press that wakes a dark screen).
     * Registered only while the azan plays.
     */
    private void setupScreenReceiver() {
        try {
            screenReceiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    String action = intent == null ? null
                            : intent.getAction();
                    if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                        requestStop();
                    } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                        if (System.currentTimeMillis()
                                - playbackStartedAtMs
                                >= SCREEN_ON_GRACE_MS) {
                            requestStop();
                        }
                    }
                }
            };
            IntentFilter filter = new IntentFilter();
            filter.addAction(Intent.ACTION_SCREEN_OFF);
            filter.addAction(Intent.ACTION_SCREEN_ON);
            registerReceiver(screenReceiver, filter);
        } catch (Exception ignored) {
            screenReceiver = null;
        }
    }

    /**
     * Fallback volume-key detection: watch Settings for changes
     * and compare the alarm/music/ring stream volumes against the
     * baselines captured after our own start-of-azan raise. Any
     * difference means the user pressed a volume button (or moved
     * a volume slider) — stop the azan. Unrelated settings changes
     * leave the volumes untouched and are ignored. The observer is
     * unregistered before the saved alarm volume is restored, so
     * the restore cannot retrigger it.
     */
    private void setupVolumeObserver() {
        try {
            if (audioManager == null) return;
            baselineAlarmVolume = audioManager.getStreamVolume(
                    AudioManager.STREAM_ALARM);
            baselineMusicVolume = audioManager.getStreamVolume(
                    AudioManager.STREAM_MUSIC);
            baselineRingVolume = audioManager.getStreamVolume(
                    AudioManager.STREAM_RING);
            volumeObserver = new ContentObserver(mainHandler) {
                @Override
                public void onChange(boolean selfChange) {
                    try {
                        if (audioManager == null) return;
                        if (audioManager.getStreamVolume(
                                        AudioManager.STREAM_ALARM)
                                        != baselineAlarmVolume
                                || audioManager.getStreamVolume(
                                        AudioManager.STREAM_MUSIC)
                                        != baselineMusicVolume
                                || audioManager.getStreamVolume(
                                        AudioManager.STREAM_RING)
                                        != baselineRingVolume) {
                            requestStop();
                        }
                    } catch (Exception ignored) {
                    }
                }
            };
            getContentResolver().registerContentObserver(
                    Settings.System.CONTENT_URI, true, volumeObserver);
        } catch (Exception ignored) {
            volumeObserver = null;
        }
    }

    private void teardownStopMechanisms() {
        if (volumeObserver != null) {
            try {
                getContentResolver().unregisterContentObserver(
                        volumeObserver);
            } catch (Exception ignored) {
            }
            volumeObserver = null;
        }
        if (screenReceiver != null) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (Exception ignored) {
            }
            screenReceiver = null;
        }
        if (mediaSession != null) {
            try {
                mediaSession.setActive(false);
                mediaSession.release();
            } catch (Exception ignored) {
            }
            mediaSession = null;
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
        if (finishing) return;
        finishing = true;
        /* Tear the stop mechanisms down first: unregistering the
           volume observer before restoring the alarm volume keeps
           the restore from looking like a volume-button press. */
        teardownStopMechanisms();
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
        /* Also reached via stopService (opening the app / JS
           stopAzan): clean up everything, including restoring a
           raised alarm volume. */
        finishing = true;
        teardownStopMechanisms();
        releasePlayer();
        restoreVolume();
        super.onDestroy();
    }
}
