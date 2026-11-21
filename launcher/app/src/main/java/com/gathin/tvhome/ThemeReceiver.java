package com.gathin.tvhome;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Writes a theme's config.json for tools/theme.sh when adb cannot push into the launcher's files
 * directory: on some Android 11 boxes (Xiaomi Mi Box S 2nd gen) /sdcard/Android/data is closed to
 * the shell. The manifest guards it with android.permission.DUMP, which adb's shell holds and
 * ordinary apps cannot get, so only someone with adb access can change the theme this way.
 *
 *   am broadcast -n com.gathin.tvhome/.ThemeReceiver --es config_b64 <base64 of config.json>
 *   am broadcast -n com.gathin.tvhome/.ThemeReceiver --ez reset true
 *
 * The result data is "applied", "reset" or an error; Home picks the file up when it next starts.
 */
public class ThemeReceiver extends BroadcastReceiver {
    private static final String TAG = "TvHome.Theme";
    private static final int MAX_BYTES = 64 * 1024;   // Config ignores anything larger

    @Override
    public void onReceive(Context ctx, Intent intent) {
        File dir = Config.dir(ctx);
        if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) {
            reply("error: no files directory");
            return;
        }
        File target = new File(dir, Config.FILE_NAME);
        if (intent.getBooleanExtra("prayer_test", false)) {
            // Shows the next prayer's announcement now, to check how it looks:
            //   am broadcast -n com.gathin.tvhome/.ThemeReceiver --ez prayer_test true
            String zone = Config.load(ctx).prayerZone;
            PrayerTimes.Prayer p = PrayerTimes.next(PrayerTimes.all(ctx, zone),
                    java.time.ZonedDateTime.now(PrayerTimes.MALAYSIA));
            if (p == null) {
                reply("error: no prayer times saved (set prayer_zone and open Home with internet)");
                return;
            }
            PrayerAlert.show(ctx.getApplicationContext(), p, zone);
            reply("shown " + p.name);
            return;
        }
        if (intent.hasExtra("camera_auth")) {
            // The cameras' sign-in, kept in private storage, never in the theme or a log:
            //   am broadcast -n com.gathin.tvhome/.ThemeReceiver --es camera_auth user:password
            CameraActivity.setAuth(ctx, intent.getStringExtra("camera_auth"));
            reply("camera sign-in saved");
            return;
        }
        if (intent.getBooleanExtra("camera", false)) {
            // Opens or closes the cameras: am broadcast -n com.gathin.tvhome/.ThemeReceiver --ez camera true
            boolean was = CameraActivity.showing();
            CameraActivity.toggle(ctx.getApplicationContext());
            reply(was ? "camera closed" : "camera opened");
            return;
        }
        if (intent.hasExtra("dim")) {
            // The dimmer, from adb: am broadcast -n com.gathin.tvhome/.ThemeReceiver --ei dim 45
            int pct = Math.max(0, Math.min(80, intent.getIntExtra("dim", 0)));
            reply(HomeKeyService.setDim(ctx, pct) ? "dim " + pct : "error: the Home button service is off");
            return;
        }
        if (intent.getBooleanExtra("status", false)) {
            // What the launcher has saved, for checking a theme over adb:
            //   am broadcast -n com.gathin.tvhome/.ThemeReceiver --ez status true
            File azan = new File(dir, "azan.audio");
            reply("azan " + (azan.isFile() ? azan.length() + " bytes" : "none")
                    + ", azan_url " + ctx.getSharedPreferences("prayer", Context.MODE_PRIVATE).getString("azan_url", "-")
                    + ", theme azan " + Config.load(ctx).azanUrl());
            return;
        }
        if (intent.getBooleanExtra("reload", false)) {
            // After tools/theme.sh pushed config.json by itself: Home picks it up now if it is in
            // front, or when it is next shown, without being brought over what is playing.
            HomeKeyService.reload(ctx);
            MainActivity.themeChanged();
            reply("reloaded");
            return;
        }
        if (intent.getBooleanExtra("reset", false)) {
            if (target.exists() && !target.delete()) {
                reply("error: could not delete " + target);
                return;
            }
            MainActivity.themeChanged();
            reply("reset");
            return;
        }
        String b64 = intent.getStringExtra("config_b64");
        if (b64 == null) {
            reply("error: no config_b64 extra");
            return;
        }
        try {
            byte[] data = Base64.decode(b64, Base64.DEFAULT);
            if (data.length > MAX_BYTES) {
                reply("error: config.json is larger than 64 KB");
                return;
            }
            String text = new String(data, StandardCharsets.UTF_8);
            if (text.startsWith("﻿")) text = text.substring(1);
            new JSONObject(text);   // refuse anything Config could not read
            File tmp = new File(dir, Config.FILE_NAME + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(target)) {
                reply("error: could not write " + target);
                return;
            }
            HomeKeyService.reload(ctx);
            MainActivity.themeChanged();
            reply("applied");
        } catch (Exception e) {
            Log.w(TAG, "theme not applied", e);
            reply("error: " + e.getMessage());
        }
    }

    private void reply(String data) {
        if (isOrderedBroadcast()) {
            setResultCode(data.startsWith("error") ? Activity.RESULT_CANCELED : Activity.RESULT_OK);
            setResultData(data);
        }
    }
}
