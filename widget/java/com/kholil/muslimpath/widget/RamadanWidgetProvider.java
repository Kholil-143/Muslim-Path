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
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.widget.RemoteViews;

import com.kholil.muslimpath.R;

import java.util.Calendar;
import java.util.Random;
import java.util.TimeZone;

/**
 * Sixth widget design (1.0.0) — "Ramadan special", built to
 * Khalilur's approved 2026-12-13 sample (widget6 v4): a 4x2 widget
 * with a deep purple-blue to teal-green night sky, a gold mihrab
 * arch, crescent + hanging lanterns, "রমজান মোবারক" with the
 * Ramadan day count, big সাহরির শেষ সময় / ইফতারের সময় cards,
 * a live countdown with a fasting-progress bar, and the five waqt
 * cards along the bottom (next waqt gold, passed waqts
 * green-ticked).
 *
 * SEASONAL: the manifest ships this component android:enabled=
 * "false", so it does not appear in the widget picker outside
 * Ramadan. {@link RamadanWidgetGate} enables it at the Maghrib
 * that begins Ramadan and disables it again at the Maghrib that
 * ends Ramadan (Bangladesh Hijri reckoning — Umm al-Qura minus
 * one day — with the Maghrib rollover rule, exactly as
 * {@link PrayerWidgetProvider#hijriDisplay}). When it is disabled
 * the launcher removes any placed instance; next Ramadan it is
 * enabled again and can be re-added from the picker.
 *
 * The whole design is ONE provider-drawn bitmap (like the
 * Twilight widget's scene, but carrying its text too), drawn in
 * the approved sample's 1560x760 coordinate space on a 0.75-scale
 * canvas, so the geometry matches the sample at any widget size.
 * All text uses the phone's default bold typeface — on Android
 * the Bengali face is Noto Sans Bengali, whose ১ is straight
 * (Khalilur rejected Hind Siliguri's bent-looking ১ on
 * 2026-12-13; the sample script likewise used Noto Sans Bengali
 * for its date line). Hind Siliguri is not used anywhere here.
 *
 * Data matches the other widgets: same shared district
 * preference, same PrayerTimes computation, সাহরির শেষ সময় =
 * Fajr − 10 minutes and ইফতার = Maghrib (the app's convention,
 * as in PrayerWidgetProvider's Ramadan row), prayer names via
 * PrayerWidgetProvider.prayerName (জুম'আ on Fridays), and the
 * same per-minute refresh chain pattern (own tick action and
 * request code), so the countdown stays live. No configure
 * activity: it places immediately with the shared district;
 * tapping the clock/district side reopens the district picker,
 * tapping the rest opens the app.
 *
 * States:
 *   fasting (সাহরি শেষ → ইফতার): countdown to iftar, progress =
 *     elapsed fraction of the fast, iftar card gold.
 *   night (ইফতার → সাহরি শেষ, including after midnight):
 *     countdown to sehri end, progress = elapsed fraction of the
 *     night since iftar, sehri card gold, and the big cards show
 *     the coming sehri / iftar (tomorrow's after Maghrib,
 *     today's after midnight).
 */
public class RamadanWidgetProvider extends AppWidgetProvider {

    private static final String ACTION_TICK =
            "com.kholil.muslimpath.widget.ACTION_MINUTE_TICK_RAMADAN";
    private static final int TICK_REQUEST_CODE = 4247;

