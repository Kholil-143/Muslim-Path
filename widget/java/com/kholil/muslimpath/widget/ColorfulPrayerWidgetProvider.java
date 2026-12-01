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
import android.text.SpannableStringBuilder;
import android.view.View;
import android.widget.RemoteViews;

import com.kholil.muslimpath.R;

import java.util.Calendar;
import java.util.TimeZone;

/**
 * Third widget design (v3.2, FIX 15 — Khalilur's order): a completely
 * NEW layout, not a recolour of the first two. A pastel multi-colour
 * gradient canvas carries: a top banner (brand left, Hijri + Bengali
 * dates right); a big HERO panel on the left with a vivid indigo →
 * purple → magenta gradient showing the next waqt's name and time
 * large with its countdown; the five waqt times on the right as five
 * differently coloured pills (indigo, deep orange, teal, crimson,
 * deep purple); and sunrise/sunset as two coloured chips along the
 * bottom. Deliberately unlike the first widget's black design and the
 * second widget's white-with-black-text design, and its colours are
 * fixed in the layout/drawables, so it stays colourful in both the
 * phone's light and dark modes.
 *
 * Data and behaviour match the other widgets — same shared district
 * preference, same prayer-time computation, Hijri (Maghrib rollover)
 * + Bengali dates, tomorrow's rain line, and the same per-minute
 * refresh chain pattern (own tick action and request code). Like the
 * compact widget it has NO configure activity, so it places
 * immediately with the default district; tapping the dates opens the
 * district picker.
 */
public class ColorfulPrayerWidgetProvider extends AppWidgetProvider {

