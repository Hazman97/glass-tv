package com.gathin.tvhome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Prayer times for Malaysia from JAKIM's e-Solat (a theme's "prayer_zone", e.g. "WLY01"). The month's
 * timetable is fetched once and kept beside the theme; nothing is fetched without a zone. An alarm
 * at each prayer time wakes PrayerReceiver, which shows PrayerAlert and sets the next alarm.
 */
final class PrayerTimes {
    private static final String TAG = "TvHome.Prayer";
    static final ZoneId MALAYSIA = ZoneId.of("Asia/Kuala_Lumpur");
    private static final String URL = "https://www.e-solat.gov.my/index.php?r=esolatApi/TakwimSolat&period=month&zone=";
    /** JSON keys and the names shown for them, in the day's order. */
    static final String[] KEYS = {"fajr", "dhuhr", "asr", "maghrib", "isha"};
    static final String[] NAMES = {"Subuh", "Zohor", "Asar", "Maghrib", "Isyak"};
    /** Zohor on a Friday. */
    static final String JUMAAT = "Jumaat";
    /** How long before Jumaat its reminder shows. */
    static final int JUMAAT_REMIND_MIN = 30;
    private static final long RETRY_MS = 60 * 60_000L;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MMM-yyyy", Locale.ENGLISH);

    private static volatile boolean fetching;

    /** One prayer: its name and when it starts. */
    static final class Prayer {
        final String name;
        final ZonedDateTime at;
        final String hijri;

        Prayer(String name, ZonedDateTime at, String hijri) {
            this.name = name;
            this.at = at;
            this.hijri = hijri;
        }
    }

    private PrayerTimes() {
    }

    private static File file(Context ctx, String zone) {
        File dir = Config.dir(ctx);
        return dir != null ? new File(dir, "prayer-" + zone + ".json") : null;
    }

    /** Every prayer in the saved timetable, in order; empty when none is saved. */
    static List<Prayer> all(Context ctx, String zone) {
        return read(ctx, zone, KEYS, NAMES, null);
    }

    /** One day's timetable as the schedule shows it: Imsak and Syuruk too, around the five prayers. */
    static final String[] DAY_KEYS = {"imsak", "fajr", "syuruk", "dhuhr", "asr", "maghrib", "isha"};
    static final String[] DAY_NAMES = {"Imsak", "Subuh", "Syuruk", "Zohor", "Asar", "Maghrib", "Isyak"};

    static List<Prayer> day(Context ctx, String zone, LocalDate date) {
        return read(ctx, zone, DAY_KEYS, DAY_NAMES, date);
    }

    /** True for Imsak and Syuruk, which mark times but are not prayers. */
    static boolean marker(Prayer p) {
        return "Imsak".equals(p.name) || "Syuruk".equals(p.name);
    }

