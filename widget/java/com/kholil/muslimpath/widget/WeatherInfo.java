package com.kholil.muslimpath.widget;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Today's and tomorrow's rain forecast for the widgets, from the free
 * Open-Meteo API (no API key needed). The result is cached in the
 * widget SharedPreferences, so the per-minute widget refresh does NOT
 * hit the network: a new fetch is attempted at most once every three
 * hours, or when the district (coordinates) changes. Any failure keeps
 * the last cached line — or hides the line when nothing usable was
 * ever cached — so the weather can never break the prayer times.
 *
 * v5.1 (Khalilur's order, 2026-12-08): the old line covered tomorrow
 * only ("আগামীকাল: বৃষ্টির সম্ভাবনা …"). The line now covers BOTH days
 * in one tidy sentence — see {@link #cachedLine}. Storage:
 * {@link #KEY_PROB} keeps holding tomorrow's probability (unchanged
 * meaning, for backward compatibility), {@link #KEY_PROB_TODAY} holds
 * today's, and {@link #KEY_DAY} records the Dhaka calendar day the
 * pair was fetched for. A cache written by the old version has no
 * today value, and a cache from a previous day has a stale "today" —
 * both are treated as "no cache yet" (the line hides) until the next
 * successful fetch, so an old cache can never produce a wrong line.
 */
public final class WeatherInfo {

    /** Tomorrow's rain probability (%), as before. */
    private static final String KEY_PROB = "weather_prob";
    /** Today's rain probability (%). Added in v5.1. */
    private static final String KEY_PROB_TODAY = "weather_prob_today";
    /** Dhaka day (year * 1000 + day-of-year) the cached pair belongs to. */
    private static final String KEY_DAY = "weather_day";
    private static final String KEY_ATTEMPT_MS = "weather_attempt_ms";
    private static final String KEY_LAT = "weather_lat";
    private static final String KEY_LON = "weather_lon";

    /** At or above this probability a day counts as "rain likely". */
    private static final int RAIN_THRESHOLD = 30;

    private static final long REFRESH_INTERVAL_MS = 3L * 60L * 60L * 1000L;
    private static final double COORD_EPSILON = 0.01;

    private static final AtomicBoolean FETCHING = new AtomicBoolean(false);

    private WeatherInfo() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(
                PrayerWidgetProvider.PREFS_NAME, Context.MODE_PRIVATE);
    }

    /** The Dhaka calendar day containing {@code ms}, as year * 1000 + day-of-year. */
    private static int dhakaDay(long ms) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Dhaka"));
        cal.setTimeInMillis(ms);
        return cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR);
    }

    /**
     * The cached Bengali line for these coordinates, or null when no
     * usable forecast has been cached for this district yet. "Usable"
     * means both days' probabilities are present (an old-version cache
     * holding only tomorrow's is not enough) and the pair was fetched
     * for the current Dhaka day.
     */
    public static String cachedLine(Context context, double latitude, double longitude) {
        SharedPreferences prefs = prefs(context);
        int today = prefs.getInt(KEY_PROB_TODAY, -1);
        int tomorrow = prefs.getInt(KEY_PROB, -1);
        if (today < 0 || tomorrow < 0) {
            return null;
        }
        if (prefs.getInt(KEY_DAY, -1) != dhakaDay(System.currentTimeMillis())) {
            return null;
        }
        if (Math.abs(prefs.getFloat(KEY_LAT, 0f) - latitude) > COORD_EPSILON
                || Math.abs(prefs.getFloat(KEY_LON, 0f) - longitude) > COORD_EPSILON) {
            return null;
        }
        if (today < RAIN_THRESHOLD && tomorrow < RAIN_THRESHOLD) {
            return "আবহাওয়া: আজ ও আগামীকাল বৃষ্টির সম্ভাবনা নেই";
        }
        String todayPart = today >= RAIN_THRESHOLD
                ? "বৃষ্টির সম্ভাবনা " + BengaliDate.bnNum(today) + "%"
                : "বৃষ্টির সম্ভাবনা নেই";
        String tomorrowPart = tomorrow >= RAIN_THRESHOLD
                ? BengaliDate.bnNum(tomorrow) + "%"
                : "বৃষ্টির সম্ভাবনা নেই";
        return "আবহাওয়া: আজ " + todayPart + " • আগামীকাল " + tomorrowPart;
    }

    /**
     * Fetch in the background when the cache is stale (3h+), the
     * district changed, or the cache is incomplete / from a previous
     * day. Safe to call on every widget update.
     */
    public static void maybeFetch(Context context, double latitude, double longitude) {
        SharedPreferences prefs = prefs(context);
        boolean coordsChanged =
                Math.abs(prefs.getFloat(KEY_LAT, 0f) - latitude) > COORD_EPSILON
                        || Math.abs(prefs.getFloat(KEY_LON, 0f) - longitude) > COORD_EPSILON;
        boolean stale = System.currentTimeMillis() - prefs.getLong(KEY_ATTEMPT_MS, 0L)
                > REFRESH_INTERVAL_MS;
        boolean incomplete = prefs.getInt(KEY_PROB_TODAY, -1) < 0
                || prefs.getInt(KEY_PROB, -1) < 0
                || prefs.getInt(KEY_DAY, -1) != dhakaDay(System.currentTimeMillis());
        if (coordsChanged || stale || incomplete) {
            fetch(context, latitude, longitude);
        }
    }

    /** Force a fresh fetch (the widget's manual refresh button). */
    public static void forceFetch(Context context) {
        SharedPreferences prefs = prefs(context);
        double latitude = prefs.getFloat(PrayerWidgetProvider.KEY_LATITUDE,
                (float) PrayerWidgetProvider.DEFAULT_LATITUDE);
        double longitude = prefs.getFloat(PrayerWidgetProvider.KEY_LONGITUDE,
                (float) PrayerWidgetProvider.DEFAULT_LONGITUDE);
        fetch(context, latitude, longitude);
    }

    private static void fetch(final Context context, final double latitude, final double longitude) {
        if (!FETCHING.compareAndSet(false, true)) {
            return;
        }
        final Context appContext = context.getApplicationContext();
        prefs(appContext).edit()
                .putLong(KEY_ATTEMPT_MS, System.currentTimeMillis())
                .apply();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    int[] probs = fetchRainProbabilities(latitude, longitude);
                    if (probs != null) {
                        prefs(appContext).edit()
                                .putInt(KEY_PROB_TODAY, probs[0])
                                .putInt(KEY_PROB, probs[1])
                                .putInt(KEY_DAY, dhakaDay(System.currentTimeMillis()))
                                .putFloat(KEY_LAT, (float) latitude)
                                .putFloat(KEY_LON, (float) longitude)
                                .apply();
                        PrayerWidgetProvider.refreshAll(appContext);
                        CompactPrayerWidgetProvider.refreshAll(appContext);
                        ColorfulPrayerWidgetProvider.refreshAll(appContext);
                        OnyxPrayerWidgetProvider.refreshAll(appContext);
                        TwilightWidgetProvider.refreshAll(appContext);
                    }
                } catch (Exception ignored) {
                    // Keep the cached line; the next stale window retries.
                } finally {
                    FETCHING.set(false);
                }
            }
        }, "widget-weather").start();
    }

    /**
     * Today's and tomorrow's max precipitation probabilities (0-100)
     * as {@code {today, tomorrow}}, or null on any failure.
     */
    private static int[] fetchRainProbabilities(double latitude, double longitude) {
        HttpURLConnection conn = null;
        try {
            String spec = String.format(Locale.US,
                    "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                            + "&daily=precipitation_probability_max"
                            + "&timezone=Asia%%2FDhaka&forecast_days=2",
                    latitude, longitude);
            conn = (HttpURLConnection) new URL(spec).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", "MuslimPathWidget");
            if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) {
                return null;
            }
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8));
            StringBuilder body = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                body.append(line);
            }
            reader.close();
            JSONObject daily = new JSONObject(body.toString()).getJSONObject("daily");
            JSONArray probs = daily.getJSONArray("precipitation_probability_max");
            // With timezone=Asia/Dhaka, index 0 is today and index 1 tomorrow.
            if (probs.length() < 2 || probs.isNull(0) || probs.isNull(1)) {
                return null;
            }
            int today = probs.optInt(0, -1);
            int tomorrow = probs.optInt(1, -1);
            if (today < 0 || tomorrow < 0) {
                return null;
            }
            return new int[]{today, tomorrow};
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
