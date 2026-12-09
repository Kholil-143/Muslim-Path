package com.kholil.muslimpath.widget;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.view.View;
import android.widget.RemoteViews;

import com.kholil.muslimpath.R;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Second, smaller and plainer prayer widget — v4.2 FINAL layout,
 * rebuilt to Khalilur's approved sample (widget2-sample2.html):
 * header (নামাজের সময় + district at the left, app icon + name at
 * the right), ONE centred date line (Hijri • Bengali date • weekday),
 * the next-waqt band, and the prayer cells.
 *
 * v5.3 REDESIGN (his order, 2026-12-09; approved sample
 * sample-compact-sun-pills.png): the bottom row keeps ONLY the
 * five prayers (ফজর, যোহর, আসর, মাগরিব, ইশা) with a light emerald
 * border, and সূর্যোদয় + সূর্যাস্ত move to a pill line of their
 * own under the dates. The two pills are INFORMATIONAL only —
 * like the main widget's sunset cell they never take the
 * highlight — and সূর্যাস্ত uses the main widget's convention,
 * Maghrib − 3 minutes. The band's next-waqt search is unchanged
 * (সূর্যোদয় can still be the band's "next"; then no cell
 * highlights).
 *
 * The band background and the next waqt's cell highlight ROTATE
 * colour every hour, in his order: emerald -> blue -> orange ->
 * violet -> rose -> teal (index = hour of day % 6, drawables
 * widget_c2_band_0..5 / widget_c2_cell_0..5). The বাকি pill and the
 * পরবর্তী chip stay white with dark text on every colour. The
 * per-minute refresh chain makes the colour flip on the hour by
 * itself.
 *
 * It shares the district preference and the per-minute refresh chain
 * pattern with the main widget, and — like the main widget since
 * v2.13 — has NO configure activity, so it places immediately with
 * the default district (ভাঙ্গা, ফরিদপুর). Tapping the district or
 * the dates opens the district picker.
 */
public class CompactPrayerWidgetProvider extends AppWidgetProvider {

