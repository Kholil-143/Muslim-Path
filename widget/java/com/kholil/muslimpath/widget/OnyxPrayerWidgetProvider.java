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
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.widget.RemoteViews;

import com.kholil.muslimpath.R;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Fourth widget design (v5.1) — "Onyx", built to Khalilur's approved
 * widget4-onyx sample (final layout locked 2026-12-08): a
 * charcoal-black gradient canvas with a gold hairline border carries
 * a header (brand left; Hijri + Bengali dates right), a middle row —
 * countdown RING on the left, the next-waqt hero in the middle, a
 * gold crescent with the সূর্যোদয় / সূর্যাস্ত pills under it on the
 * right — and a bottom row of FIVE waqt cells (ফজর, যোহর, আসর,
 * মাগরিব, এশা) whose next-waqt cell turns gold.
 *
 * The ring and the crescent cannot be built from RemoteViews layouts,
 * so the provider draws them as bitmaps on a Canvas at update time
 * and sets them into ImageViews (setImageViewBitmap). The ring's gold
 * arc shows the elapsed fraction between the previous and the next
 * waqt, with the waqt's name + "বাকি" label and the H:MM:SS countdown
 * centred inside it.
 *
 * Data and behaviour match the other widgets — same shared district
 * preference (PrayerWidgetProvider.PREFS_NAME), same PrayerTimes
 * computation, Hijri date with the Maghrib rollover rule
 * (PrayerWidgetProvider.hijriDisplay), sunset = Maghrib - 3 minutes,
 * and the same per-minute refresh chain pattern (own tick action and
 * request code). Like the compact and colourful widgets it has NO
 * configure activity, so it places immediately with the default
 * district; tapping the district or the dates opens the district
 * picker, tapping the body opens the app.
 *
 * Time format note: the approved sample shows bare "৫:১২"-style
 * times (no AM/PM) in the cells and pills, and the hero time carries
 * a Bengali day-part prefix instead ("বিকেল ৫:১২") — so this widget
 * formats with shortTime() + dayPartPrefix() rather than
 * BengaliDate.formatTime(). Digits are Bengali throughout, via
 * BengaliDate.bnDigits(), exactly like the other widgets.
 */
public class OnyxPrayerWidgetProvider extends AppWidgetProvider {

    private static final String ACTION_TICK =
            "com.kholil.muslimpath.widget.ACTION_MINUTE_TICK_ONYX";
    private static final int TICK_REQUEST_CODE = 4245;

    private static final int COL_GOLD = 0xFFE8BE54;
    private static final int COL_GOLD_DEEP = 0xFFD4A532;
    private static final int COL_GOLD_PALE = 0xFFFFF0C8;
    private static final int COL_SOFT = 0xFFEDEAE2;
    private static final int COL_FAINT = 0xFFABA69C;
    private static final int COL_CELL_LABEL = 0xFFD8D4CC;
    private static final int COL_DARK = 0xFF211D17;