    private static final int GOLD = Color.rgb(240, 199, 94);
    private static final int SOFT = Color.rgb(226, 230, 250);
    private static final int FAINT = Color.rgb(176, 184, 222);
    private static final int CARD_DARK_TEXT = Color.rgb(58, 36, 6);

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
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_TICK.equals(intent.getAction())) {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(
                    new ComponentName(context, RamadanWidgetProvider.class));
            onUpdate(context, manager, ids);
        }
    }

    private static PendingIntent minuteTickIntent(Context context) {
        Intent intent = new Intent(context, RamadanWidgetProvider.class);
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

    static void cancelMinuteTick(Context context) {
        AlarmManager alarmManager =
                (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager != null) {
            alarmManager.cancel(minuteTickIntent(context));
        }
    }

    /** Refresh every placed Ramadan widget (district change / re-enable). */
    public static void refreshAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(
                new ComponentName(context, RamadanWidgetProvider.class));
        for (int id : ids) {
            updateWidget(context, manager, id);
        }
    }

    // ------------------------------------------------------------------
    // Hijri with the Maghrib rollover (shared with RamadanWidgetGate)
    // ------------------------------------------------------------------

    /**
     * Effective Hijri {day, monthIndex, year} right now: Bangladesh
     * reckoning (Umm al-Qura − 1, via PrayerWidgetProvider.hijriParts)
     * and the Maghrib rollover — from today's Maghrib the Hijri day
     * is already tomorrow's civil Hijri date. Ramadan is monthIndex
     * 8, and its day count is the effective day. Null when the
     * platform has no Umm al-Qura calendar (API &lt; 24).
     */
    static int[] effectiveHijri(Calendar now, double maghribHours) {
        double nowHours = now.get(Calendar.HOUR_OF_DAY)
                + now.get(Calendar.MINUTE) / 60.0
                + now.get(Calendar.SECOND) / 3600.0;
        if (!Double.isNaN(maghribHours) && nowHours >= maghribHours) {
            Calendar tomorrow = (Calendar) now.clone();
            tomorrow.add(Calendar.DAY_OF_MONTH, 1);
            return PrayerWidgetProvider.hijriParts(tomorrow);
        }
        return PrayerWidgetProvider.hijriParts(now);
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

        PrayerTimes.Result today = PrayerTimes.compute(
                now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1,
                now.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);
        Calendar tomorrowCal = (Calendar) now.clone();
        tomorrowCal.add(Calendar.DAY_OF_MONTH, 1);
        PrayerTimes.Result tomorrow = PrayerTimes.compute(
                tomorrowCal.get(Calendar.YEAR), tomorrowCal.get(Calendar.MONTH) + 1,
                tomorrowCal.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);
        Calendar yesterdayCal = (Calendar) now.clone();
        yesterdayCal.add(Calendar.DAY_OF_MONTH, -1);
        PrayerTimes.Result yesterday = PrayerTimes.compute(
                yesterdayCal.get(Calendar.YEAR), yesterdayCal.get(Calendar.MONTH) + 1,
                yesterdayCal.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);

        double nowAbs = now.get(Calendar.HOUR_OF_DAY)
                + now.get(Calendar.MINUTE) / 60.0
                + now.get(Calendar.SECOND) / 3600.0;

        // Seasonal self-check: if Ramadan has ended (the gate alarm
        // normally disables us at that Maghrib, but never rely on a
        // single path), disable the component and stop. The
        // launcher then removes the placed widget.
        int[] hijri = effectiveHijri(now, today.maghrib);
        if (hijri != null && hijri[1] != 8) {
            RamadanWidgetGate.applyDesiredState(context, false);
            return;
        }

        RamadanState state = computeState(nowAbs, today, tomorrow, yesterday);

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_ramadan);
        views.setImageViewBitmap(R.id.iv_widget_w6,
                drawWidgetBitmap(context, now, nowAbs, today, district, hijri, state));

        // Tapping the clock/district side reopens the district picker.
        Intent configIntent = new Intent(context, WidgetConfigActivity.class);
        configIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        configIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent configPending = PendingIntent.getActivity(context, appWidgetId + 6000,
                configIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.zone_config_w6, configPending);

        // Tapping the rest of the widget opens the app.
        Intent launch = context.getPackageManager()
                .getLaunchIntentForPackage(context.getPackageName());
        if (launch != null) {
            PendingIntent launchPending = PendingIntent.getActivity(context, 6, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.zone_launch_w6, launchPending);
        }

        manager.updateAppWidget(appWidgetId, views);
    }

    // ------------------------------------------------------------------
    // Fasting / night state
    // ------------------------------------------------------------------

    static final class RamadanState {
        boolean fasting;
        double sehriEnd;      // clock hours of the card shown
        double iftar;         // clock hours of the card shown
        double countdownHours;
        double progress;      // 0..1
        String countdownLabel;
        String progressLabel;
        String barLeftLabel;
        String barRightLabel;
    }

    /**
     * সাহরির শেষ সময় = Fajr − 10 min, ইফতার = Maghrib (the app's
     * convention). Absolute-hours timeline: today 00:00 = 0.
     */
    static RamadanState computeState(double nowAbs, PrayerTimes.Result today,
                                     PrayerTimes.Result tomorrow,
                                     PrayerTimes.Result yesterday) {
        double sehriToday = today.fajr - 10.0 / 60.0;
        double iftarToday = today.maghrib;
        RamadanState s = new RamadanState();
        if (nowAbs >= sehriToday && nowAbs < iftarToday) {
            // Fasting: sehri end → iftar today.
            s.fasting = true;
            s.sehriEnd = sehriToday;
            s.iftar = iftarToday;
            s.countdownHours = iftarToday - nowAbs;
            s.progress = fraction(nowAbs, sehriToday, iftarToday);
            s.countdownLabel = "ইফতারের বাকি " + countdownText(s.countdownHours);
            s.progressLabel = "রোজা " + percent(s.progress) + "% পূর্ণ";
            s.barLeftLabel = "সাহরি শেষ " + shortTime(sehriToday);
            s.barRightLabel = "ইফতার " + shortTime(iftarToday);
        } else if (nowAbs >= iftarToday) {
            // Night after iftar: next sehri / iftar are tomorrow's.
            double sehriAbs = tomorrow.fajr - 10.0 / 60.0 + 24.0;
            s.fasting = false;
            s.sehriEnd = tomorrow.fajr - 10.0 / 60.0;
            s.iftar = tomorrow.maghrib;
            s.countdownHours = sehriAbs - nowAbs;
            s.progress = fraction(nowAbs, iftarToday, sehriAbs);
            s.countdownLabel = "সাহরি শেষ হতে বাকি " + countdownText(s.countdownHours);
            s.progressLabel = "রাত " + percent(s.progress) + "% পার";
            s.barLeftLabel = "ইফতার " + shortTime(iftarToday);
            s.barRightLabel = "সাহরি শেষ " + shortTime(s.sehriEnd);
        } else {
            // Night after midnight, before sehri end: today's sehri /
            // iftar are coming; the night began at yesterday's iftar.
            s.fasting = false;
            s.sehriEnd = sehriToday;
            s.iftar = iftarToday;
            s.countdownHours = sehriToday - nowAbs;
            s.progress = fraction(nowAbs, yesterday.maghrib - 24.0, sehriToday);
            s.countdownLabel = "সাহরি শেষ হতে বাকি " + countdownText(s.countdownHours);
            s.progressLabel = "রাত " + percent(s.progress) + "% পার";
            s.barLeftLabel = "ইফতার " + shortTime(yesterday.maghrib);
            s.barRightLabel = "সাহরি শেষ " + shortTime(sehriToday);
        }
        return s;
    }

    private static double fraction(double now, double start, double end) {
        if (Double.isNaN(now) || Double.isNaN(start) || Double.isNaN(end) || end <= start) {
            return 0.0;
        }
        double f = (now - start) / (end - start);
        return f < 0.0 ? 0.0 : Math.min(f, 1.0);
    }

    /** Floor percent, matching the approved sample (86.7% → ৮৬%). */
    private static String percent(double progress) {
        int p = (int) Math.floor(progress * 100.0);
        if (p < 0) {
            p = 0;
        }
        if (p > 100) {
            p = 100;
        }
        return BengaliDate.bnNum(p);
    }

    /** "৫:০৮"-style 12-hour time with Bengali digits, no AM/PM. */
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

    /** Countdown "১:৪৪:০০" (H:MM:SS, Bengali digits). */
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

    /** Day-part word for the clock line, bounded by the waqts
     *  (sunset = Maghrib − 3 min, the other widgets' convention). */
    private static String dayPart(double nowAbs, PrayerTimes.Result t) {
        if (nowAbs >= t.isha || nowAbs < t.fajr) {
            return "রাত";
        }
        if (nowAbs < t.sunrise) {
            return "ভোর";
        }
        if (nowAbs < t.dhuhr) {
            return "সকাল";
        }
        if (nowAbs < t.asr) {
            return "দুপুর";
        }
        if (nowAbs < t.maghrib - 3.0 / 60.0) {
            return "বিকেল";
        }
        return "সন্ধ্যা";
    }

    // ------------------------------------------------------------------
    // The bitmap — the approved sample's 1560x760 space, drawn on a
    // 0.75-scale canvas (1170x570, like the Twilight scene).
    // ------------------------------------------------------------------

    private static final float W = 1560f;
    private static final float H = 760f;
    private static final float SCALE = 0.75f;

    private static Bitmap drawWidgetBitmap(Context context, Calendar now, double nowAbs,
                                           PrayerTimes.Result today, String district,
                                           int[] hijri, RamadanState state) {
        Bitmap bitmap = Bitmap.createBitmap(
                Math.round(W * SCALE), Math.round(H * SCALE), Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        canvas.scale(SCALE, SCALE);

        // Sky: deep purple-blue → teal-green (sample stops).
        Paint sky = new Paint();
        sky.setShader(new LinearGradient(0, 0, 0, H,
                new int[]{Color.rgb(16, 14, 54), Color.rgb(34, 24, 84),
                        Color.rgb(12, 66, 78), Color.rgb(14, 98, 74)},
                new float[]{0f, 0.38f, 0.70f, 1f}, Shader.TileMode.CLAMP));
        canvas.drawRect(0, 0, W, H, sky);

        // Stars, strongest near the top. Seeded so the sky does not
        // reshuffle at every minute tick.
        Random rand = new Random(21);
        Paint star = new Paint(Paint.ANTI_ALIAS_FLAG);
        star.setStyle(Paint.Style.FILL);
        for (int i = 0; i < 150; i++) {
            float x = rand.nextFloat() * W;
            float y = rand.nextFloat() * H * 0.62f;
            float r = 1f + rand.nextFloat() * 1.8f;
            double a = 90.0 * (1.0 - y / (H * 0.75)) * (0.4 + 0.6 * rand.nextFloat());
            star.setColor(Color.argb((int) Math.max(0, Math.min(255, a)), 255, 246, 214));
            canvas.drawCircle(x, y, r, star);
        }

        // Crescent, top right, with its warm glow. Two overlapping
        // circles with the EVEN_ODD rule, so the cut-out shows the
        // sky itself.
        float cx = 1378f, cy = 150f;
        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        glow.setShader(new RadialGradient(cx, cy, 170f,
                Color.argb(70, 255, 214, 120), Color.argb(0, 255, 214, 120),
                Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, 170f, glow);
        Path crescent = new Path();
        crescent.setFillType(Path.FillType.EVEN_ODD);
        crescent.addCircle(cx, cy, 70f, Path.Direction.CW);
        crescent.addCircle(cx + 40f, cy - 20f, 70f, Path.Direction.CW);
        Paint crescentPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        crescentPaint.setStyle(Paint.Style.FILL);
        crescentPaint.setColor(Color.rgb(246, 208, 110));
        canvas.drawPath(crescent, crescentPaint);

        // Sparkle star beside the crescent.
        float sx = 1462f, sy = 102f;
        Path sparkle = new Path();
        sparkle.moveTo(sx, sy - 16f);
        sparkle.lineTo(sx + 4f, sy - 4f);
        sparkle.lineTo(sx + 16f, sy);
        sparkle.lineTo(sx + 4f, sy + 4f);
        sparkle.lineTo(sx, sy + 16f);
        sparkle.lineTo(sx - 4f, sy + 4f);
        sparkle.lineTo(sx - 16f, sy);
        sparkle.lineTo(sx - 4f, sy - 4f);
        sparkle.close();
        Paint goldFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        goldFill.setStyle(Paint.Style.FILL);
        goldFill.setColor(GOLD);
        canvas.drawPath(sparkle, goldFill);

        // Double gold hairline frame.
        Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG);
        frame.setStyle(Paint.Style.STROKE);
        frame.setColor(Color.argb(140, 240, 199, 94));
        frame.setStrokeWidth(3f);
        canvas.drawRoundRect(new RectF(3f, 3f, W - 3f, H - 3f), 64f, 64f, frame);
        frame.setColor(Color.argb(50, 240, 199, 94));
        frame.setStrokeWidth(2f);
        canvas.drawRoundRect(new RectF(13f, 13f, W - 13f, H - 13f), 56f, 56f, frame);

        // Ornamental mihrab arch + subtle dot pattern.
        Paint arch = new Paint(Paint.ANTI_ALIAS_FLAG);
        arch.setStyle(Paint.Style.STROKE);
        arch.setColor(Color.argb(64, 240, 199, 94));
        arch.setStrokeWidth(3f);
        canvas.drawArc(new RectF(462f, 158f, 1370f, 560f), 180f, 180f, false, arch);
        canvas.drawLine(462f, 359f, 462f, 470f, arch);
        canvas.drawLine(1370f, 359f, 1370f, 470f, arch);
        Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(Color.argb(16, 255, 232, 180));
        for (int gx = 70; gx < W - 60; gx += 86) {
            for (int gy = 60; gy < 560; gy += 86) {
                if ((gx / 86 + gy / 86) % 2 == 0) {
                    canvas.drawCircle(gx, gy, 3f, dot);
                }
            }
        }

        // Hanging lanterns.
        drawLantern(canvas, 1185f, 54f, 1.0f);
        drawLantern(canvas, 1288f, 26f, 0.78f);

        // Header: app logo (the real launcher icon, circle-clipped),
        // brand, then রমজান মোবারক + the Ramadan day count.
        drawLogo(context, canvas);
        drawTextTop(canvas, "Muslim Path", 150f, 46f,
                textPaint(43f, Color.WHITE, true, Paint.Align.LEFT));
        drawTextTop(canvas, "রমজান স্পেশাল উইজেট", 152f, 99f,
                textPaint(27f, FAINT, false, Paint.Align.LEFT));
        drawTextTop(canvas, "রমজান মোবারক", 560f, 52f,
                textPaint(54f, GOLD, true, Paint.Align.LEFT));
        String dateLine = hijri != null
                ? BengaliDate.bnNum(hijri[0]) + " "
                        + PrayerWidgetProvider.HIJRI_MONTHS[hijri[1]] + " "
                        + BengaliDate.bnNum(hijri[2]) + " হিজরি"
                : BengaliDate.formatBengaliDate(now);
        drawTextTop(canvas, dateLine, 562f, 118f,
                textPaint(31f, SOFT, false, Paint.Align.LEFT));

        // Live clock + day-part / district.
        drawTextTop(canvas, shortTime(nowAbs), 52f, 196f,
                textPaint(100f, Color.WHITE, true, Paint.Align.LEFT));
        String partLine = dayPart(nowAbs, today) + " • " + district;
        Paint partPaint = textPaint(28f, SOFT, false, Paint.Align.LEFT);
        fitTextSize(partPaint, partLine, 28f, 410f);
        drawTextTop(canvas, partLine, 56f, 308f, partPaint);

        // Big sehri / iftar cards: the coming event's card is gold
        // (iftar while fasting, sehri at night — the sample shows
        // the fasting state).
        drawBigCard(canvas, 500f, "সাহরির শেষ সময়", shortTime(state.sehriEnd),
                "ভোর", !state.fasting);
        drawBigCard(canvas, 932f, "ইফতারের সময়", shortTime(state.iftar),
                "সন্ধ্যা", state.fasting);

        // Countdown + progress.
        Paint countdownPaint = textPaint(40f, Color.WHITE, true, Paint.Align.LEFT);
        fitTextSize(countdownPaint, state.countdownLabel, 40f, 660f);
        drawTextTop(canvas, state.countdownLabel, 500f, 424f, countdownPaint);
        drawTextTop(canvas, state.progressLabel, 1332f, 424f,
                textPaint(30f, SOFT, false, Paint.Align.RIGHT));

        float bx0 = 500f, bx1 = 1332f, by = 486f;
        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        bar.setStyle(Paint.Style.FILL);
        bar.setColor(Color.argb(55, 255, 255, 255));
        canvas.drawRoundRect(new RectF(bx0, by, bx1, by + 26f), 13f, 13f, bar);
        float fillEnd = bx0 + (bx1 - bx0) * (float) state.progress;
        if (fillEnd > bx0 + 4f) {
            bar.setColor(Color.argb(255, 240, 199, 94));
            canvas.drawRoundRect(new RectF(bx0, by, Math.max(fillEnd, bx0 + 26f), by + 26f),
                    13f, 13f, bar);
        }
        Paint knob = new Paint(Paint.ANTI_ALIAS_FLAG);
        knob.setStyle(Paint.Style.FILL);
        knob.setColor(Color.rgb(255, 224, 150));
        canvas.drawCircle(fillEnd, by + 13f, 17f, knob);
        knob.setStyle(Paint.Style.STROKE);
        knob.setColor(Color.rgb(255, 244, 205));
        knob.setStrokeWidth(4f);
        canvas.drawCircle(fillEnd, by + 13f, 17f, knob);

        drawTextTop(canvas, state.barLeftLabel, bx0, 522f,
                textPaint(25f, FAINT, false, Paint.Align.LEFT));
        drawTextTop(canvas, state.barRightLabel, bx1, 522f,
                textPaint(25f, FAINT, false, Paint.Align.RIGHT));

        // Mosque silhouette behind the bottom row.
        Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
        ink.setStyle(Paint.Style.FILL);
        ink.setColor(Color.argb(165, 3, 20, 17));
        canvas.drawRect(0, H - 30f, W, H, ink);
        drawDome(canvas, ink, W / 2f, 300f, 92f);
        drawDome(canvas, ink, W / 2f - 265f, 170f, 62f);
        drawDome(canvas, ink, W / 2f + 265f, 170f, 62f);
        for (float mx : new float[]{92f, W - 92f}) {
            canvas.drawRect(mx - 11f, H - 238f, mx + 11f, H, ink);
            Path cap = new Path();
            cap.moveTo(mx - 14f, H - 238f);
            cap.lineTo(mx + 14f, H - 238f);
            cap.lineTo(mx, H - 288f);
            cap.close();
            canvas.drawPath(cap, ink);
        }

        // Five waqt cards: next gold, passed green-ticked.
        int[] waqtIdx = {0, 2, 3, 4, 5};
        double[] waqtTimes = {today.fajr, today.dhuhr, today.asr, today.maghrib, today.isha};
        int next = 0; // after Isha the next is tomorrow's Fajr
        for (int p = 0; p < waqtTimes.length; p++) {
            if (waqtTimes[p] > nowAbs) {
                next = p;
                break;
            }
        }
        float margin = 46f, gap = 16f, top = 586f, cardH = 122f;
        float cardW = (W - 2f * margin - 4f * gap) / 5f;
        Paint cardFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardFill.setStyle(Paint.Style.FILL);
        Paint cardStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardStroke.setStyle(Paint.Style.STROKE);
        for (int p = 0; p < waqtIdx.length; p++) {
            float x = margin + p * (cardW + gap);
            RectF card = new RectF(x, top, x + cardW, top + cardH);
            boolean isNext = p == next;
            boolean isDone = !isNext && waqtTimes[p] <= nowAbs;
            if (isNext) {
                cardFill.setColor(Color.argb(245, 240, 199, 94));
                cardStroke.setColor(Color.rgb(255, 244, 205));
                cardStroke.setStrokeWidth(4f);
            } else {
                cardFill.setColor(Color.argb(175, 18, 16, 52));
                cardStroke.setColor(Color.argb(95, 255, 255, 255));
                cardStroke.setStrokeWidth(3f);
            }
            canvas.drawRoundRect(card, 28f, 28f, cardFill);
            canvas.drawRoundRect(card, 28f, 28f, cardStroke);

            String name = PrayerWidgetProvider.prayerName(waqtIdx[p], now);
            Paint namePaint = textPaint(39f,
                    isNext ? CARD_DARK_TEXT : isDone ? SOFT : Color.WHITE,
                    true, Paint.Align.CENTER);
            fitTextSize(namePaint, name, 39f, cardW - 40f);
            drawTextTop(canvas, name, x + cardW / 2f, top + 16f, namePaint);

            String time = shortTime(waqtTimes[p]);
            Paint timePaint = textPaint(41f,
                    isNext ? CARD_DARK_TEXT : isDone ? SOFT : GOLD,
                    true, Paint.Align.CENTER);
            fitTextSize(timePaint, time, 41f, cardW - 28f);
            drawTextTop(canvas, time, x + cardW / 2f, top + 66f, timePaint);

            if (isDone) {
                float tickCx = x + cardW - 30f;
                float tickCy = top + 28f;
                Paint tickFill = new Paint(Paint.ANTI_ALIAS_FLAG);
                tickFill.setStyle(Paint.Style.FILL);
                tickFill.setColor(Color.rgb(46, 180, 118));
                canvas.drawCircle(tickCx, tickCy, 14f, tickFill);
                Paint tickMark = new Paint(Paint.ANTI_ALIAS_FLAG);
                tickMark.setStyle(Paint.Style.STROKE);
                tickMark.setColor(Color.WHITE);
                tickMark.setStrokeWidth(5f);
                tickMark.setStrokeCap(Paint.Cap.ROUND);
                tickMark.setStrokeJoin(Paint.Join.ROUND);
                Path check = new Path();
                check.moveTo(tickCx - 7f, tickCy);
                check.lineTo(tickCx - 1f, tickCy + 7f);
                check.lineTo(tickCx + 7f, tickCy - 7f);
                canvas.drawPath(check, tickMark);
            }
        }

        return bitmap;
    }

    private static void drawBigCard(Canvas canvas, float x, String title, String time,
                                    String sub, boolean highlight) {
        float y = 196f, w = 400f, h = 196f;
        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setStyle(Paint.Style.FILL);
        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        int titleColor, timeColor, subColor;
        if (highlight) {
            fill.setColor(Color.argb(245, 240, 199, 94));
            stroke.setColor(Color.rgb(255, 244, 205));
            stroke.setStrokeWidth(4f);
            titleColor = Color.rgb(92, 60, 14);
            timeColor = CARD_DARK_TEXT;
            subColor = Color.rgb(92, 60, 14);
        } else {
            fill.setColor(Color.argb(175, 18, 16, 52));
            stroke.setColor(Color.argb(150, 240, 199, 94));
            stroke.setStrokeWidth(3f);
            titleColor = GOLD;
            timeColor = Color.WHITE;
            subColor = FAINT;
        }
        RectF card = new RectF(x, y, x + w, y + h);
        canvas.drawRoundRect(card, 34f, 34f, fill);
        canvas.drawRoundRect(card, 34f, 34f, stroke);
        drawTextTop(canvas, title, x + w / 2f, y + 24f,
                textPaint(38f, titleColor, true, Paint.Align.CENTER));
        drawTextTop(canvas, time, x + w / 2f, y + 74f,
                textPaint(76f, timeColor, true, Paint.Align.CENTER));
        drawTextTop(canvas, sub, x + w / 2f, y + 158f,
                textPaint(27f, subColor, false, Paint.Align.CENTER));
    }

    /** Hanging lantern: string, trapezoid cap, glowing body, drop. */
    private static void drawLantern(Canvas canvas, float x, float top, float scale) {
        float w = 54f * scale, h = 86f * scale;
        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        glow.setShader(new RadialGradient(x, top + 75f * scale, 75f * scale,
                Color.argb(55, 255, 190, 90), Color.argb(0, 255, 190, 90),
                Shader.TileMode.CLAMP));
        canvas.drawCircle(x, top + 75f * scale, 75f * scale, glow);

        Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        line.setStyle(Paint.Style.STROKE);
        line.setColor(Color.argb(160, 240, 199, 94));
        line.setStrokeWidth(3f);
        canvas.drawLine(x, 0, x, top, line);

        Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        outline.setStyle(Paint.Style.STROKE);
        outline.setColor(GOLD);
        outline.setStrokeWidth(4f * scale);
        outline.setStrokeJoin(Paint.Join.ROUND);

        Path cap = new Path();
        cap.moveTo(x - w * 0.32f, top);
        cap.lineTo(x + w * 0.32f, top);
        cap.lineTo(x + w * 0.5f, top + h * 0.22f);
        cap.lineTo(x - w * 0.5f, top + h * 0.22f);
        cap.close();
        canvas.drawPath(cap, outline);

        Paint body = new Paint(Paint.ANTI_ALIAS_FLAG);
        body.setStyle(Paint.Style.FILL);
        body.setColor(Color.argb(70, 255, 176, 72));
        RectF bodyRect = new RectF(x - w * 0.5f, top + h * 0.22f, x + w * 0.5f, top + h * 0.82f);
        canvas.drawRoundRect(bodyRect, 14f * scale, 14f * scale, body);
        canvas.drawRoundRect(bodyRect, 14f * scale, 14f * scale, outline);

        Paint flame = new Paint(Paint.ANTI_ALIAS_FLAG);
        flame.setStyle(Paint.Style.FILL);
        flame.setColor(Color.argb(235, 255, 214, 120));
        canvas.drawOval(new RectF(x - 11f * scale, top + h * 0.40f,
                x + 11f * scale, top + h * 0.66f), flame);

        Path base = new Path();
        base.moveTo(x - w * 0.5f, top + h * 0.82f);
        base.lineTo(x + w * 0.5f, top + h * 0.82f);
        base.lineTo(x + w * 0.28f, top + h);
        base.lineTo(x - w * 0.28f, top + h);
        base.close();
        canvas.drawPath(base, outline);

        canvas.drawLine(x, top + h, x, top + h + 16f * scale, line);
        Paint drop = new Paint(Paint.ANTI_ALIAS_FLAG);
        drop.setStyle(Paint.Style.FILL);
        drop.setColor(GOLD);
        canvas.drawCircle(x, top + h + 19f * scale, 5f * scale, drop);
    }

    /** The real app logo, circle-clipped into the sample's 88px box. */
    private static void drawLogo(Context context, Canvas canvas) {
        try {
            Drawable icon = context.getPackageManager()
                    .getApplicationIcon(context.getPackageName());
            canvas.save();
            Path clip = new Path();
            clip.addCircle(90f, 80f, 44f, Path.Direction.CW);
            canvas.clipPath(clip);
            icon.setBounds(46, 36, 134, 124);
            icon.draw(canvas);
            canvas.restore();
        } catch (Exception e) {
            // No logo available: a plain gold-ringed disc keeps the
            // header geometry intact.
            Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
            disc.setStyle(Paint.Style.FILL);
            disc.setColor(Color.rgb(58, 26, 110));
            canvas.drawCircle(90f, 80f, 44f, disc);
        }
        Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(Color.argb(160, 240, 199, 94));
        ring.setStrokeWidth(2f);
        canvas.drawCircle(90f, 80f, 44f, ring);
    }

    /** One silhouette dome: a filled half-ellipse on the ground band. */
    private static void drawDome(Canvas canvas, Paint ink, float cx, float width, float height) {
        float groundY = H - 30f;
        canvas.drawArc(new RectF(cx - width / 2f, groundY - height,
                        cx + width / 2f, groundY + height),
                180f, 180f, true, ink);
    }

    // ------------------------------------------------------------------
    // Text helpers — the sample positions text by its top edge, so
    // convert top → baseline with the paint's own ascent.
    // ------------------------------------------------------------------

    private static Paint textPaint(float size, int color, boolean bold, Paint.Align align) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextSize(size);
        paint.setColor(color);
        paint.setTextAlign(align);
        paint.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        return paint;
    }

    private static void drawTextTop(Canvas canvas, String text, float x, float top, Paint paint) {
        float baseline = top - paint.getFontMetrics().ascent;
        canvas.drawText(text, x, baseline, paint);
    }

    /** Shrink the text size if the text would exceed maxWidth, so a
     *  long district name or countdown never spills into its
     *  neighbour, whatever font the phone uses. */
    private static void fitTextSize(Paint paint, String text, float size, float maxWidth) {
        paint.setTextSize(size);
        float width = paint.measureText(text);
        if (width > maxWidth && width > 0) {
            paint.setTextSize(size * maxWidth / width);
        }
    }
}