    private static List<Prayer> read(Context ctx, String zone, String[] keys, String[] names, LocalDate only) {
        List<Prayer> out = new ArrayList<>();
        File f = file(ctx, zone);
        if (f == null || !f.isFile()) return out;
        try (InputStream in = new FileInputStream(f)) {
            JSONArray days = new JSONObject(new String(readAll(in, 256 * 1024), StandardCharsets.UTF_8))
                    .optJSONArray("prayerTime");
            if (days == null) return out;
            for (int i = 0; i < days.length(); i++) {
                JSONObject d = days.optJSONObject(i);
                if (d == null) continue;
                LocalDate date = LocalDate.parse(d.optString("date"), DATE);
                if (only != null && !only.equals(date)) continue;
                for (int k = 0; k < keys.length; k++) {
                    String t = d.optString(keys[k], "");
                    if (t.isEmpty()) continue;
                    String name = "dhuhr".equals(keys[k]) && date.getDayOfWeek() == java.time.DayOfWeek.FRIDAY
                            ? JUMAAT : names[k];
                    out.add(new Prayer(name, ZonedDateTime.of(date, LocalTime.parse(t), MALAYSIA),
                            d.optString("hijri", "")));
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "bad timetable", e);
        }
        return out;
    }

    /** The next prayer after {@code now}, or null when the timetable has run out. */
    static Prayer next(List<Prayer> all, ZonedDateTime now) {
        for (Prayer p : all) if (p.at.isAfter(now)) return p;
        return null;
    }

    /** The prayer whose time began most recently, within {@code withinMs}, or null. */
    static Prayer current(List<Prayer> all, ZonedDateTime now, long withinMs) {
        Prayer last = null;
        for (Prayer p : all) {
            if (p.at.isAfter(now)) break;
            last = p;
        }
        if (last == null) return null;
        long ago = java.time.Duration.between(last.at, now).toMillis();
        return ago <= withinMs ? last : null;
    }

    /** Fetches the month when today or tomorrow is missing; off the main thread. Calls back on success. */
    static void refreshIfDue(Context ctx, String zone, Runnable onChanged) {
        if (zone == null || zone.isEmpty() || fetching) return;
        ZonedDateTime now = ZonedDateTime.now(MALAYSIA);
        List<Prayer> have = all(ctx, zone);
        boolean covered = false;
        for (Prayer p : have) {
            if (p.at.toLocalDate().equals(now.toLocalDate().plusDays(1))) {
                covered = true;
                break;
            }
        }
        if (covered) return;
        SharedPreferences prefs = ctx.getSharedPreferences("prayer", Context.MODE_PRIVATE);
        if (System.currentTimeMillis() - prefs.getLong("tried_at", 0) < RETRY_MS && !have.isEmpty()) return;
        prefs.edit().putLong("tried_at", System.currentTimeMillis()).apply();
        fetching = true;
        Context app = ctx.getApplicationContext();
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            boolean ok = false;
            try {
                String month = fetch(zone);
                ok = save(app, zone, month, now);
            } catch (Exception e) {
                Log.w(TAG, "e-Solat fetch failed", e);
            } finally {
                fetching = false;
            }
            if (ok && onChanged != null) main.post(onChanged);
        }, "prayer-times").start();
    }

    private static String fetch(String zone) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(URL + URLEncoder.encode(zone, "UTF-8")).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", "GlassTV");
        try (InputStream in = c.getInputStream()) {
            return new String(readAll(in, 256 * 1024), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    /** Keeps the fetched month when it holds today; returns whether it did. */
    private static boolean save(Context ctx, String zone, String json, ZonedDateTime now) throws Exception {
        JSONObject o = new JSONObject(json);
        JSONArray days = o.optJSONArray("prayerTime");
        if (days == null || days.length() == 0) return false;
        File f = file(ctx, zone);
        if (f == null) return false;
        JSONArray merged = new JSONArray();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < days.length(); i++) {
            JSONObject d = days.optJSONObject(i);
            if (d != null && seen.add(d.optString("date"))) merged.put(d);
        }
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(new JSONObject().put("prayerTime", merged).toString().getBytes(StandardCharsets.UTF_8));
        }
        return tmp.renameTo(f);
    }

    /** Sets an alarm for the next prayer; PrayerReceiver shows it and calls this again. */
    static void schedule(Context ctx, String zone) {
        if (zone == null || zone.isEmpty()) return;
        ZonedDateTime now = ZonedDateTime.now(MALAYSIA);
        Prayer p = next(all(ctx, zone), now);
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        if (am == null) return;
        Intent i = new Intent(ctx, PrayerReceiver.class).putExtra("zone", zone);
        long when;
        if (p != null) {
            when = p.at.toInstant().toEpochMilli();
            // Friday: first a reminder half an hour before Jumaat, then Jumaat itself.
            ZonedDateTime remind = p.at.minusMinutes(JUMAAT_REMIND_MIN);
            if (JUMAAT.equals(p.name) && remind.isAfter(now.plusSeconds(30))) {
                when = remind.toInstant().toEpochMilli();
                i.putExtra("remind", true);
            }
        } else {
            // The month's timetable has run out (e-Solat gives one month at a time): wake shortly
            // after midnight, fetch the new month, and schedule from it.
            when = ZonedDateTime.now(MALAYSIA).toLocalDate().plusDays(1).atTime(0, 10)
                    .atZone(MALAYSIA).toInstant().toEpochMilli();
            i.putExtra("refresh", true);
        }
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 1, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pi);
        }
    }

    private static byte[] readAll(InputStream in, int max) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            if (out.size() > max) throw new Exception("response too large");
        }
        return out.toByteArray();
    }
}