    private static final String[] WEEKDAYS_W4 = {
            "রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার"};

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
                    new ComponentName(context, OnyxPrayerWidgetProvider.class));
            onUpdate(context, manager, ids);
        }
    }

    private static PendingIntent minuteTickIntent(Context context) {
        Intent intent = new Intent(context, OnyxPrayerWidgetProvider.class);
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

    /** Refresh every placed Onyx widget (district change). */
    public static void refreshAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(
                new ComponentName(context, OnyxPrayerWidgetProvider.class));
        for (int id : ids) {
            updateWidget(context, manager, id);
        }
    }

    static void updateWidget(Context context, AppWidgetManager manager, int appWidgetId) {
        // v5.2 hardening (Khalilur's order): no exception in an update
        // may ever kill the widget — a provider that throws during its
        // first update can get the widget dropped by the launcher.
        // (The actual v5.1 add-failure was the plain <View> divider in
        // widget_onyx.xml / widget_onyx_preview.xml — android.view.View
        // is not a RemoteViews-supported class, so the launcher
        // rejected the whole layout with "Couldn't add widget". The
        // layouts now use an empty LinearLayout hairline instead;
        // this guard is the belt-and-braces half of the fix.)
        try {
            updateWidgetInner(context, manager, appWidgetId);
        } catch (Exception e) {
            // Stay silent: the 30-minute system update retries.
        }
    }

    private static void updateWidgetInner(Context context, AppWidgetManager manager, int appWidgetId) {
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

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_onyx);

        // Header right: Hijri date (gold, Maghrib rollover rule), then
        // weekday + Bengali date — the approved sample's order.
        views.setTextViewText(R.id.tv_hijri_w4,
                PrayerWidgetProvider.hijriDisplay(now, times.maghrib));
        String weekday = WEEKDAYS_W4[now.get(Calendar.DAY_OF_WEEK) - 1];
        views.setTextViewText(R.id.tv_dates_w4,
                weekday + " • " + BengaliDate.formatBengaliDate(now));

        // Next waqt on an absolute-hours timeline (today 00:00 = 0),
        // so the ring fraction and the countdown stay correct across
        // midnight: before Fajr the previous point is yesterday's
        // Isha; after Isha the next point is tomorrow's Fajr.
        double[] all = {times.fajr, times.sunrise, times.dhuhr,
                times.asr, times.maghrib, times.isha};
        double nowAbs = now.get(Calendar.HOUR_OF_DAY)
                + now.get(Calendar.MINUTE) / 60.0
                + now.get(Calendar.SECOND) / 3600.0;
        int next = -1;
        double nextTime = 0, nextAbs = 0, prevAbs = 0;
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
            prevAbs = all[5];
        } else if (next == 0) { // before Fajr: yesterday's Isha
            Calendar yesterday = (Calendar) now.clone();
            yesterday.add(Calendar.DAY_OF_MONTH, -1);
            PrayerTimes.Result y = PrayerTimes.compute(
                    yesterday.get(Calendar.YEAR), yesterday.get(Calendar.MONTH) + 1,
                    yesterday.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);
            prevAbs = y.isha - 24.0;
        } else {
            prevAbs = all[next - 1];
        }
        double remain = nextAbs - nowAbs;
        double fraction = nextAbs > prevAbs
                ? (nowAbs - prevAbs) / (nextAbs - prevAbs) : 0.0;
        if (fraction < 0.0) {
            fraction = 0.0;
        }
        if (fraction > 1.0) {
            fraction = 1.0;
        }
        String nextName = PrayerWidgetProvider.prayerName(next, now);

        // Ring + crescent bitmaps.
        views.setImageViewBitmap(R.id.iv_ring_w4,
                drawRingBitmap(nextName, countdownText(remain), fraction));
        views.setImageViewBitmap(R.id.iv_crescent_w4, drawCrescentBitmap());

        // Hero: next waqt name, its time with the day-part prefix,
        // and the district below.
        views.setTextViewText(R.id.tv_next_name_w4, nextName);
        views.setTextViewText(R.id.tv_next_time_w4,
                dayPartPrefix(nextTime) + " " + shortTime(nextTime));
        views.setTextViewText(R.id.tv_district_w4, district);

        // Sun pills under the crescent (sunset = Maghrib - 3 minutes,
        // the other widgets' convention).
        views.setTextViewText(R.id.tv_sunrise_w4, sunPillText("সূর্যোদয়", times.sunrise));
        views.setTextViewText(R.id.tv_sunset_w4,
                sunPillText("সূর্যাস্ত", times.maghrib - 3.0 / 60.0));

        // Five cells: ফজর, যোহর, আসর, মাগরিব, এশা (waqt indices
        // 0, 2, 3, 4, 5). The next waqt's cell turns gold with dark
        // text and its পরবর্তী chip; every other cell resets. When
        // the next point is সূর্যোদয় (index 1) no cell highlights —
        // sunrise has no cell in this design, by Khalilur's layout.
        int[] waqtIdx = {0, 2, 3, 4, 5};
        double[] cellTimes = {times.fajr, times.dhuhr, times.asr, times.maghrib, times.isha};
        int[] cellIds = {R.id.cell_fajr_w4, R.id.cell_dhuhr_w4, R.id.cell_asr_w4,
                R.id.cell_maghrib_w4, R.id.cell_isha_w4};
        int[] lblIds = {R.id.tv_fajr_lbl_w4, R.id.tv_dhuhr_lbl_w4, R.id.tv_asr_lbl_w4,
                R.id.tv_maghrib_lbl_w4, R.id.tv_isha_lbl_w4};
        int[] timeIds = {R.id.tv_fajr_w4, R.id.tv_dhuhr_w4, R.id.tv_asr_w4,
                R.id.tv_maghrib_w4, R.id.tv_isha_w4};
        int[] chipIds = {R.id.tv_fajr_chip_w4, R.id.tv_dhuhr_chip_w4, R.id.tv_asr_chip_w4,
                R.id.tv_maghrib_chip_w4, R.id.tv_isha_chip_w4};
        for (int p = 0; p < waqtIdx.length; p++) {
            views.setTextViewText(timeIds[p], shortTime(cellTimes[p]));
            if (waqtIdx[p] == next) {
                views.setInt(cellIds[p], "setBackgroundResource",
                        R.drawable.widget_w4_cell_active);
                views.setTextColor(lblIds[p], COL_DARK);
                views.setTextColor(timeIds[p], COL_DARK);
                views.setViewVisibility(chipIds[p], View.VISIBLE);
            } else {
                views.setInt(cellIds[p], "setBackgroundResource", R.drawable.widget_w4_cell);
                views.setTextColor(lblIds[p], COL_CELL_LABEL);
                views.setTextColor(timeIds[p], Color.WHITE);
                views.setViewVisibility(chipIds[p], View.GONE);
            }
        }
        views.setTextViewText(R.id.tv_dhuhr_lbl_w4, PrayerWidgetProvider.prayerName(2, now));

        // Tapping the district or the dates reopens the district picker.
        Intent configIntent = new Intent(context, WidgetConfigActivity.class);
        configIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        configIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent configPending = PendingIntent.getActivity(context, appWidgetId + 4000,
                configIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.tv_district_w4, configPending);
        views.setOnClickPendingIntent(R.id.tv_hijri_w4, configPending);
        views.setOnClickPendingIntent(R.id.tv_dates_w4, configPending);

        // Tapping the widget body opens the app.
        Intent launch = context.getPackageManager()
                .getLaunchIntentForPackage(context.getPackageName());
        if (launch != null) {
            PendingIntent launchPending = PendingIntent.getActivity(context, 4, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.widget_root_w4, launchPending);
        }

        manager.updateAppWidget(appWidgetId, views);
    }

    /** "৫:১২"-style 12-hour time with Bengali digits, no AM/PM — the
     *  approved sample's format (the hero adds the day-part prefix). */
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

    /** Bengali day-part for a fractional-hour time: রাত / সকাল /
     *  দুপুর / বিকেল / সন্ধ্যা — the hero time's prefix. */
    static String dayPartPrefix(double hours) {
        int hh = (int) Math.floor(hours);
        hh = ((hh % 24) + 24) % 24;
        if (hh < 4) {
            return "রাত";
        }
        if (hh < 12) {
            return "সকাল";
        }
        if (hh < 15) {
            return "দুপুর";
        }
        if (hh < 18) {
            return "বিকেল";
        }
        if (hh < 20) {
            return "সন্ধ্যা";
        }
        return "রাত";
    }

    /** Countdown inside the ring: "০:৫১:৪২" (H:MM:SS, Bengali digits). */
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

    /** Ring label: the waqt name in the genitive + "বাকি", e.g.
     *  "মাগরিবের বাকি", "এশার বাকি" (names ending in া/আ take র,
     *  the rest take ের). */
    static String remainingLabel(String name) {
        if (name.endsWith("া") || name.endsWith("আ")) {
            return name + "র বাকি";
        }
        return name + "ের বাকি";
    }

    /** Pill text: gold label + white time, in one TextView. */
    private static CharSequence sunPillText(String label, double timeHours) {
        String text = label + " " + shortTime(timeHours);
        SpannableString ss = new SpannableString(text);
        ss.setSpan(new ForegroundColorSpan(COL_GOLD), 0, label.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ss.setSpan(new ForegroundColorSpan(Color.WHITE), label.length(), text.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ss;
    }

    /**
     * The countdown ring as a 320x320 bitmap: a translucent white
     * track ring, a gold progress arc (starting at the top, sweeping
     * clockwise by the elapsed fraction) with a gold dot at its head,
     * and two centred texts inside — the "‹name›র বাকি" label in
     * muted grey and the H:MM:SS countdown in big white bold.
     */
    private static Bitmap drawRingBitmap(String nextName, String countdown, double fraction) {
        final int size = 320;
        final float stroke = 34f;
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        float c = size / 2f;
        float inset = stroke / 2f + 4f;
        RectF oval = new RectF(inset, inset, size - inset, size - inset);

        Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        track.setStyle(Paint.Style.STROKE);
        track.setStrokeWidth(stroke);
        track.setColor(Color.argb(56, 255, 255, 255));
        canvas.drawArc(oval, 0, 360, false, track);

        Paint arc = new Paint(Paint.ANTI_ALIAS_FLAG);
        arc.setStyle(Paint.Style.STROKE);
        arc.setStrokeWidth(stroke);
        arc.setStrokeCap(Paint.Cap.ROUND);
        arc.setColor(COL_GOLD_DEEP);
        float sweep = (float) (fraction * 360.0);
        if (sweep > 0f) {
            canvas.drawArc(oval, -90f, sweep, false, arc);
            double ang = Math.toRadians(-90.0 + fraction * 360.0);
            float radius = (size - 2f * inset) / 2f;
            float hx = c + radius * (float) Math.cos(ang);
            float hy = c + radius * (float) Math.sin(ang);
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            dot.setStyle(Paint.Style.FILL);
            dot.setColor(COL_GOLD);
            canvas.drawCircle(hx, hy, stroke * 0.60f, dot);
            dot.setColor(COL_GOLD_PALE);
            canvas.drawCircle(hx, hy, stroke * 0.30f, dot);
        }

        Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        label.setColor(COL_FAINT);
        label.setTextSize(33f);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTypeface(Typeface.DEFAULT);
        canvas.drawText(remainingLabel(nextName), c, c - 14f, label);

        Paint count = new Paint(Paint.ANTI_ALIAS_FLAG);
        count.setColor(Color.WHITE);
        count.setTextSize(66f);
        count.setTextAlign(Paint.Align.CENTER);
        count.setTypeface(Typeface.DEFAULT_BOLD);
        canvas.drawText(countdown, c, c + 58f, count);

        return bitmap;
    }

    /**
     * The gold crescent as a 192x192 bitmap: a filled gold circle
     * with a second, offset circle erased from it (PorterDuff CLEAR
     * on the transparent bitmap), leaving a crescent whose horns
     * point right — the approved sample's shape.
     */
    private static Bitmap drawCrescentBitmap() {
        final int size = 192;
        Bitmap bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(bitmap);
        Paint gold = new Paint(Paint.ANTI_ALIAS_FLAG);
        gold.setStyle(Paint.Style.FILL);
        gold.setColor(COL_GOLD);
        canvas.drawCircle(size / 2f, size / 2f, 80f, gold);
        Paint erase = new Paint(Paint.ANTI_ALIAS_FLAG);
        erase.setStyle(Paint.Style.FILL);
        erase.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        canvas.drawCircle(size / 2f + 34f, size / 2f - 26f, 66f, erase);
        return bitmap;
    }
}