    private static final String ACTION_TICK =
            "com.kholil.muslimpath.widget.ACTION_MINUTE_TICK_COMPACT";
    private static final int TICK_REQUEST_CODE = 4243;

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
                    new ComponentName(context, CompactPrayerWidgetProvider.class));
            onUpdate(context, manager, ids);
        }
    }

    private static PendingIntent minuteTickIntent(Context context) {
        Intent intent = new Intent(context, CompactPrayerWidgetProvider.class);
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

    /** Refresh every placed compact widget (district change / new weather). */
    public static void refreshAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(
                new ComponentName(context, CompactPrayerWidgetProvider.class));
        for (int id : ids) {
            updateWidget(context, manager, id);
        }
    }

    /** Compact-widget waqt names — the sample's spellings (ইশা). */
    private static final String[] NAMES_C = {"ফজর", "সূর্যোদয়", "যোহর", "আসর", "মাগরিব", "ইশা"};
    private static final String[] WEEKDAYS_C = {
            "রবিবার", "সোমবার", "মঙ্গলবার", "বুধবার", "বৃহস্পতিবার", "শুক্রবার", "শনিবার"};

    /** Hourly rotation drawables: emerald, blue, orange, violet, rose, teal. */
    private static final int[] BAND_RES = {
            R.drawable.widget_c2_band_0, R.drawable.widget_c2_band_1,
            R.drawable.widget_c2_band_2, R.drawable.widget_c2_band_3,
            R.drawable.widget_c2_band_4, R.drawable.widget_c2_band_5};
    private static final int[] CELL_RES = {
            R.drawable.widget_c2_cell_0, R.drawable.widget_c2_cell_1,
            R.drawable.widget_c2_cell_2, R.drawable.widget_c2_cell_3,
            R.drawable.widget_c2_cell_4, R.drawable.widget_c2_cell_5};

    private static final int COL_LABEL = 0xFF71857A;
    private static final int COL_INK = 0xFF12291F;
    private static final int COL_HI_LABEL = 0xFFD9F5E6;
    private static final int COL_HI_TEXT = 0xFFFFFFFF;

    private static String nameC(int i, Calendar now) {
        if (i == 2) {
            return PrayerWidgetProvider.prayerName(2, now); // জুম'আ on Fridays
        }
        return NAMES_C[i];
    }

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

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_compact);

        // Header: district under the title (the sample's second line).
        views.setTextViewText(R.id.tv_district_c, district);

        // One centred date line: Hijri (Maghrib rollover rule) in its
        // own bold emerald view, then " • Bengali date • weekday".
        views.setTextViewText(R.id.tv_hijri_c,
                PrayerWidgetProvider.hijriDisplay(now, times.maghrib));
        String weekday = WEEKDAYS_C[now.get(Calendar.DAY_OF_WEEK) - 1];
        views.setTextViewText(R.id.tv_dates_c,
                " • " + BengaliDate.formatBengaliDate(now) + " • " + weekday);

        // Next waqt: same search as the main widget's nextPrayerText,
        // but split into the band's two texts, in the sample's wording.
        double[] all = {times.fajr, times.sunrise, times.dhuhr, times.asr, times.maghrib, times.isha};
        double nowHours = now.get(Calendar.HOUR_OF_DAY)
                + now.get(Calendar.MINUTE) / 60.0
                + now.get(Calendar.SECOND) / 3600.0;
        int next = -1;
        double nextTime = 0, remain = 0;
        for (int i = 0; i < all.length; i++) {
            if (all[i] > nowHours) {
                next = i;
                nextTime = all[i];
                remain = all[i] - nowHours;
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
            remain = (24.0 - nowHours) + t.fajr;
        }
        views.setTextViewText(R.id.tv_band_next_c,
                "পরবর্তী: " + nameC(next, now) + " " + BengaliDate.formatTime(nextTime));
        views.setTextViewText(R.id.tv_band_left_c,
                "বাকি " + PrayerWidgetProvider.remainingText(remain));

        // Hourly highlight rotation (his order): the colour comes
        // from the current hour and flips on the hour by itself,
        // because the widget refreshes every minute.
        int rot = now.get(Calendar.HOUR_OF_DAY) % BAND_RES.length;
        views.setInt(R.id.band_c, "setBackgroundResource", BAND_RES[rot]);

        // Sun pills (v5.3): informational only — set once here and
        // never highlighted, exactly like the main widget's sunset
        // cell. সূর্যাস্ত = Maghrib − 3 minutes (the main widget's
        // convention for tv_sunset).
        views.setTextViewText(R.id.tv_sunrise_c, BengaliDate.formatTime(times.sunrise));
        views.setTextViewText(R.id.tv_sunset_c,
                BengaliDate.formatTime(times.maghrib - 3.0 / 60.0));

        // Five prayer cells: times, and the next prayer's cell
        // highlighted with the same rotating colour + its white
        // পরবর্তী chip; every other cell resets to the light
        // emerald border and ink colours. cellIdx maps each cell
        // to its index in all[] — when the band's next waqt is
        // সূর্যোদয় (index 1) no cell matches, so none highlights.
        int[] cellIdx = {0, 2, 3, 4, 5};
        int[] cellIds = {R.id.cell_fajr_c, R.id.cell_dhuhr_c,
                R.id.cell_asr_c, R.id.cell_maghrib_c, R.id.cell_isha_c};
        int[] lblIds = {R.id.tv_fajr_lbl_c, R.id.tv_dhuhr_lbl_c,
                R.id.tv_asr_lbl_c, R.id.tv_maghrib_lbl_c, R.id.tv_isha_lbl_c};
        int[] timeIds = {R.id.tv_fajr_c, R.id.tv_dhuhr_c,
                R.id.tv_asr_c, R.id.tv_maghrib_c, R.id.tv_isha_c};
        int[] chipIds = {R.id.tv_fajr_chip_c, R.id.tv_dhuhr_chip_c,
                R.id.tv_asr_chip_c, R.id.tv_maghrib_chip_c, R.id.tv_isha_chip_c};
        for (int k = 0; k < cellIdx.length; k++) {
            int i = cellIdx[k];
            views.setTextViewText(timeIds[k], BengaliDate.formatTime(all[i]));
            if (i == next) {
                views.setInt(cellIds[k], "setBackgroundResource", CELL_RES[rot]);
                views.setTextColor(lblIds[k], COL_HI_LABEL);
                views.setTextColor(timeIds[k], COL_HI_TEXT);
                views.setViewVisibility(chipIds[k], View.VISIBLE);
            } else {
                views.setInt(cellIds[k], "setBackgroundResource", R.drawable.widget_c2_cell_border);
                views.setTextColor(lblIds[k], COL_LABEL);
                views.setTextColor(timeIds[k], COL_INK);
                views.setViewVisibility(chipIds[k], View.GONE);
            }
        }
        views.setTextViewText(R.id.tv_dhuhr_lbl_c, PrayerWidgetProvider.prayerName(2, now));

        // Tapping the district or the dates reopens the district picker.
        Intent configIntent = new Intent(context, WidgetConfigActivity.class);
        configIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        configIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent configPending = PendingIntent.getActivity(context, appWidgetId + 2000,
                configIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.tv_district_c, configPending);
        views.setOnClickPendingIntent(R.id.tv_hijri_c, configPending);
        views.setOnClickPendingIntent(R.id.tv_dates_c, configPending);

        // Tapping the widget body opens the app.
        Intent launch = context.getPackageManager()
                .getLaunchIntentForPackage(context.getPackageName());
        if (launch != null) {
            PendingIntent launchPending = PendingIntent.getActivity(context, 2, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.widget_root_c, launchPending);
        }

        manager.updateAppWidget(appWidgetId, views);
    }
}
