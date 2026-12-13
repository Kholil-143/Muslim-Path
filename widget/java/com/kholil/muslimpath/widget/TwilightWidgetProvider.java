package com.kholil.muslimpath.widget;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.Build;
import android.widget.RemoteViews;

import com.kholil.muslimpath.R;

import java.util.Calendar;
import java.util.Random;
import java.util.TimeZone;

/**
 * Fifth widget design (v5.1) — "Twilight", built to Khalilur's
 * approved widget5 samples (the v3 twilight design plus the dynamic
 * six-phase sheet): a 4x2 TIMELINE widget whose ENTIRE SCENE follows
 * the sun. At every update the provider works out which of six
 * phases the district is in — from the same PrayerTimes boundaries
 * the other widgets use — and redraws the whole sky for it:
 *
 *   ভোর      Fajr → Sunrise     plum-pink dawn, faint stars, horizon glow
 *   সকাল     Sunrise → Dhuhr    bright blue sky, high sun, NAVY text
 *   দুপুর    Dhuhr → Asr        brighter azure, top sun, NAVY text
 *   বিকেল    Asr → Sunset       warm amber, low sun
 *   সন্ধ্যা  Sunset → Isha      the approved v3 twilight, crescent, stars
 *   রাত      Isha → Fajr        deep navy, strong stars, crescent
 *
 * (Sunset keeps the other widgets' convention: Maghrib − 3 minutes.)
 *
 * The scene (sky gradient, stars, sun or crescent, mosque silhouette
 * with a gold rim light on the main dome and tiny lit windows, and
 * the double gold hairline frame) is drawn as ONE bitmap on a Canvas
 * and set on a full-size ImageView behind the content; the bottom
 * strip is a SECOND bitmap on its own ImageView — Canvas shapes the
 * Bengali labels natively. Since v5.6 the strip draws the sun's
 * path as a smooth ARC instead of the old straight Fajr→Isha line:
 * Fajr at the arc's left foot, the climb through যোহর near the
 * top, the descent through আসর to মাগরিব at the right foot, and
 * এশা just past it on the night side, joined by a dashed dip
 * below the horizon. The five dots sit on the arc PROPORTIONALLY
 * by their real times (the day span is Fajr→Maghrib), the sun —
 * or the crescent moon at night — rides the arc as the "now"
 * marker, and the travelled part of the arc glows gold. Since
 * 1.0.0 (Khalilur's approved 2026-12-13 sample) the arc is slim
 * and carries NO waqt labels — on the crowded descent আসর /
 * মাগরিব / এশা merged into each other — only সূর্যোদয় / সূর্যাস্ত
 * keep small labels at its two ends; the five waqt names + times
 * live below it in five equal-width separated CARDS (next waqt
 * gold, passed waqts green-ticked), so they can never collide.
 * Everything
 * else is TextViews whose colours are set per phase (white/gold on
 * the dark phases, deep navy / dark amber on the two bright ones),
 * and the countdown pill swaps between a dark-glass and a light-glass
 * drawable.
 *
 * Data and behaviour match the other widgets — same shared district
 * preference (PrayerWidgetProvider.PREFS_NAME), same PrayerTimes
 * computation, Hijri date with the Maghrib rollover rule
 * (PrayerWidgetProvider.hijriDisplay), prayer names via
 * PrayerWidgetProvider.prayerName (জুম'আ on Fridays), and the same
 * per-minute refresh chain pattern (own tick action and request
 * code). Like the compact / colourful / onyx widgets it has NO
 * configure activity, so it places immediately with the default
 * district; tapping the district line or the dates opens the
 * district picker, tapping the body opens the app.
 *
 * Time format follows the approved samples: bare "৫:১২"-style times
 * (no AM/PM) with a Bengali day-part prefix in the hero — so, like
 * the Onyx widget, this provider formats with its own shortTime()
 * rather than BengaliDate.formatTime(). Digits are Bengali
 * throughout, via BengaliDate.bnDigits().
 */
public class TwilightWidgetProvider extends AppWidgetProvider {

    private static final String ACTION_TICK =
            "com.kholil.muslimpath.widget.ACTION_MINUTE_TICK_TWILIGHT";
    private static final int TICK_REQUEST_CODE = 4246;

    private static final String[] WEEKDAYS_W5 = {
            "রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার"};

    /** Hero time prefix per waqt index (ফজর, সূর্যোদয়, যোহর, আসর,
     *  মাগরিব, এশা) — the approved samples' wording: Fajr is ভোর,
     *  Dhuhr is দুপুর even though it can fall before 12:00, Maghrib
     *  is বিকেল, Isha is সন্ধ্যা. */
    private static final String[] HERO_PREFIX = {
            "ভোর", "সকাল", "দুপুর", "বিকেল", "বিকেল", "সন্ধ্যা"};

    // ------------------------------------------------------------------
    // Phases and palettes (colours taken from the approved render
    // script make_widget5_phases.py, in the sample's 1560x760 space)
    // ------------------------------------------------------------------

    private enum Phase {
        DAWN("ভোর"), MORNING("সকাল"), NOON("দুপুর"),
        AFTERNOON("বিকেল"), DUSK("সন্ধ্যা"), NIGHT("রাত");

        final String bnName;

        Phase(String bnName) {
            this.bnName = bnName;
        }
    }

    /** Everything about a phase's scene that the bitmaps and the
     *  TextView colours need. Sky stops / sun geometry are in the
     *  sample's 1560x760 coordinate space; the scene canvas is
     *  scaled to fit. */
    private static final class Palette {
        final int[] skyColors;
        final float[] skyPos;
        final boolean darkText;
        final int starAlpha;
        final float sunCx, sunCy, sunR;
        final int sunGlowAlpha;
        final boolean sunDisc;
        final boolean moon;
        final int ink;

