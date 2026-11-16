package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Date;

/**
 * The weather chip on Home ("weather_at": "lat,lon"): the temperature now, and rain or a
 * thunderstorm due in the next few hours, from Open-Meteo (free, no key). Fetched at most every
 * half hour, and only while Home is in front; nothing runs in the background.
 */
final class Weather {
    private static final String TAG = "TvHome.Weather";
    private static final long FRESH_MS = 30 * 60_000L;
    private static final long RETRY_MS = 10 * 60_000L;
    private static final int LOOK_AHEAD_HOURS = 6;
    private static volatile boolean fetching;

    private Weather() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("weather", Context.MODE_PRIVATE);
    }

    /** Fetches in the background when the saved forecast is older than half an hour. */
    static void refreshIfDue(Context ctx, String at, Runnable onChanged) {
        if (at == null || at.isEmpty() || fetching) return;
        SharedPreferences p = prefs(ctx);
        long now = System.currentTimeMillis();
        boolean same = at.equals(p.getString("at", ""));
        if (same && now - p.getLong("fetched", 0) < FRESH_MS) return;
        if (now - p.getLong("tried", 0) < RETRY_MS && same) return;
        p.edit().putLong("tried", now).apply();
        fetching = true;
        Context app = ctx.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                String[] ll = at.split(",");
                String url = "https://api.open-meteo.com/v1/forecast?latitude=" + ll[0].trim()
                        + "&longitude=" + ll[1].trim()
                        + "&current=temperature_2m,weather_code,is_day"
                        + "&hourly=precipitation_probability,weather_code&forecast_hours=" + (LOOK_AHEAD_HOURS + 1)
                        + "&timezone=Asia%2FKuala_Lumpur";
                String json = get(url);
                new JSONObject(json);   // only keep what parses
                prefs(app).edit().putString("json", json).putString("at", at)
                        .putLong("fetched", System.currentTimeMillis()).apply();
                if (onChanged != null) main.post(onChanged);
            } catch (Exception e) {
                Log.w(TAG, "forecast not fetched", e);
            } finally {
                fetching = false;
            }
        }, "weather").start();
    }

    /** "⛅ 29°  ·  Hujan 5:00 PM", or null when there is no forecast yet (or it is over 3 hours old). */
    static String chip(Context ctx) {
        SharedPreferences p = prefs(ctx);
        String json = p.getString("json", null);
        if (json == null || System.currentTimeMillis() - p.getLong("fetched", 0) > 3 * 60 * 60_000L) return null;
        try {
            JSONObject o = new JSONObject(json);
            JSONObject cur = o.getJSONObject("current");
            int code = cur.optInt("weather_code", 0);
            boolean day = cur.optInt("is_day", 1) == 1;
            String text = icon(code, day) + "  " + Math.round(cur.optDouble("temperature_2m")) + "°";
            if (storm(code)) return text + "  ·  " + ctx.getString(R.string.weather_storm);
            if (rain(code)) return text + "  ·  " + ctx.getString(R.string.weather_raining);
            JSONObject hourly = o.optJSONObject("hourly");
            JSONArray times = hourly != null ? hourly.optJSONArray("time") : null;
            JSONArray probs = hourly != null ? hourly.optJSONArray("precipitation_probability") : null;
            JSONArray codes = hourly != null ? hourly.optJSONArray("weather_code") : null;
            if (times == null || codes == null) return text;
            java.time.LocalDateTime now = java.time.LocalDateTime.now(PrayerTimes.MALAYSIA);
            for (int i = 0; i < times.length(); i++) {
                java.time.LocalDateTime t = java.time.LocalDateTime.parse(times.getString(i));
                if (t.plusHours(1).isBefore(now) || t.isAfter(now.plusHours(LOOK_AHEAD_HOURS))) continue;
                int c = codes.optInt(i);
                int prob = probs != null ? probs.optInt(i, 0) : 0;
                String when = DateFormat.getTimeFormat(ctx).format(
                        new Date(t.atZone(PrayerTimes.MALAYSIA).toInstant().toEpochMilli()));
                if (storm(c)) return text + "  ·  " + ctx.getString(R.string.weather_storm_at, when);
                if (rain(c) && prob >= 50) return text + "  ·  " + ctx.getString(R.string.weather_rain_at, when);
            }
            return text;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean storm(int code) {
        return code >= 95;
    }

    private static boolean rain(int code) {
        return (code >= 51 && code <= 67) || (code >= 80 && code <= 82);
    }

    /** WMO weather codes as one picture. */
    private static String icon(int code, boolean day) {
        if (storm(code)) return "⛈";
        if (code >= 80) return "🌦";
        if (code >= 51) return "🌧";
        if (code >= 45) return "🌫";
        if (code == 3) return "☁";
        if (code >= 1) return day ? "⛅" : "☁";
        return day ? "☀" : "🌙";
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", "GlassTV");
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 128 * 1024) throw new Exception("response too large");
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }
}
