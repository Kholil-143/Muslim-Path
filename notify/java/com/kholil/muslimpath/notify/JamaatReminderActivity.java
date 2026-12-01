package com.kholil.muslimpath.notify;

import android.app.Activity;
import android.content.res.AssetFileDescriptor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen jamaat reminder page (v2.3), opened by the full-screen
 * intent of the notification JamaatReminder posts when a jamaat silent
 * window starts (jamaat time − 5 minutes). Design follows the sample
 * Khalilur approved on 2026-11-29: dark-green card with a gold border,
 * the app's real launcher icon in a white rounded box at the top, the
 * waqt name + jamaat time, and a gold "ঠিক আছে" button that dismisses
 * the page. Built programmatically so no layout resources are needed.
 */
public class JamaatReminderActivity extends Activity {

    private static final int GOLD = Color.rgb(201, 162, 39);
    private static final int CREAM = Color.rgb(245, 238, 218);
    private static final int PALE_GOLD = Color.rgb(232, 207, 122);
    private static final int MUTED = Color.rgb(189, 180, 154);
    private static final int DARK_TEXT = Color.rgb(29, 26, 8);

    /* v2.9: the spoken waqt announcement (assets/announce/*.mp3). */
    private MediaPlayer announcePlayer;
    private AudioManager audioManager;
    private int savedAlarmVolume = -1;

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    /**
     * v2.9: plays this waqt's spoken announcement on the ALARM stream,
     * which stays audible even though the ringer has just been put
     * into silent/vibrate by the auto-silent window. If the alarm
     * volume is set very low it is raised for the announcement and
     * restored afterwards. Any failure is swallowed — the card itself
     * must always appear exactly as before.
     */
    private void playAnnouncement(String waqt) {
        try {
            String asset = JamaatReminder.announceAssetFor(waqt);
            if (asset == null) return;
            /* v3.1: JamaatAnnounceService already speaks the
               announcement at alarm time; this page's playback is now
               only the fallback for when the service could not start.
               If the service announced this jamaat moments ago, stay
               quiet — never speak it twice. Otherwise stamp the
               marker so a reopened page does not replay it either. */
            long jamaatMs = getIntent() == null ? 0
                    : getIntent().getLongExtra("jamaatMs", 0);
            /* v3.5: never speak for a jamaat whose time has passed. */
            if (jamaatMs > 0 && System.currentTimeMillis() >= jamaatMs) return;
            if (JamaatReminder.announceAlreadyStarted(jamaatMs)) return;
            JamaatReminder.markAnnounceStarted(jamaatMs);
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
            announcePlayer = mp;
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
                    stopAnnouncement();
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer p, int what, int extra) {
                    stopAnnouncement();
                    return true;
                }
            });
            mp.prepare();
            mp.start();
        } catch (Exception ignored) {
            stopAnnouncement();
        }
    }

    /** Stops the announcement (ঠিক আছে tap, completion or page close). */
    private void stopAnnouncement() {
        try {
            if (announcePlayer != null) {
                if (announcePlayer.isPlaying()) announcePlayer.stop();
                announcePlayer.release();
                announcePlayer = null;
            }
        } catch (Exception ignored) {
        }
        if (audioManager != null && savedAlarmVolume >= 0) {
            try {
                audioManager.setStreamVolume(AudioManager.STREAM_ALARM,
                        savedAlarmVolume, 0);
            } catch (Exception ignored) {
            }
            savedAlarmVolume = -1;
        }
    }

    @Override
    protected void onDestroy() {
        stopAnnouncement();
        super.onDestroy();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        /* v3.5: a stale open — the notification tapped after the
           jamaat time has passed — must never show the "৫ মিনিট
           বাকি" card or speak the announcement (Khalilur's
           report). Remove the notification and close at once. */
        long jamaatMs0 = getIntent() == null ? 0
                : getIntent().getLongExtra("jamaatMs", 0);
        if (jamaatMs0 > 0 && System.currentTimeMillis() >= jamaatMs0) {
            JamaatReminder.dismiss(this);
            finish();
            return;
        }
        String label = getIntent() == null ? null : getIntent().getStringExtra("label");
        if (label == null || label.isEmpty()) {
            // Never show a broken page without its waqt line.
            finish();
            return;
        }
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(5, 20, 15));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(20), dp(26), dp(20), dp(22));
        GradientDrawable cardBg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.rgb(11, 46, 35), Color.rgb(7, 31, 24)});
        cardBg.setCornerRadius(dp(22));
        cardBg.setStroke(dp(2), GOLD);
        card.setBackground(cardBg);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        cardLp.setMargins(dp(20), dp(20), dp(20), dp(20));
        root.addView(card, cardLp);

        // The app's real launcher icon in a white rounded box.
        LinearLayout iconBox = new LinearLayout(this);
        iconBox.setGravity(Gravity.CENTER);
        iconBox.setPadding(dp(5), dp(5), dp(5), dp(5));
        GradientDrawable iconBg = new GradientDrawable();
        iconBg.setColor(Color.WHITE);
        iconBg.setCornerRadius(dp(20));
        iconBox.setBackground(iconBg);
        ImageView icon = new ImageView(this);
        Drawable iconDrawable = null;
        try {
            iconDrawable = getPackageManager().getApplicationIcon(getPackageName());
        } catch (Exception ignored) {
        }
        if (iconDrawable == null) {
            iconDrawable = getApplicationInfo().loadIcon(getPackageManager());
        }
        icon.setImageDrawable(iconDrawable);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconBox.addView(icon, new LinearLayout.LayoutParams(dp(74), dp(74)));
        card.addView(iconBox, new LinearLayout.LayoutParams(dp(84), dp(84)));

        card.addView(text("আসসালামু আলাইকুম", 14, GOLD, false), lp(10));
        card.addView(text("জামাতের আর মাত্র\n৫ মিনিট বাকি", 25, CREAM, true), lp(8));
        card.addView(text(label, 17, PALE_GOLD, false), lp(6));

        View divider = new View(this);
        divider.setBackgroundColor(GOLD);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(dp(56), dp(2));
        divLp.topMargin = dp(14);
        card.addView(divider, divLp);

        card.addView(text("এখনই অজু করে নামাজের জন্য\nমসজিদের দিকে রওনা হোন",
                16, CREAM, false), lp(14));
        card.addView(text("ফোন এখন সাইলেন্ট মোডে আছে,\nনামাজ শেষে আগের মোডে ফিরে যাবে",
                13.5f, MUTED, false), lp(14));

        TextView ok = text("ঠিক আছে", 16, DARK_TEXT, true);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(GOLD);
        btnBg.setCornerRadius(dp(40));
        ok.setBackground(btnBg);
        ok.setPadding(0, dp(11), 0, dp(11));
        ok.setClickable(true);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                /* v2.9: "ঠিক আছে" also stops the spoken announcement. */
                stopAnnouncement();
                JamaatReminder.dismiss(JamaatReminderActivity.this);
                finish();
            }
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        okLp.topMargin = dp(18);
        card.addView(ok, okLp);

        setContentView(root);

        /* v2.9: speak this waqt's announcement as the card appears. */
        playAnnouncement(getIntent() == null ? null
                : getIntent().getStringExtra("waqt"));
    }

    private LinearLayout.LayoutParams lp(int topMarginDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(topMarginDp);
        return p;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }
}