        Palette(int[] skyColors, float[] skyPos, boolean darkText, int starAlpha,
                float sunCx, float sunCy, float sunR, int sunGlowAlpha,
                boolean sunDisc, boolean moon, int ink) {
            this.skyColors = skyColors;
            this.skyPos = skyPos;
            this.darkText = darkText;
            this.starAlpha = starAlpha;
            this.sunCx = sunCx;
            this.sunCy = sunCy;
            this.sunR = sunR;
            this.sunGlowAlpha = sunGlowAlpha;
            this.sunDisc = sunDisc;
            this.moon = moon;
            this.ink = ink;
        }
    }

    private static int rgb(int r, int g, int b) {
        return Color.rgb(r, g, b);
    }

    private static Palette paletteFor(Phase phase) {
        switch (phase) {
            case DAWN:
                return new Palette(
                        new int[]{rgb(36, 24, 64), rgb(94, 50, 96),
                                rgb(190, 104, 108), rgb(238, 168, 108)},
                        new float[]{0f, 0.45f, 0.75f, 1f},
                        false, 60, 811f, 790f, 54f, 130, false, false,
                        Color.argb(208, 40, 18, 44));
            case MORNING:
                return new Palette(
                        new int[]{rgb(58, 122, 198), rgb(104, 170, 226),
                                rgb(168, 214, 240), rgb(216, 238, 244)},
                        new float[]{0f, 0.5f, 0.8f, 1f},
                        true, 0, 1248f, 148f, 46f, 120, true, false,
                        Color.argb(218, 22, 40, 72));
            case NOON:
                return new Palette(
                        new int[]{rgb(34, 104, 198), rgb(84, 164, 234),
                                rgb(156, 210, 248), rgb(208, 238, 250)},
                        new float[]{0f, 0.5f, 0.8f, 1f},
                        true, 0, 811f, 96f, 50f, 130, true, false,
                        Color.argb(218, 20, 38, 70));
            case AFTERNOON:
                return new Palette(
                        new int[]{rgb(50, 30, 72), rgb(116, 56, 80),
                                rgb(198, 108, 60), rgb(230, 148, 80)},
                        new float[]{0f, 0.45f, 0.78f, 1f},
                        false, 26, 1279f, 300f, 50f, 130, true, false,
                        Color.argb(208, 26, 12, 34));
            case DUSK:
                return new Palette(
                        new int[]{rgb(24, 14, 52), rgb(66, 26, 84), rgb(128, 52, 84),
                                rgb(186, 92, 58), rgb(214, 122, 66)},
                        new float[]{0f, 0.45f, 0.72f, 0.9f, 1f},
                        false, 120, 811f, 816f, 58f, 120, false, true,
                        Color.argb(205, 16, 8, 26));
            case NIGHT:
            default:
                return new Palette(
                        new int[]{rgb(6, 8, 30), rgb(13, 18, 48),
                                rgb(22, 28, 66), rgb(30, 36, 80)},
                        new float[]{0f, 0.5f, 0.8f, 1f},
                        false, 190, 0f, 0f, 0f, 0, false, true,
                        Color.argb(225, 6, 5, 16));
        }
    }

    // Text colours per phase family (from the approved samples).
    private static int colPri(boolean darkText) {
        return darkText ? 0xFF102244 : Color.WHITE;
    }

    private static int colGold(boolean darkText) {
        return darkText ? 0xFFB0760C : 0xFFF0C75E;
    }

    private static int colSoft(boolean darkText) {
        return darkText ? 0xFF2E4266 : 0xFFF0E4EB;
    }

    private static int colFaint(boolean darkText) {
        return darkText ? 0xFF566A8A : 0xFFCEB6CD;
    }

    // ------------------------------------------------------------------
    // AppWidgetProvider lifecycle — same pattern as the other widgets
    // ------------------------------------------------------------------

    @Override
    public void onEnabled(Context context) {
        super.onEnabled(context);
        scheduleNextMinuteTick(context);
    }

    @Override
    public void onDisabled(Context context) {
        cancelMinuteTick(context);
        super.onDisabled(context);
    }

    @Override
    public void onUpdate(Context context, AppWidgetManager appWidgetManager, int[] appWidgetIds) {
        for (int appWidgetId : appWidgetIds) {
            updateWidget(context, appWidgetManager, appWidgetId);
        }
        scheduleNextMinuteTick(context);
        // 1.0.0: backup check for the seasonal Ramadan widget gate
        // (throttled to hourly inside maybeSync), in case its daily
        // Maghrib alarm chain was ever broken.
        RamadanWidgetGate.maybeSync(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_TICK.equals(intent.getAction())) {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(
                    new ComponentName(context, TwilightWidgetProvider.class));
            onUpdate(context, manager, ids);
        }
    }

    private static PendingIntent minuteTickIntent(Context context) {
        Intent intent = new Intent(context, TwilightWidgetProvider.class);
        intent.setAction(ACTION_TICK);
        return PendingIntent.getBroadcast(context, TICK_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void scheduleNextMinuteTick(Context context) {
        AlarmManager alarmManager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        long nextMinuteMs = nowMs - (nowMs % 60000L) + 60000L + 250L;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(
                        AlarmManager.RTC, nextMinuteMs, minuteTickIntent(context));
            } else {
                alarmManager.set(AlarmManager.RTC, nextMinuteMs, minuteTickIntent(context));
            }
        } catch (Exception e) {
            // The 30-minute system updates still keep the widget current.
        }
    }

