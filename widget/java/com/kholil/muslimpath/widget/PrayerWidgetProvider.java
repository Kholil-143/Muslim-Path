package com.kholil.muslimpath.widget;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StrikethroughSpan;
import android.view.View;
import android.widget.RemoteViews;

import com.kholil.muslimpath.R;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Daily Islam home-screen widget.
 *
 * Shows a live clock (TextClock), the Gregorian + Bengali + Hijri dates,
 * the chosen district's prayer times for today, and the next prayer with the
 * remaining time (calculated at update time). (v3.2, FIX 16: the old
 * manual refresh button was removed at Khalilur's order — the widget
 * already refreshes itself every minute via the tick chain.)
 * The district is chosen in {@link WidgetConfigActivity} and stored in
 * SharedPreferences; Bhanga, Faridpur (the owner's home area) is the
 * default. Tapping the district line on the widget reopens the picker,
 * so the district can be changed at any time.
 */
public class PrayerWidgetProvider extends AppWidgetProvider {

    public static final String PREFS_NAME = "daily_islam_widget";
    public static final String KEY_DISTRICT = "district_name";
    public static final String KEY_LATITUDE = "latitude";
    public static final String KEY_LONGITUDE = "longitude";

    private static final String ACTION_TICK = "com.kholil.muslimpath.widget.ACTION_MINUTE_TICK";
    private static final int TICK_REQUEST_CODE = 4242;

    static final double DEFAULT_LATITUDE = 23.3736; // Bhanga, Faridpur
    static final double DEFAULT_LONGITUDE = 90.0272;
    static final String DEFAULT_DISTRICT = "ভাঙ্গা, ফরিদপুর";

    private static final String[] WEEKDAYS_BN = {
            "রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার"
    };

    static final String[] HIJRI_MONTHS = {
            "মুহাররম", "সফর", "রবিউল আউয়াল", "রবিউস সানি", "জমাদিউল আউয়াল", "জমাদিউস সানি",
            "রজব", "শাবান", "রমজান", "শাওয়াল", "জিলকদ", "জিলহজ"
    };

    static final String[] PRAYER_NAMES = {"ফজর", "সূর্যোদয়", "যোহর", "আসর", "মাগরিব", "এশা"};

    // ---- v1.0.0 card language, shared by widgets 1-4 ----
    // Five separate equal waqt cards in every widget: the NEXT waqt
    // is highlighted (gold, or widget #2's rotating colour) with a
    // পরবর্তী chip, waqts already passed carry a green tick, and
    // upcoming ones keep the mark space empty (invisible, so card
    // heights never jump). Sunrise is not a waqt card.
    static final int MARK_UPCOMING = 0;
    static final int MARK_PASSED = 1;
    static final int MARK_NEXT = 2;
    /** Green tick colour readable on both black and white canvases. */
    static final int COL_TICK = 0xFF22C55E;

    /** Position (0-4) of the next of the five waqts; after Isha the
     *  next waqt is tomorrow's Fajr, so position 0 highlights. */
    static int nextWaqtPos(double[] fiveTimes, double nowHours) {
        for (int i = 0; i < fiveTimes.length; i++) {
            if (fiveTimes[i] > nowHours) {
                return i;
            }
        }
        return 0;
    }

    static int markState(int pos, int nextPos, double waqtTime, double nowHours) {
        if (pos == nextPos) {
            return MARK_NEXT;
        }
        return waqtTime <= nowHours ? MARK_PASSED : MARK_UPCOMING;
    }

    /** Paint a card's mark: পরবর্তী chip / green tick / empty space. */
    static void applyMark(RemoteViews views, int markId, int state,
                          int tickColor, int passedBgRes,
                          int nextTextColor, int nextBgRes) {
        if (state == MARK_NEXT) {
            views.setViewVisibility(markId, View.VISIBLE);
            views.setTextViewText(markId, "পরবর্তী");
            views.setTextColor(markId, nextTextColor);
            views.setInt(markId, "setBackgroundResource", nextBgRes);
            views.setTextViewTextSize(markId, android.util.TypedValue.COMPLEX_UNIT_SP, 8f);
        } else if (state == MARK_PASSED) {
            // 1.0.1 (Khalilur): no tick marks on widgets 1-5; the
            // tick stays only on the Ramadan widget (#6). Passed
            // waqts keep the mark space empty, like upcoming ones.
            views.setViewVisibility(markId, View.INVISIBLE);
        } else {
            views.setViewVisibility(markId, View.INVISIBLE);
        }
    }

    /** Widget-body tap: open the app on its prayer (নামাজের সময়)
     *  section via the existing mp_open_view extra route (the same
     *  one notifications use; "prayer" is the JS showView name). */
    static PendingIntent openPrayerPendingIntent(Context context, int requestCode) {
        Intent launch = context.getPackageManager()
                .getLaunchIntentForPackage(context.getPackageName());
        if (launch == null) {
            return null;
        }
        launch.putExtra("mp_open_view", "prayer");
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(context, requestCode, launch,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Display name for a waqt: on Fridays the Dhuhr slot (index 2) reads জুম'আ. */
    static String prayerName(int i, Calendar now) {
        if (i == 2 && now != null && now.get(Calendar.DAY_OF_WEEK) == Calendar.FRIDAY) {
            return "জুম'আ";
        }
        return PRAYER_NAMES[i];
    }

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
        // Keep the "next prayer in X minutes" countdown live: the system's
        // updatePeriodMillis can only refresh every 30 minutes, so chain a
        // one-shot alarm to the next minute boundary after every update.
        scheduleNextMinuteTick(context);
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        super.onReceive(context, intent);
        if (intent != null && ACTION_TICK.equals(intent.getAction())) {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, PrayerWidgetProvider.class));
            onUpdate(context, manager, ids);
        }
    }

    private static PendingIntent minuteTickIntent(Context context) {
        Intent intent = new Intent(context, PrayerWidgetProvider.class);
        intent.setAction(ACTION_TICK);
        return PendingIntent.getBroadcast(context, TICK_REQUEST_CODE, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Schedule a refresh just after the next minute boundary. */
    static void scheduleNextMinuteTick(Context context) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager == null) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        long nextMinuteMs = nowMs - (nowMs % 60000L) + 60000L + 250L;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC, nextMinuteMs, minuteTickIntent(context));
            } else {
                alarmManager.set(AlarmManager.RTC, nextMinuteMs, minuteTickIntent(context));
            }
        } catch (Exception e) {
            // If the alarm cannot be set, the 30-minute system updates
            // still keep the widget current.
        }
    }

    private static void cancelMinuteTick(Context context) {
        AlarmManager alarmManager = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (alarmManager != null) {
            alarmManager.cancel(minuteTickIntent(context));
        }
    }

    /** Refresh every placed widget (used after the district changes). */
    public static void refreshAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(new ComponentName(context, PrayerWidgetProvider.class));
        for (int id : ids) {
            updateWidget(context, manager, id);
        }
    }

    static void updateWidget(Context context, AppWidgetManager manager, int appWidgetId) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String district = prefs.getString(KEY_DISTRICT, DEFAULT_DISTRICT);
        double latitude = prefs.getFloat(KEY_LATITUDE, (float) DEFAULT_LATITUDE);
        double longitude = prefs.getFloat(KEY_LONGITUDE, (float) DEFAULT_LONGITUDE);

        Calendar now = Calendar.getInstance();
        double timeZone = TimeZone.getDefault().getOffset(now.getTimeInMillis()) / 3600000.0;

        PrayerTimes.Result times = PrayerTimes.compute(
                now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH),
                latitude, longitude, timeZone);

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_prayer);

        // Dates: weekday + Gregorian / Bengali / Hijri
        String weekday = WEEKDAYS_BN[now.get(Calendar.DAY_OF_WEEK) - 1];
        String gregorian = new SimpleDateFormat("dd MMMM yyyy", Locale.ENGLISH).format(now.getTime());
        String bengali = BengaliDate.formatBengaliDate(now);
        CharSequence hijri = hijriDisplay(now, times.maghrib);
        SpannableStringBuilder dates = new SpannableStringBuilder();
        dates.append(weekday).append(" • ").append(gregorian).append('\n').append(bengali);
        if (hijri.length() > 0) {
            dates.append(" • ").append(hijri);
        }
        views.setTextViewText(R.id.tv_dates, dates);
        views.setTextViewText(R.id.tv_district, district + " — বদলাতে এখানে ট্যাপ করুন");

        // Five waqt cards (v1.0.0 card language): equal cards.
        // 1.0.3 (Khalilur, sample v2 approved 2026-12-14): the next
        // card has NO yellow/gold fill — near-black with a double
        // teal border, small teal dot above the name, white name,
        // mint time and an outline-only পরবর্তী pill. No ticks.
        // Sunrise/sunset are quiet chips below.
        double[] five = {times.fajr, times.dhuhr, times.asr, times.maghrib, times.isha};
        double nowHours = now.get(Calendar.HOUR_OF_DAY)
                + now.get(Calendar.MINUTE) / 60.0
                + now.get(Calendar.SECOND) / 3600.0;
        int nextPos = nextWaqtPos(five, nowHours);
        int[] cellIds = {R.id.cell_fajr_w1, R.id.cell_dhuhr_w1, R.id.cell_asr_w1,
                R.id.cell_maghrib_w1, R.id.cell_isha_w1};
        int[] lblIds = {R.id.tv_fajr_lbl_w1, R.id.tv_dhuhr_lbl_w1, R.id.tv_asr_lbl_w1,
                R.id.tv_maghrib_lbl_w1, R.id.tv_isha_lbl_w1};
        int[] timeIds = {R.id.tv_fajr, R.id.tv_dhuhr, R.id.tv_asr,
                R.id.tv_maghrib, R.id.tv_isha};
        int[] markIds = {R.id.tv_fajr_mark_w1, R.id.tv_dhuhr_mark_w1, R.id.tv_asr_mark_w1,
                R.id.tv_maghrib_mark_w1, R.id.tv_isha_mark_w1};
        int[] dotIds = {R.id.tv_fajr_dot_w1, R.id.tv_dhuhr_dot_w1, R.id.tv_asr_dot_w1,
                R.id.tv_maghrib_dot_w1, R.id.tv_isha_dot_w1};
        for (int p = 0; p < five.length; p++) {
            views.setTextViewText(timeIds[p], BengaliDate.formatTime(five[p]));
            if (p == nextPos) {
                views.setInt(cellIds[p], "setBackgroundResource", R.drawable.widget_w1_card_next);
                views.setTextColor(lblIds[p], 0xFFFFFFFF);
                views.setTextColor(timeIds[p], 0xFF5EEAD4);
                views.setViewVisibility(dotIds[p], View.VISIBLE);
            } else {
                views.setViewVisibility(dotIds[p], View.INVISIBLE);
                views.setInt(cellIds[p], "setBackgroundResource", R.drawable.widget_w1_card);
                // 1.0.1: explicitly reset label/time colours every
                // update. RemoteViews actions accumulate on the
                // launcher's existing view hierarchy, so a card that
                // was highlighted kept its colours on black after
                // its waqt passed and was unreadable. Label teal and
                // time white/black follow the layout defaults; white
                // time is set via the colour resource below.
                views.setTextColor(lblIds[p], 0xFF14B8A6);
                views.setTextColor(timeIds[p],
                        context.getResources().getColor(R.color.widget_text_primary));
            }
            applyMark(views, markIds[p], markState(p, nextPos, five[p], nowHours),
                    COL_TICK, R.drawable.widget_card_mark_none,
                    0xFF5EEAD4, R.drawable.widget_w1_mark_next);
        }
        views.setTextViewText(R.id.tv_dhuhr_lbl_w1, prayerName(2, now));
        views.setTextViewText(R.id.tv_sunrise,
                "সূর্যোদয় " + BengaliDate.formatTime(times.sunrise));
        views.setTextViewText(R.id.tv_sunset,
                "সূর্যাস্ত " + BengaliDate.formatTime(times.maghrib - 3.0 / 60.0));

        // Ramadan only: extra সাহরি / ইফতার rows, using the app's own
        // convention (sehri ends 10 minutes before Fajr; iftar is Maghrib).
        // Outside Ramadan the row is GONE. Ramadan is Islamic month 9,
        // index 8 in the 0-based hijriParts month.
        int[] todayHijri = hijriParts(now);
        boolean ramadan = todayHijri != null && todayHijri[1] == 8;
        views.setViewVisibility(R.id.row_ramadan, ramadan ? View.VISIBLE : View.GONE);
        if (ramadan) {
            views.setTextViewText(R.id.tv_sehri, BengaliDate.formatTime(times.fajr - 10.0 / 60.0));
            views.setTextViewText(R.id.tv_iftar, BengaliDate.formatTime(times.maghrib));
        }

        // Next prayer + remaining time (at this update moment)
        views.setTextViewText(R.id.tv_next, nextPrayerText(now, times, latitude, longitude, timeZone));

        // Tomorrow's rain line (cached; a background fetch runs at most
        // every three hours, so the per-minute refresh stays offline).
        String weather = WeatherInfo.cachedLine(context, latitude, longitude);
        if (weather != null) {
            views.setViewVisibility(R.id.tv_weather, View.VISIBLE);
            views.setTextViewText(R.id.tv_weather, weather);
        } else {
            views.setViewVisibility(R.id.tv_weather, View.GONE);
        }
        WeatherInfo.maybeFetch(context, latitude, longitude);

        // Earthquake notice (v2.18): a recent magnitude 4.5+ quake within
        // 500 km of Bangladesh (USGS), in the free space right of the
        // weather line. Cached like the weather (a background fetch runs
        // at most every three hours); the space stays empty when no
        // qualifying quake occurred in the last 24 hours. This reports a
        // quake that already happened — it is not a prediction.
        String quake = QuakeInfo.cachedLine(context);
        if (quake != null) {
            views.setViewVisibility(R.id.tv_quake, View.VISIBLE);
            views.setTextViewText(R.id.tv_quake, quake);
        } else {
            views.setViewVisibility(R.id.tv_quake, View.GONE);
        }
        QuakeInfo.maybeFetch(context);
        views.setViewVisibility(R.id.row_weatherline,
                (weather != null || quake != null) ? View.VISIBLE : View.GONE);

        // (v3.2, FIX 16: no refresh button — the per-minute tick chain
        // above keeps the widget current on its own.)

        // Tapping the district line reopens the district picker, so the
        // location can be changed at any time (not only when the widget
        // is first placed).
        Intent configIntent = new Intent(context, WidgetConfigActivity.class);
        configIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        configIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent configPending = PendingIntent.getActivity(context, appWidgetId + 1000,
                configIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.tv_district, configPending);

        // Tapping the widget body opens the app's prayer section.
        PendingIntent launchPending = openPrayerPendingIntent(context, 1);
        if (launchPending != null) {
            views.setOnClickPendingIntent(R.id.widget_root, launchPending);
        }

        manager.updateAppWidget(appWidgetId, views);
    }

    static String nextPrayerText(Calendar now, PrayerTimes.Result times,
                                         double latitude, double longitude, double timeZone) {
        double[] all = {times.fajr, times.sunrise, times.dhuhr, times.asr, times.maghrib, times.isha};
        double nowHours = now.get(Calendar.HOUR_OF_DAY)
                + now.get(Calendar.MINUTE) / 60.0
                + now.get(Calendar.SECOND) / 3600.0;

        for (int i = 0; i < all.length; i++) {
            if (all[i] > nowHours) {
                return "পরের ওয়াক্ত: " + prayerName(i, now) + " " + BengaliDate.formatTime(all[i])
                        + " • বাকি " + remainingText(all[i] - nowHours);
            }
        }
        // After Isha: next is tomorrow's Fajr.
        Calendar tomorrow = (Calendar) now.clone();
        tomorrow.add(Calendar.DAY_OF_MONTH, 1);
        PrayerTimes.Result t = PrayerTimes.compute(
                tomorrow.get(Calendar.YEAR), tomorrow.get(Calendar.MONTH) + 1,
                tomorrow.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);
        return "পরের ওয়াক্ত: ফজর " + BengaliDate.formatTime(t.fajr)
                + " • বাকি " + remainingText((24.0 - nowHours) + t.fajr);
    }

    static String remainingText(double hours) {
        int minutes = (int) Math.ceil(hours * 60.0);
        int h = minutes / 60;
        int m = minutes % 60;
        if (h > 0) {
            return BengaliDate.bnNum(h) + " ঘণ্টা " + BengaliDate.bnNum(m) + " মিনিট";
        }
        return BengaliDate.bnNum(m) + " মিনিট";
    }

    /** BD Hijri {day, monthIndex, year} for a civil day, via the Umm al-Qura
     *  calendar (API 24+), minus one day for Bangladesh local moon sighting —
     *  the same reckoning as the in-app date. Null when unavailable. */
    static int[] hijriParts(Calendar day) {
        if (Build.VERSION.SDK_INT < 24) {
            return null;
        }
        try {
            android.icu.util.Calendar islamic = android.icu.util.Calendar.getInstance(
                    new android.icu.util.ULocale("en@calendar=islamic-umalqura"));
            islamic.setTimeInMillis(day.getTimeInMillis());
            islamic.add(android.icu.util.Calendar.DAY_OF_MONTH, -1); // Bangladesh: one day behind Umm al-Qura
            int d = islamic.get(android.icu.util.Calendar.DAY_OF_MONTH);
            int month = islamic.get(android.icu.util.Calendar.MONTH);
            int year = islamic.get(android.icu.util.Calendar.YEAR);
            if (month < 0 || month >= HIJRI_MONTHS.length) {
                return null;
            }
            return new int[]{d, month, year};
        } catch (Exception e) {
            return null;
        }
    }

    static String hijriPlain(int[] h) {
        return BengaliDate.bnNum(h[0]) + " " + HIJRI_MONTHS[h[1]] + " " + BengaliDate.bnNum(h[2]) + " হিজরি";
    }

    /** Hijri date display with Khalilur's Maghrib rule: the Hijri day begins
     *  at Maghrib, so from Maghrib until midnight the OLD day number is shown
     *  struck through in red with the NEW day number beside it (month/year
     *  are the new date's), e.g. "১৬ ১৭ জমাদিউস সানি ১৪৪৮ হিজরি" with ১৬ in
     *  red struck through. From midnight to the next Maghrib, plain. */
    static CharSequence hijriDisplay(Calendar now, double maghribHours) {
        int[] oldH = hijriParts(now);
        if (oldH == null) {
            return "";
        }
        double nowHours = now.get(Calendar.HOUR_OF_DAY)
                + now.get(Calendar.MINUTE) / 60.0
                + now.get(Calendar.SECOND) / 3600.0;
        if (nowHours >= maghribHours) {
            Calendar tomorrow = (Calendar) now.clone();
            tomorrow.add(Calendar.DAY_OF_MONTH, 1);
            int[] newH = hijriParts(tomorrow);
            if (newH != null) {
                String oldDay = BengaliDate.bnNum(oldH[0]);
                String text = oldDay + " " + BengaliDate.bnNum(newH[0]) + " "
                        + HIJRI_MONTHS[newH[1]] + " " + BengaliDate.bnNum(newH[2]) + " হিজরি";
                SpannableString ss = new SpannableString(text);
                ss.setSpan(new StrikethroughSpan(), 0, oldDay.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ss.setSpan(new ForegroundColorSpan(Color.rgb(0xD3, 0x2F, 0x2F)), 0, oldDay.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                return ss;
            }
        }
        return hijriPlain(oldH);
    }
}