    private static final String ACTION_TICK =
            "com.kholil.muslimpath.widget.ACTION_MINUTE_TICK_COLORFUL";
    private static final int TICK_REQUEST_CODE = 4244;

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
                    new ComponentName(context, ColorfulPrayerWidgetProvider.class));
            onUpdate(context, manager, ids);
        }
    }

    private static PendingIntent minuteTickIntent(Context context) {
        Intent intent = new Intent(context, ColorfulPrayerWidgetProvider.class);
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

    /** Refresh every placed colourful widget (district change / new weather). */
    public static void refreshAll(Context context) {
        AppWidgetManager manager = AppWidgetManager.getInstance(context);
        int[] ids = manager.getAppWidgetIds(
                new ComponentName(context, ColorfulPrayerWidgetProvider.class));
        for (int id : ids) {
            updateWidget(context, manager, id);
        }
    }

    static void updateWidget(Context context, AppWidgetManager manager, int appWidgetId) {
        SharedPreferences prefs = context.getSharedPreferences(
                PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
        double latitude = prefs.getFloat(PrayerWidgetProvider.KEY_LATITUDE,
                (float) PrayerWidgetProvider.DEFAULT_LATITUDE);
        double longitude = prefs.getFloat(PrayerWidgetProvider.KEY_LONGITUDE,
                (float) PrayerWidgetProvider.DEFAULT_LONGITUDE);

        Calendar now = Calendar.getInstance();
        double timeZone = TimeZone.getDefault().getOffset(now.getTimeInMillis()) / 3600000.0;

        PrayerTimes.Result times = PrayerTimes.compute(
                now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1,
                now.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);

        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_colorful);

        // Top banner right: Hijri date (with the Maghrib rollover rule),
        // then Bengali date.
        CharSequence hijri = PrayerWidgetProvider.hijriDisplay(now, times.maghrib);
        SpannableStringBuilder dates = new SpannableStringBuilder();
        if (hijri.length() > 0) {
            dates.append(hijri).append('\n');
        }
        dates.append(BengaliDate.formatBengaliDate(now));
        views.setTextViewText(R.id.tv_dates_x, dates);

        // Hero panel: the next waqt's name and time large, countdown
        // below — derived exactly like nextPrayerText() on the main
        // widget (sunrise counts as a "next" point too; after Isha the
        // hero shows tomorrow's Fajr).
        double[] all = {times.fajr, times.sunrise, times.dhuhr,
                times.asr, times.maghrib, times.isha};
        double nowHours = now.get(Calendar.HOUR_OF_DAY)
                + now.get(Calendar.MINUTE) / 60.0
                + now.get(Calendar.SECOND) / 3600.0;
        String heroName = null;
        String heroTime = null;
        String heroCount = null;
        for (int i = 0; i < all.length; i++) {
            if (all[i] > nowHours) {
                heroName = PrayerWidgetProvider.prayerName(i, now);
                heroTime = BengaliDate.formatTime(all[i]);
                heroCount = "বাকি " + PrayerWidgetProvider.remainingText(all[i] - nowHours);
                break;
            }
        }
        if (heroName == null) {
            Calendar tomorrow = (Calendar) now.clone();
            tomorrow.add(Calendar.DAY_OF_MONTH, 1);
            PrayerTimes.Result t = PrayerTimes.compute(
                    tomorrow.get(Calendar.YEAR), tomorrow.get(Calendar.MONTH) + 1,
                    tomorrow.get(Calendar.DAY_OF_MONTH), latitude, longitude, timeZone);
            heroName = "ফজর";
            heroTime = BengaliDate.formatTime(t.fajr);
            heroCount = "বাকি " + PrayerWidgetProvider.remainingText((24.0 - nowHours) + t.fajr);
        }
        views.setTextViewText(R.id.tv_hero_name_x, heroName);
        views.setTextViewText(R.id.tv_hero_time_x, heroTime);
        views.setTextViewText(R.id.tv_hero_count_x, heroCount);

        // Tomorrow's rain line, inside the hero panel (cached;
        // background fetch at most every 3h).
        String weather = WeatherInfo.cachedLine(context, latitude, longitude);
        if (weather != null) {
            views.setViewVisibility(R.id.tv_weather_x, View.VISIBLE);
            views.setTextViewText(R.id.tv_weather_x, weather);
        } else {
            views.setViewVisibility(R.id.tv_weather_x, View.GONE);
        }
        WeatherInfo.maybeFetch(context, latitude, longitude);

        // Bottom chips: sunrise left, sunset right
        // (sunset = Maghrib - 3 minutes, the other widgets' convention).
        views.setTextViewText(R.id.tv_sunrise_x,
                "সূর্যোদয় " + BengaliDate.formatTime(times.sunrise));
        views.setTextViewText(R.id.tv_sunset_x,
                "সূর্যাস্ত " + BengaliDate.formatTime(times.maghrib - 3.0 / 60.0));

        // The five waqt times as coloured pills on the right.
        views.setTextViewText(R.id.tv_fajr_x, BengaliDate.formatTime(times.fajr));
        views.setTextViewText(R.id.tv_dhuhr_x, BengaliDate.formatTime(times.dhuhr));
        views.setTextViewText(R.id.tv_dhuhr_lbl_x, PrayerWidgetProvider.prayerName(2, now));
        views.setTextViewText(R.id.tv_asr_x, BengaliDate.formatTime(times.asr));
        views.setTextViewText(R.id.tv_maghrib_x, BengaliDate.formatTime(times.maghrib));
        views.setTextViewText(R.id.tv_isha_x, BengaliDate.formatTime(times.isha));

        // Tapping the dates reopens the district picker (as on the other widgets).
        Intent configIntent = new Intent(context, WidgetConfigActivity.class);
        configIntent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId);
        configIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent configPending = PendingIntent.getActivity(context, appWidgetId + 3000,
                configIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.tv_dates_x, configPending);

        // Tapping the widget body opens the app.
        Intent launch = context.getPackageManager()
                .getLaunchIntentForPackage(context.getPackageName());
        if (launch != null) {
            PendingIntent launchPending = PendingIntent.getActivity(context, 3, launch,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            views.setOnClickPendingIntent(R.id.widget_root_x, launchPending);
        }

        manager.updateAppWidget(appWidgetId, views);
    }
}