    private static void cancelMinuteTick(Context context) {
        AlarmManager alarmManager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager != null) {
            alarmManager.cancel(minuteTickIntent(context));
        }
    }

    /** Refresh every placed Twilight widget (district change). */
    public static void refreshAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(
                new ComponentName(context, TwilightWidgetProvider.class));
        for (int id : ids) {
            updateWidget(context, manager, id);
        }
    }

    // ------------------------------------------------------------------
    // The update itself
    // ------------------------------------------------------------------

    static void updateWidget(Context context, AppWidgetManager manager, int appWidgetId) {
        SharedPreferences prefs = context.getSharedPreferences(
                PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
        String district = prefs.getString(PrayerWidgetProvider.KEY_DISTRICT,
                PrayerWidgetProvider.DEFAULT_DISTRICT);
        double latitude = prefs.getFloat(PrayerWidgetProvider.KEY_LATITUDE,
                (float) PrayerWidgetProvider.DEFAULT_LATITUDE);
        double longitude = prefs.getFloat(PrayerWidgetProvider.KEY_LONGITUDE,
                (float) PrayerWidgetProvider.DEFAULT_LONGITUDE);

        Calendar now = Calendar.getInstance();
        double timeZone = TimeZone.getDefault().getOffset(now.getTimeInMillis()) / 3600000.0;

        PrayerTimes.Result times = PrayerTimes.compute(
                now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1,
                now.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);

        double nowAbs = now.get(Calendar.HOUR_OF_DAY)
                + now.get(Calendar.MINUTE) / 60.0
                + now.get(Calendar.SECOND) / 3600.0;
        // Sunset = Maghrib - 3 minutes, the other widgets' convention;
        // it is both a phase boundary (বিকেল → সন্ধ্যা) and the
        // timeline's sunset marker.
        double sunset = times.maghrib - 3.0 / 60.0;

        Phase phase = phaseFor(nowAbs, times, sunset);
        Palette pal = paletteFor(phase);
        boolean darkText = pal.darkText;

        // Next waqt on an absolute-hours timeline (today 00:00 = 0),
        // correct across midnight exactly like the Onyx widget:
        // before Fajr the previous point is yesterday's Isha; after
        // Isha the next point is tomorrow's Fajr.
        double[] all = {times.fajr, times.sunrise, times.dhuhr,
                times.asr, times.maghrib, times.isha};
        int next = -1;
        double nextTime = 0, nextAbs = 0;
        for (int i = 0; i < all.length; i++) {
            if (all[i] > nowAbs) {
                next = i;
                nextTime = all[i];
                nextAbs = all[i];
                break;
            }
        }
        if (next < 0) { // after Isha: tomorrow's Fajr
            Calendar tomorrow = (Calendar) now.clone();
            tomorrow.add(Calendar.DAY_OF_MONTH, 1);
            PrayerTimes.Result t = PrayerTimes.compute(
                    tomorrow.get(Calendar.YEAR), tomorrow.get(Calendar.MONTH) + 1,
                    tomorrow.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);
            next = 0;
            nextTime = t.fajr;
            nextAbs = t.fajr + 24.0;
        }
        double remain = nextAbs - nowAbs;
        String nextName = PrayerWidgetProvider.prayerName(next, now);

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_twilight);

        // The two bitmaps: the whole scene, and the arc + cards strip.
        views.setImageViewBitmap(R.id.iv_scene_w5, drawSceneBitmap(pal));
        views.setImageViewBitmap(R.id.iv_timeline_w5,
                drawTimelineBitmap(times, sunset, next, nowAbs, now, darkText));

        // Header right: Hijri date (gold, Maghrib rollover rule), then
        // weekday + Bengali date — the approved samples' order.
        views.setTextViewText(R.id.tv_hijri_w5,
                PrayerWidgetProvider.hijriDisplay(now, times.maghrib));
        String weekday = WEEKDAYS_W5[now.get(Calendar.DAY_OF_WEEK) - 1];
        views.setTextViewText(R.id.tv_dates_w5,
                weekday + " • " + BengaliDate.formatBengaliDate(now));

        // Live clock (left) with the phase's own name + district —
        // the samples' "বিকেল • ভাঙ্গা, ফরিদপুর" line.
        views.setTextViewText(R.id.tv_clock_w5, shortTime(nowAbs));
        views.setTextViewText(R.id.tv_part_w5, phase.bnName + " • " + district);

        // Hero: next waqt name, its time with the day-part prefix,
        // and the countdown in the glass pill.
        views.setTextViewText(R.id.tv_next_name_w5, nextName);
        views.setTextViewText(R.id.tv_next_time_w5,
                HERO_PREFIX[next] + " " + shortTime(nextTime));
        views.setTextViewText(R.id.tv_countdown_w5, "বাকি " + countdownText(remain));
        views.setInt(R.id.tv_countdown_w5, "setBackgroundResource",
                darkText ? R.drawable.widget_w5_pill_light : R.drawable.widget_w5_pill_dark);

        // Per-phase text colours.
        views.setTextColor(R.id.tv_brand_w5, colPri(darkText));
        views.setTextColor(R.id.tv_brand_sub_w5, colFaint(darkText));
        views.setTextColor(R.id.tv_hijri_w5, colGold(darkText));
        views.setTextColor(R.id.tv_dates_w5, colSoft(darkText));
        views.setTextColor(R.id.tv_clock_w5, colPri(darkText));
        views.setTextColor(R.id.tv_part_w5, colSoft(darkText));
        views.setTextColor(R.id.tv_next_lbl_w5, colGold(darkText));
        views.setTextColor(R.id.tv_next_name_w5, colPri(darkText));
        views.setTextColor(R.id.tv_next_time_w5, colGold(darkText));
        views.setTextColor(R.id.tv_countdown_w5, colPri(darkText));

        // Tapping the district line or the dates reopens the district picker.
        Intent configIntent = new Intent(context, WidgetConfigActivity.class);
        configIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        configIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent configPending = PendingIntent.getActivity(context, appWidgetId + 5000,
                configIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.tv_part_w5, configPending);
        views.setOnClickPendingIntent(R.id.tv_hijri_w5, configPending);
        views.setOnClickPendingIntent(R.id.tv_dates_w5, configPending);

        // Tapping the widget body opens the app.
        Intent launch = context.getPackageManager()
                .getLaunchIntentForPackage(context.getPackageName());
        if (launch != null) {
            PendingIntent launchPending = PendingIntent.getActivity(context, 5, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.widget_root_w5, launchPending);
        }

        manager.updateAppWidget(appWidgetId, views);
    }

    /** The six sun phases, bounded by the district's own prayer
     *  times: রাত Isha→Fajr, ভোর Fajr→Sunrise, সকাল Sunrise→Dhuhr,
     *  দুপুর Dhuhr→Asr, বিকেল Asr→Sunset, সন্ধ্যা Sunset→Isha. */
    static Phase phaseFor(double nowAbs, PrayerTimes.Result t, double sunset) {
        if (nowAbs >= t.isha || nowAbs < t.fajr) {
            return Phase.NIGHT;
        }
        if (nowAbs < t.sunrise) {
            return Phase.DAWN;
        }
        if (nowAbs < t.dhuhr) {
            return Phase.MORNING;
        }
        if (nowAbs < t.asr) {
            return Phase.NOON;
        }
        if (nowAbs < sunset) {
            return Phase.AFTERNOON;
        }
        return Phase.DUSK;
    }

    /** "৫:১২"-style 12-hour time with Bengali digits, no AM/PM — the
     *  approved samples' format (same helper as the Onyx widget). */
    static String shortTime(double hours) {
        if (Double.isNaN(hours)) {
            return "--:--";
        }
        int totalMinutes = (int) Math.round(hours * 60.0);
        totalMinutes = ((totalMinutes % 1440) + 1440) % 1440;
        int hh = totalMinutes / 60;
        int mm = totalMinutes % 60;
        int h12 = hh % 12;
        if (h12 == 0) {
            h12 = 12;
        }
        return BengaliDate.bnDigits(h12 + ":" + (mm < 10 ? "0" : "") + mm);
    }

    /** Countdown for the pill: "০:৫১:৪২" (H:MM:SS, Bengali digits). */
    static String countdownText(double remainHours) {
        int totalSeconds = (int) Math.ceil(remainHours * 3600.0);
        if (totalSeconds < 0) {
            totalSeconds = 0;
        }
        int h = totalSeconds / 3600;
        int m = (totalSeconds % 3600) / 60;
        int s = totalSeconds % 60;
        return BengaliDate.bnDigits(h + ":"
                + (m < 10 ? "0" : "") + m + ":"
                + (s < 10 ? "0" : "") + s);
    }

    // ------------------------------------------------------------------
    // Scene bitmap — the whole sky in the sample's 1560x760 space,
    // drawn on a 1170x570 canvas scaled by 0.75 (the scene carries
    // no text, so the smaller bitmap is invisible; the timeline
    // bitmap below stays full-width for crisp labels).
    // ------------------------------------------------------------------

    private static final float SCENE_W = 1560f;
    private static final float SCENE_H = 760f;
    private static final float SCENE_SCALE = 0.75f;

    private static Bitmap drawSceneBitmap(Palette pal) {
        Bitmap bitmap = Bitmap.createBitmap(
                Math.round(SCENE_W * SCENE_SCALE), Math.round(SCENE_H * SCENE_SCALE),
                Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.scale(SCENE_SCALE, SCENE_SCALE);

        // Sky: vertical multi-stop gradient.
        Paint sky = new Paint();
        sky.setShader(new LinearGradient(0, 0, 0, SCENE_H,
                pal.skyColors, pal.skyPos, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, SCENE_W, SCENE_H, sky);

        // Stars (dawn / afternoon / dusk / night only), strongest
        // near the top of the sky. Seeded so the sky does not
        // reshuffle at every minute tick.
        if (pal.starAlpha > 0) {
            Random rand = new Random(7);
            Paint star = new Paint(Paint.ANTI_ALIAS_FLAG);
            star.setStyle(Paint.Style.FILL);
            for (int i = 0; i < 90; i++) {
                float x = rand.nextFloat() * SCENE_W;
                float y = rand.nextFloat() * SCENE_H * 0.42f;
                float r = 1.5f + rand.nextFloat() * 2f;
                double a = pal.starAlpha * (1.0 - y / (SCENE_H * 0.5))
                        * (0.5 + 0.5 * rand.nextFloat());
                int alpha = (int) Math.max(0, Math.min(255, a));
                star.setColor(Color.argb(alpha, 255, 246, 220));
                canvas.drawCircle(x, y, r, star);
            }
        }

        // Sun: a soft radial glow, plus the disc itself when the
        // phase keeps it above the horizon (dawn and dusk are
        // glow-only — the disc sits below the skyline there).
        if (pal.sunGlowAlpha > 0) {
            Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
            glow.setShader(new RadialGradient(pal.sunCx, pal.sunCy, pal.sunR * 4f,
                    Color.argb(pal.sunGlowAlpha, 255, 196, 100),
                    Color.argb(0, 255, 196, 100), Shader.TileMode.CLAMP));
            canvas.drawCircle(pal.sunCx, pal.sunCy, pal.sunR * 4f, glow);
            if (pal.sunDisc) {
                Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
                disc.setStyle(Paint.Style.FILL);
                disc.setColor(Color.rgb(255, 214, 110));
                canvas.drawCircle(pal.sunCx, pal.sunCy, pal.sunR, disc);
                disc.setColor(Color.rgb(255, 228, 150));
                canvas.drawCircle(pal.sunCx, pal.sunCy, pal.sunR - 8f, disc);
            }
        }

        // Crescent (dusk / night): two overlapping circles filled
        // with the EVEN_ODD rule, so the cut-out shows the sky
        // itself — no erased hole, no flat disc.
        if (pal.moon) {
            Path crescent = new Path();
            crescent.setFillType(Path.FillType.EVEN_ODD);
            crescent.addCircle(SCENE_W - 165f, 235f, 60f, Path.Direction.CW);
            crescent.addCircle(SCENE_W - 128f, 218f, 60f, Path.Direction.CW);
            Paint moonPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            moonPaint.setStyle(Paint.Style.FILL);
            moonPaint.setColor(Color.argb(235, 240, 199, 94));
            canvas.drawPath(crescent, moonPaint);
        }

        // Mosque silhouette along the bottom: main dome, two side
        // domes, two minarets, on a ground band.
        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(pal.ink);
        float base = SCENE_H;
        canvas.drawRect(0, base - 64f, SCENE_W, base, ink);
        drawDome(canvas, ink, 780f, 300f, 120f, base - 190f, base);
        drawDome(canvas, ink, 520f, 170f, 80f, base - 140f, base);
        drawDome(canvas, ink, 1040f, 170f, 80f, base - 140f, base);
        for (float mx : new float[]{120f, SCENE_W - 120f}) {
            canvas.drawRect(mx - 13f, base - 300f, mx + 13f, base, ink);
            canvas.drawRect(mx - 24f, base - 236f, mx + 24f, base - 224f, ink);
            Path cap = new Path();
            cap.moveTo(mx - 15f, base - 300f);
            cap.lineTo(mx + 15f, base - 300f);
            cap.lineTo(mx, base - 356f);
            cap.close();
            canvas.drawPath(cap, ink);
        }

        // Gold rim light along the dome tops + tiny lit windows —
        // the restrained premium touches of the approved v3 sample.
        Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
        rim.setStyle(Paint.Style.STROKE);
        rim.setColor(Color.argb(pal.darkText ? 150 : 130, 255, 196, 100));
        rim.setStrokeWidth(3f);
        canvas.drawArc(new RectF(630f, 570f, 930f, 810f), 180f, 180f, false, rim);
        rim.setColor(Color.argb(85, 255, 196, 100));
        rim.setStrokeWidth(2f);
        canvas.drawArc(new RectF(435f, 620f, 605f, 780f), 180f, 180f, false, rim);
        canvas.drawArc(new RectF(955f, 620f, 1125f, 780f), 180f, 180f, false, rim);
        Paint window = new Paint(Paint.ANTI_ALIAS_FLAG);
        window.setStyle(Paint.Style.FILL);
        window.setColor(Color.argb(200, 255, 205, 110));
        float[][] windows = {{720f, 664f}, {824f, 664f}, {772f, 630f},
                {518f, 676f}, {1028f, 676f}};
        for (float[] w : windows) {
            canvas.drawOval(new RectF(w[0] - 3f, w[1] - 5f, w[0] + 3f, w[1] + 5f), window);
        }

        // Double gold hairline frame.
        Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
        frame.setStyle(Paint.Style.STROKE);
        frame.setColor(pal.darkText
                ? Color.argb(140, 176, 118, 12) : Color.argb(120, 240, 199, 94));
        frame.setStrokeWidth(3f);
        canvas.drawRoundRect(new RectF(3f, 3f, SCENE_W - 3f, SCENE_H - 3f), 64f, 64f, frame);
        frame.setColor(pal.darkText
                ? Color.argb(60, 176, 118, 12) : Color.argb(45, 240, 199, 94));
        frame.setStrokeWidth(2f);
        canvas.drawRoundRect(new RectF(13f, 13f, SCENE_W - 13f, SCENE_H - 13f), 56f, 56f, frame);

        return bitmap;
    }

    /** One silhouette dome: a filled half-disc on a body rect, with
     *  the small finial ball + spike on top (the sample's shapes). */
    private static void drawDome(Canvas canvas, Paint ink, float cx, float width,
                                 float height, float topY, float base) {
        canvas.drawArc(new RectF(cx - width / 2f, topY, cx + width / 2f, topY + height * 2f),
                180f, 180f, true, ink);
        canvas.drawRect(cx - width / 2f, topY + height, cx + width / 2f, base, ink);
        canvas.drawOval(new RectF(cx - 5f, topY - 16f, cx + 5f, topY - 6f), ink);
        canvas.drawRect(cx - 2f, topY - 26f, cx + 2f, topY - 12f, ink);
    }

    // ------------------------------------------------------------------
    // Bottom bitmap — 1560x300, drawn full-width so the Bengali
    // labels stay crisp: the slim sun/moon arc on top, and below it
    // the five waqt CARDS (1.0.0 redesign, Khalilur's approved
    // 2026-12-13 sample). The waqt names + times no longer sit on
    // the arc — on the crowded descent আসর / মাগরিব / এশা merged
    // into each other — they live in five equal-width separated
    // cards instead, so they can never collide: the next waqt's
    // card is gold, the ones already passed carry a green tick,
    // and only সূর্যোদয় / সূর্যাস্ত keep small labels, at the arc's
    // two ends.
    //
    // Arc geometry: a slim half-ellipse over a horizon line. Fajr
    // is the arc's left foot, Maghrib the right foot; যোহর lands
    // near the top and আসর on the descent, all placed
    // PROPORTIONALLY by their real times across the Fajr→Maghrib
    // day span. এশা sits just past Maghrib on the night side,
    // joined by a dashed dip below the horizon. The sun — or the
    // crescent moon at night — rides the arc as the "now" marker,
    // and the travelled part of the arc glows gold.
    // ------------------------------------------------------------------

    private static final float TL_W = 1560f;
    private static final float TL_H = 300f;
    private static final float ARC_CX = 730f;
    private static final float ARC_CY = 92f;   // the horizon
    private static final float ARC_RX = 540f;
    private static final float ARC_RY = 44f;
    private static final float ISHA_X = 1420f;  // night-side point

    // The five equal cards (sample geometry, scaled to this bitmap).
    private static final float CARD_MARGIN = 46f;
    private static final float CARD_GAP = 16f;
    private static final float CARD_TOP = 122f;
    private static final float CARD_H = 158f;

    /** Point on the day arc for a time of day: the fraction of the
     *  Fajr→Maghrib span mapped onto the half-ellipse (Fajr = left
     *  foot, Maghrib = right foot, the span's midpoint = the top).
     *  Returns {x, y}. */
    private static float[] arcPoint(double timeHours, double fajr, double maghrib) {
        double span = maghrib - fajr;
        double f = span > 0 ? (timeHours - fajr) / span : 0.0;
        if (f < 0.0) {
            f = 0.0;
        }
        if (f > 1.0) {
            f = 1.0;
        }
        double a = Math.PI * (1.0 - f);
        return new float[]{
                (float) (ARC_CX + ARC_RX * Math.cos(a)),
                (float) (ARC_CY - ARC_RY * Math.sin(a))};
    }

    /** A sub-path of the day ellipse between two angles (radians;
     *  0 = Maghrib foot, PI = Fajr foot), built from small steps so
     *  strokes follow the curve smoothly. */
    private static Path arcPath(double a0, double a1) {
        Path path = new Path();
        int steps = 48;
        for (int i = 0; i <= steps; i++) {
            double a = a0 + (a1 - a0) * i / steps;
            float x = (float) (ARC_CX + ARC_RX * Math.cos(a));
            float y = (float) (ARC_CY - ARC_RY * Math.sin(a));
            if (i == 0) {
                path.moveTo(x, y);
            } else {
                path.lineTo(x, y);
            }
        }
        return path;
    }

    /** A small crescent — two overlapping circles with the EVEN_ODD
     *  fill rule, so the cut-out shows what is behind it (the same
     *  trick as the scene's crescent). */
    private static Path crescentPath(float cx, float cy, float r) {
        Path path = new Path();
        path.setFillType(Path.FillType.EVEN_ODD);
        path.addCircle(cx, cy, r, Path.Direction.CW);
        path.addCircle(cx + r * 0.42f, cy - r * 0.30f, r * 0.88f, Path.Direction.CW);
        return path;
    }

    private static Bitmap drawTimelineBitmap(PrayerTimes.Result times, double sunset,
                                             int next, double nowAbs, Calendar now,
                                             boolean darkText) {
        Bitmap bitmap = Bitmap.createBitmap(
                Math.round(TL_W), Math.round(TL_H), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);

        int gold = darkText ? Color.rgb(176, 118, 12) : Color.rgb(240, 199, 94);
        double fajr = times.fajr;
        double maghrib = times.maghrib;
        boolean night = nowAbs >= times.isha || nowAbs < fajr;
        boolean dusk = !night && nowAbs >= sunset;

        float[] maghribPt = arcPoint(maghrib, fajr, maghrib);

        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeCap(Paint.Cap.ROUND);

        // The horizon: a faint dashed line under the arc's feet.
        track.setColor(darkText ? Color.argb(70, 16, 34, 70)
                : Color.argb(55, 255, 255, 255));
        track.setStrokeWidth(3f);
        track.setPathEffect(new DashPathEffect(new float[]{10f, 9f}, 0f));
        canvas.drawLine(70f, ARC_CY, 1490f, ARC_CY, track);

        // The night side: from Maghrib the track dips below the
        // horizon in a dashed sag down to এশা — the sun is gone,
        // the night has begun.
        track.setColor(darkText ? Color.argb(110, 16, 34, 70)
                : Color.argb(95, 255, 255, 255));
        track.setStrokeWidth(4f);
        Path dip = new Path();
        dip.moveTo(maghribPt[0], maghribPt[1]);
        dip.quadTo(1346f, 112f, ISHA_X, ARC_CY);
        canvas.drawPath(dip, track);
        track.setPathEffect(null);

        // The day arc itself: a faint base over the whole
        // Fajr→Maghrib sweep.
        track.setColor(darkText ? Color.argb(110, 16, 34, 70)
                : Color.argb(85, 255, 255, 255));
        track.setStrokeWidth(5f);
        canvas.drawPath(arcPath(0.0, Math.PI), track);

        // The travelled part glows gold — a wide low-alpha glow
        // pass under a solid core. By day it runs Fajr → sun; at
        // dusk the whole arc (the sun's journey is complete); at
        // night it runs Maghrib → moon, back over the arc.
        double aFrom;
        double aTo;
        if (night) {
            double nightSpan = (fajr + 24.0) - maghrib;
            double eff = nowAbs < maghrib ? nowAbs + 24.0 : nowAbs;
            double nf = nightSpan > 0 ? (eff - maghrib) / nightSpan : 0.0;
            if (nf < 0.0) {
                nf = 0.0;
            }
            if (nf > 1.0) {
                nf = 1.0;
            }
            aFrom = 0.0;
            aTo = Math.PI * nf;
        } else if (dusk) {
            aFrom = 0.0;
            aTo = Math.PI;
        } else {
            double daySpan = maghrib - fajr;
            double df = daySpan > 0 ? (nowAbs - fajr) / daySpan : 0.0;
            if (df < 0.0) {
                df = 0.0;
            }
            if (df > 1.0) {
                df = 1.0;
            }
            aFrom = Math.PI * (1.0 - df);
            aTo = Math.PI;
        }
        track.setColor(Color.argb(darkText ? 55 : 45,
                Color.red(gold), Color.green(gold), Color.blue(gold)));
        track.setStrokeWidth(12f);
        canvas.drawPath(arcPath(aFrom, aTo), track);
        track.setColor(Color.argb(235,
                Color.red(gold), Color.green(gold), Color.blue(gold)));
        track.setStrokeWidth(6f);
        canvas.drawPath(arcPath(aFrom, aTo), track);

        // সূর্যোদয় / সূর্যাস্ত: the only labels left on the arc,
        // small, above its two ends (the approved sample; inset a
        // little so they clear the scene's minarets). Dark
        // amber on the bright phases, gold on the dark ones, so
        // they read against every sky.
        Paint markerText = new Paint(Paint.ANTI_ALIAS_FLAG);
        markerText.setColor(gold);
        markerText.setTextSize(32f);
        markerText.setTextAlign(Paint.Align.CENTER);
        markerText.setTypeface(Typeface.DEFAULT_BOLD);
        String[] markerLabels = {
                "সূর্যোদয় " + shortTime(times.sunrise),
                "সূর্যাস্ত " + shortTime(sunset)};
        float[] markerX = {252f, 1320f};
        for (int m = 0; m < markerLabels.length; m++) {
            float half = markerText.measureText(markerLabels[m]) / 2f;
            float lx = Math.max(8f + half, Math.min(markerX[m], TL_W - 8f - half));
            canvas.drawText(markerLabels[m], lx, 58f, markerText);
        }

        // The traveller — the "now" marker: the sun by day, riding
        // the arc with its glow; at dusk only its glow is left,
        // just under the horizon past Maghrib; at night the
        // crescent moon rides the arc from the Maghrib end back
        // over the top toward Fajr.
        if (night) {
            double nightSpan = (fajr + 24.0) - maghrib;
            double eff = nowAbs < maghrib ? nowAbs + 24.0 : nowAbs;
            double nf = nightSpan > 0 ? (eff - maghrib) / nightSpan : 0.0;
            if (nf < 0.0) {
                nf = 0.0;
            }
            if (nf > 1.0) {
                nf = 1.0;
            }
            double a = Math.PI * nf;
            float mx = (float) (ARC_CX + ARC_RX * Math.cos(a));
            float my = (float) (ARC_CY - ARC_RY * Math.sin(a));
            Paint moonPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            moonPaint.setStyle(Paint.Style.FILL);
            moonPaint.setColor(Color.argb(235, 240, 199, 94));
            canvas.drawPath(crescentPath(mx, my, 13f), moonPaint);
        } else if (dusk) {
            Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
            glow.setShader(new RadialGradient(maghribPt[0] + 12f, ARC_CY + 18f, 54f,
                    Color.argb(90, 255, 196, 100), Color.argb(0, 255, 196, 100),
                    Shader.TileMode.CLAMP));
            canvas.drawCircle(maghribPt[0] + 12f, ARC_CY + 18f, 54f, glow);
        } else {
            float[] sunPt = arcPoint(nowAbs, fajr, maghrib);
            Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
            glow.setShader(new RadialGradient(sunPt[0], sunPt[1], 56f,
                    Color.argb(darkText ? 90 : 120, 255, 196, 100),
                    Color.argb(0, 255, 196, 100), Shader.TileMode.CLAMP));
            canvas.drawCircle(sunPt[0], sunPt[1], 56f, glow);
            Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
            disc.setStyle(Paint.Style.FILL);
            disc.setColor(Color.rgb(255, 214, 110));
            canvas.drawCircle(sunPt[0], sunPt[1], 14f, disc);
            disc.setColor(Color.rgb(255, 228, 150));
            canvas.drawCircle(sunPt[0], sunPt[1], 10f, disc);
        }

        // The five waqt dots on the arc, proportionally placed —
        // no labels on the arc any more (the cards below carry
        // them). The next waqt's dot is bigger gold with a halo.
        // (When the next point is সূর্যোদয়, index 1, no dot
        // highlights — sunrise is a label, not a dot.)
        int[] waqtIdx = {0, 2, 3, 4, 5};
        double[] waqtTimes = {times.fajr, times.dhuhr, times.asr, times.maghrib, times.isha};
        Paint dotFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        dotFill.setStyle(Paint.Style.FILL);
        Paint dotRing = new Paint(Paint.ANTI_ALIAS_FLAG);
        dotRing.setStyle(Paint.Style.STROKE);
        for (int p = 0; p < waqtIdx.length; p++) {
            float[] pt = waqtIdx[p] == 5
                    ? new float[]{ISHA_X, ARC_CY}
                    : arcPoint(waqtTimes[p], fajr, maghrib);
            boolean isNext = waqtIdx[p] == next;
            if (isNext) {
                dotRing.setColor(Color.argb(darkText ? 110 : 90,
                        Color.red(gold), Color.green(gold), Color.blue(gold)));
                dotRing.setStrokeWidth(3f);
                canvas.drawCircle(pt[0], pt[1], 22f, dotRing);
                dotFill.setColor(Color.rgb(240, 199, 94));
                canvas.drawCircle(pt[0], pt[1], 13f, dotFill);
                dotRing.setColor(Color.rgb(255, 244, 205));
                dotRing.setStrokeWidth(3f);
                canvas.drawCircle(pt[0], pt[1], 13f, dotRing);
            } else {
                dotFill.setColor(darkText ? Color.WHITE : Color.rgb(38, 20, 56));
                canvas.drawCircle(pt[0], pt[1], 9f, dotFill);
                dotRing.setColor(darkText
                        ? Color.argb(230, 16, 34, 70) : Color.argb(225, 255, 255, 255));
                dotRing.setStrokeWidth(4f);
                canvas.drawCircle(pt[0], pt[1], 9f, dotRing);
            }
        }

        // The five waqt cards — equal width, separated, so আসর /
        // মাগরিব / এশা can never merge. Next waqt gold with dark
        // text; passed waqts dark glass with a green tick; later
        // waqts dark glass, white name, gold time. The dark glass
        // keeps white/gold text readable on every sky, bright
        // phases included. (After এশা the next point wraps to
        // tomorrow's ফজর, so the ফজর card is gold and the other
        // four keep their ticks; when সূর্যোদয় is next, ফজর is
        // ticked and no card is gold.)
        float cardW = (TL_W - 2f * CARD_MARGIN - 4f * CARD_GAP) / 5f;
        Paint cardFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardFill.setStyle(Paint.Style.FILL);
        Paint cardStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardStroke.setStyle(Paint.Style.STROKE);
        Paint nameText = new Paint(Paint.ANTI_ALIAS_FLAG);
        nameText.setTextAlign(Paint.Align.CENTER);
        nameText.setTypeface(Typeface.DEFAULT_BOLD);
        Paint timeText = new Paint(Paint.ANTI_ALIAS_FLAG);
        timeText.setTextAlign(Paint.Align.CENTER);
        timeText.setTypeface(Typeface.DEFAULT_BOLD);
        Paint tickFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        tickFill.setStyle(Paint.Style.FILL);
        tickFill.setColor(Color.rgb(46, 160, 110));
        Paint tickMark = new Paint(Paint.ANTI_ALIAS_FLAG);
        tickMark.setStyle(Paint.Style.STROKE);
        tickMark.setColor(Color.WHITE);
        tickMark.setStrokeWidth(5f);
        tickMark.setStrokeCap(Paint.Cap.ROUND);
        tickMark.setStrokeJoin(Paint.Join.ROUND);

        int cardDarkText = Color.rgb(62, 34, 8);
        int cardSoft = Color.rgb(242, 231, 238);
        int cardGold = Color.rgb(240, 199, 94);
        for (int p = 0; p < waqtIdx.length; p++) {
            float x = CARD_MARGIN + p * (cardW + CARD_GAP);
            RectF card = new RectF(x, CARD_TOP, x + cardW, CARD_TOP + CARD_H);
            boolean isNext = waqtIdx[p] == next;
            boolean isDone = !isNext && waqtTimes[p] <= nowAbs;
            if (isNext) {
                cardFill.setColor(Color.argb(242, 240, 199, 94));
                cardStroke.setColor(Color.rgb(255, 244, 205));
                cardStroke.setStrokeWidth(4f);
            } else {
                cardFill.setColor(darkText
                        ? Color.argb(178, 18, 32, 64)
                        : Color.argb(168, 22, 12, 36));
                cardStroke.setColor(darkText
                        ? Color.argb(90, 16, 34, 70)
                        : Color.argb(105, 255, 255, 255));
                cardStroke.setStrokeWidth(3f);
            }
            canvas.drawRoundRect(card, 24f, 24f, cardFill);
            canvas.drawRoundRect(card, 24f, 24f, cardStroke);

            String name = PrayerWidgetProvider.prayerName(waqtIdx[p], now);
            nameText.setColor(isNext ? cardDarkText
                    : isDone ? cardSoft : Color.WHITE);
            fitTextSize(nameText, name, 48f, cardW - 40f);
            canvas.drawText(name, x + cardW / 2f, CARD_TOP + 68f, nameText);

            String time = shortTime(waqtTimes[p]);
            timeText.setColor(isNext ? cardDarkText
                    : isDone ? cardSoft : cardGold);
            fitTextSize(timeText, time, 50f, cardW - 28f);
            canvas.drawText(time, x + cardW / 2f, CARD_TOP + 124f, timeText);

            if (isDone) {
                float cx = x + cardW - 27f;
                float cy = CARD_TOP + 27f;
                canvas.drawCircle(cx, cy, 17f, tickFill);
                Path check = new Path();
                check.moveTo(cx - 8f, cy + 0f);
                check.lineTo(cx - 2f, cy + 6f);
                check.lineTo(cx + 8f, cy - 6f);
                canvas.drawPath(check, tickMark);
            }
        }

        return bitmap;
    }

    /** Sets the paint's text size to `size`, shrinking it if the
     *  text would exceed `maxWidth` — a card label must never
     *  spill into its neighbour, whatever font the phone uses. */
    private static void fitTextSize(Paint paint, String text, float size, float maxWidth) {
        paint.setTextSize(size);
        float width = paint.measureText(text);
        if (width > maxWidth && width > 0) {
            paint.setTextSize(size * maxWidth / width);
        }
    }
}
