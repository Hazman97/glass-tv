package com.gathin.tvhome;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.format.DateFormat;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.Date;

/**
 * What the TV shows when a prayer's time begins. On Home (console layout) a full screen, gold on
 * night blue; over any other app a glass banner in the top corner for a minute, which takes no keys,
 * so whatever is playing keeps the remote. The banner needs "display over other apps", granted once
 * over adb: appops set com.gathin.tvhome SYSTEM_ALERT_WINDOW allow
 */
final class PrayerAlert {
    static final int GOLD = 0xFFE8C27A;
    private static final long BANNER_MS = 60_000L;
    private static final String[] HIJRI_MONTHS = {"Muharram", "Safar", "Rabiulawal", "Rabiulakhir",
            "Jamadilawal", "Jamadilakhir", "Rejab", "Syaaban", "Ramadan", "Syawal", "Zulkaedah", "Zulhijjah"};

    private static View banner;

    private PrayerAlert() {
    }

    static void show(Context ctx, PrayerTimes.Prayer p, String zone) {
        Context app = ctx.getApplicationContext();
        // Nothing to hear or pause while the TV is in standby.
        android.os.PowerManager pm = app.getSystemService(android.os.PowerManager.class);
        boolean awake = pm == null || pm.isInteractive();
        Config cfg = Config.load(app);
        boolean azan = awake && azanFile(app, cfg) != null;
        ConsoleHome home = ConsoleHome.front;
        if (home == null && awake && (azan || cfg.prayerPause())) pauseMedia(app);
        if (azan) playAzan(app, azanFile(app, cfg));
        if (home != null) {
            home.showPrayer(p, zone);
            return;
        }
        if (!Settings.canDrawOverlays(ctx)) {
            Log.i("TvHome.Prayer", p.name + ": no overlay permission, nothing shown over the app");
            return;
        }
        showBanner(app, app.getString(R.string.prayer_now), p.name, time(app, p) + "  ·  " + place(zone));
    }

    /** Half an hour before Jumaat: a banner over whatever is in front, Home included. */
    static void remind(Context ctx, PrayerTimes.Prayer p, String zone) {
        Context app = ctx.getApplicationContext();
        if (!Settings.canDrawOverlays(app)) return;
        long mins = java.time.Duration.between(java.time.ZonedDateTime.now(PrayerTimes.MALAYSIA), p.at).toMinutes() + 1;
        showBanner(app, app.getString(R.string.prayer_reminder), app.getString(R.string.prayer_jumaat),
                app.getString(R.string.prayer_in_minutes, (int) Math.max(1, mins)) + "  ·  " + time(app, p)
                        + "  ·  " + place(zone));
    }

    // ---- azan --------------------------------------------------------------------------------------

    private static android.media.MediaPlayer player;

    /** The theme's azan recording, saved once; null when there is none (yet). */
    private static File azanFile(Context ctx, Config cfg) {
        String url = cfg.azanUrl();
        File dir = Config.dir(ctx);
        if (url.isEmpty() || dir == null) return null;
        File f = new File(dir, "azan.audio");
        boolean same = url.equals(ctx.getSharedPreferences("prayer", Context.MODE_PRIVATE).getString("azan_url", ""));
        return same && f.isFile() && f.length() > 0 ? f : null;
    }

    /** Downloads the theme's azan once (and again if the theme names another); call from Home. */
    static void fetchAzan(Context ctx, Config cfg) {
        String url = cfg.azanUrl();
        if (url.isEmpty() || azanFile(ctx, cfg) != null || Config.dir(ctx) == null) return;
        Context app = ctx.getApplicationContext();
        new Thread(() -> {
            File f = new File(Config.dir(app), "azan.audio");
            File tmp = new File(f.getPath() + ".tmp");
            try {
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
                c.setConnectTimeout(15_000);
                c.setReadTimeout(30_000);
                c.setRequestProperty("User-Agent", "GlassTV/1.0 (Android TV launcher; https://github.com/Gathin23/cleanyourtv)");
                try (java.io.InputStream in = c.getInputStream();
                     java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    long total = 0;
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        total += n;
                        if (total > 8L * 1024 * 1024) throw new Exception("azan recording over 8 MB");
                        out.write(buf, 0, n);
                    }
                } finally {
                    c.disconnect();
                }
                if (tmp.renameTo(f)) {
                    app.getSharedPreferences("prayer", Context.MODE_PRIVATE).edit().putString("azan_url", url).apply();
                    Log.i("TvHome.Prayer", "azan saved, " + f.length() + " bytes");
                }
            } catch (Exception e) {
                Log.w("TvHome.Prayer", "azan not downloaded", e);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }, "azan").start();
    }

    private static void playAzan(Context ctx, File f) {
        stopAzan();
        try {
            android.media.MediaPlayer mp = new android.media.MediaPlayer();
            mp.setAudioAttributes(new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build());
            mp.setDataSource(f.getPath());
            mp.setOnCompletionListener(m -> stopAzan());
            mp.setOnErrorListener((m, what, extra) -> {
                stopAzan();
                return true;
            });
            mp.setOnPreparedListener(android.media.MediaPlayer::start);
            player = mp;
            mp.prepareAsync();
        } catch (Exception e) {
            Log.w("TvHome.Prayer", "azan not played", e);
            stopAzan();
        }
    }

    /** Stops the azan, when someone closes the announcement. */
    static void stopAzan() {
        android.media.MediaPlayer mp = player;
        player = null;
        if (mp == null) return;
        try {
            mp.stop();
        } catch (Exception ignored) {
        }
        mp.release();
    }

    /** Pauses whatever is playing (Netflix, YouTube…), as the remote's pause button would. */
    private static void pauseMedia(Context ctx) {
        android.media.AudioManager am = ctx.getSystemService(android.media.AudioManager.class);
        if (am == null) return;
        long t = android.os.SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_DOWN,
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
        am.dispatchMediaKeyEvent(new android.view.KeyEvent(t, t, android.view.KeyEvent.ACTION_UP,
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE, 0));
    }

    // ---- shared pieces -----------------------------------------------------------------------------

    static Typeface font(Context ctx) {
        try {
            return ctx.getResources().getFont(R.font.outfit);
        } catch (Exception e) {
            return Typeface.DEFAULT;
        }
    }

    static TextView text(Context ctx, Typeface font, float sp, int weight, int color) {
        TextView t = new TextView(ctx);
        t.setTypeface(font);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setFontVariationSettings("'wght' " + weight);
        t.setIncludeFontPadding(false);
        return t;
    }

    /** A gold crescent: a disc with a second, offset disc cut out of it. */
    static Bitmap crescent(int size, int color) {
        Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        float r = size * 0.42f;
        c.drawCircle(size / 2f, size / 2f, r, p);
        p.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
        c.drawCircle(size / 2f + r * 0.42f, size / 2f - r * 0.18f, r * 0.86f, p);
        return b;
    }

    /** "5 Jamadilakhir 1448" from e-Solat's "1448-06-05". */
    static String hijri(String iso) {
        try {
            String[] parts = iso.split("-");
            int month = Integer.parseInt(parts[1]);
            return Integer.parseInt(parts[2]) + " " + HIJRI_MONTHS[month - 1] + " " + parts[0];
        } catch (Exception e) {
            return "";
        }
    }

    static String place(String zone) {
        if (zone == null) return "";
        switch (zone) {
            case "WLY01":
                return "Kuala Lumpur";
            case "WLY02":
                return "Labuan";
            default:
                return zone;
        }
    }

    static String time(Context ctx, PrayerTimes.Prayer p) {
        return DateFormat.getTimeFormat(ctx).format(new Date(p.at.toInstant().toEpochMilli()));
    }

    // ---- full screen, on Home ----------------------------------------------------------------------

    /** The full-screen announcement ConsoleHome lays over Home; any key closes it there. */
    static View fullScreen(Context ctx, PrayerTimes.Prayer p, String zone) {
        float dp = ctx.getResources().getDisplayMetrics().density;
        Typeface font = font(ctx);
        FrameLayout f = new FrameLayout(ctx);
        f.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xFF0B1424, 0xFF070B14, 0xFF030407}));
        f.setClickable(true);

        // A warm glow behind the crescent: one small bitmap, stretched.
        ImageView glow = new ImageView(ctx);
        Bitmap g = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        Paint gp = new Paint(Paint.ANTI_ALIAS_FLAG);
        gp.setShader(new RadialGradient(32, 32, 32, new int[]{0x66E8C27A, 0x1AE8C27A, 0x00E8C27A},
                new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        new Canvas(g).drawRect(0, 0, 64, 64, gp);
        glow.setImageBitmap(g);
        glow.setScaleType(ImageView.ScaleType.FIT_XY);
        int gs = Math.round(560 * dp);
        FrameLayout.LayoutParams glp = new FrameLayout.LayoutParams(gs, gs, Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        glp.topMargin = Math.round(-150 * dp);
        f.addView(glow, glp);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        ImageView moon = new ImageView(ctx);
        moon.setImageBitmap(crescent(Math.round(84 * dp), GOLD));
        col.addView(moon, new LinearLayout.LayoutParams(Math.round(84 * dp), Math.round(84 * dp)));

        TextView call = text(ctx, Typeface.DEFAULT, 26, 400, GOLD);
        call.setText("حَيَّ عَلَى الصَّلَاةِ");
        call.setPadding(0, Math.round(18 * dp), 0, Math.round(14 * dp));
        col.addView(call);

        TextView now = text(ctx, font, 14, 600, 0xCCFFFFFF);
        now.setText(R.string.prayer_now);
        now.setAllCaps(true);
        now.setLetterSpacing(0.3f);
        col.addView(now);

        TextView name = text(ctx, font, 88, 300, 0xFFFFFFFF);
        name.setText(p.name);
        name.setLetterSpacing(-0.01f);
        name.setPadding(0, Math.round(10 * dp), 0, Math.round(12 * dp));
        col.addView(name);

        View rule = new View(ctx);
        rule.setBackgroundColor(0x80E8C27A);
        col.addView(rule, new LinearLayout.LayoutParams(Math.round(56 * dp), Math.max(1, Math.round(1.5f * dp))));

        TextView when = text(ctx, font, 18, 400, 0xE6FFFFFF);
        String h = hijri(p.hijri);
        when.setText(time(ctx, p) + "   ·   " + place(zone) + (h.isEmpty() ? "" : "   ·   " + h));
        when.setPadding(0, Math.round(16 * dp), 0, 0);
        col.addView(when);

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        f.addView(col, clp);

        TextView hint = text(ctx, font, 12, 400, 0x80FFFFFF);
        hint.setText(R.string.prayer_dismiss);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        hlp.bottomMargin = Math.round(36 * dp);
        f.addView(hint, hlp);
        return f;
    }

    // ---- banner, over other apps -------------------------------------------------------------------

    private static void showBanner(Context ctx, String eyebrow, String title, String detail) {
        WindowManager wm = ctx.getSystemService(WindowManager.class);
        if (wm == null) return;
        dismissBanner(wm);
        float dp = ctx.getResources().getDisplayMetrics().density;
        Typeface font = font(ctx);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xF2142036, 0xF20A0F1A});
        bg.setCornerRadius(22 * dp);
        bg.setStroke(Math.max(1, Math.round(dp)), 0x66E8C27A);
        card.setBackground(bg);
        card.setElevation(12 * dp);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Math.round(20 * dp);
        row.setPadding(pad, pad, Math.round(28 * dp), Math.round(18 * dp));
        ImageView moon = new ImageView(ctx);
        moon.setImageBitmap(crescent(Math.round(48 * dp), GOLD));
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(Math.round(48 * dp), Math.round(48 * dp));
        mlp.rightMargin = Math.round(18 * dp);
        row.addView(moon, mlp);

        LinearLayout words = new LinearLayout(ctx);
        words.setOrientation(LinearLayout.VERTICAL);
        TextView now = text(ctx, font, 11, 600, GOLD);
        now.setText(eyebrow);
        now.setAllCaps(true);
        now.setLetterSpacing(0.24f);
        words.addView(now);
        TextView name = text(ctx, font, 32, 500, 0xFFFFFFFF);
        name.setText(title);
        name.setPadding(0, Math.round(6 * dp), 0, Math.round(6 * dp));
        words.addView(name);
        TextView when = text(ctx, font, 13, 400, 0xB3FFFFFF);
        when.setText(detail);
        words.addView(when);
        row.addView(words);
        card.addView(row);

        // A thin gold line that runs down over the minute the banner stays.
        View line = new View(ctx);
        line.setBackgroundColor(0xCCE8C27A);
        line.setPivotX(0f);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(2, Math.round(2 * dp)));
        llp.leftMargin = Math.round(22 * dp);
        llp.rightMargin = Math.round(22 * dp);
        llp.bottomMargin = Math.round(14 * dp);
        card.addView(line, llp);

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.x = Math.round(40 * dp);
        lp.y = Math.round(36 * dp);
        try {
            wm.addView(card, lp);
        } catch (Exception e) {
            Log.w("TvHome.Prayer", "banner not shown", e);
            return;
        }
        banner = card;
        card.setAlpha(0f);
        card.setTranslationX(60 * dp);
        card.animate().alpha(1f).translationX(0f).setDuration(450).setInterpolator(new DecelerateInterpolator(2f)).start();
        line.animate().scaleX(0f).setDuration(BANNER_MS).setInterpolator(null).start();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (banner != card) return;
            card.animate().alpha(0f).translationX(40 * dp).setDuration(300).withEndAction(() -> dismissBanner(wm)).start();
        }, BANNER_MS);
    }

    private static void dismissBanner(WindowManager wm) {
        if (banner == null) return;
        try {
            wm.removeView(banner);
        } catch (Exception ignored) {
        }
        banner = null;
    }

    // ---- today's timetable, opened from the chip on Home --------------------------------------------

    /**
     * The day's timetable as a card over a dimmed Home: Imsak to Isyak, the times gone faded, the
     * next prayer in gold with how long until it. {@code day} is one day from PrayerTimes.day().
     */
    static View schedule(Context ctx, java.util.List<PrayerTimes.Prayer> day, java.time.ZonedDateTime now,
                         String zone, boolean tomorrow) {
        float dp = ctx.getResources().getDisplayMetrics().density;
        Typeface font = font(ctx);
        FrameLayout f = new FrameLayout(ctx);
        f.setBackgroundColor(0xB3020306);
        f.setClickable(true);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(36 * dp);
        card.setPadding(pad, Math.round(24 * dp), pad, Math.round(20 * dp));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xF5121C30, 0xF5090E1A});
        bg.setCornerRadius(28 * dp);
        bg.setStroke(Math.max(1, Math.round(dp)), 0x40E8C27A);
        card.setBackground(bg);
        card.setElevation(24 * dp);

        // Header: the crescent, "Waktu Solat", and the day in both calendars.
        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView moon = new ImageView(ctx);
        moon.setImageBitmap(crescent(Math.round(44 * dp), GOLD));
        head.addView(moon, new LinearLayout.LayoutParams(Math.round(44 * dp), Math.round(44 * dp)));
        LinearLayout titles = new LinearLayout(ctx);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(Math.round(16 * dp), 0, 0, 0);
        TextView title = text(ctx, font, 26, 600, 0xFFFFFFFF);
        title.setText(tomorrow ? ctx.getString(R.string.prayer_schedule) + "  ·  " + ctx.getString(R.string.prayer_tomorrow)
                : ctx.getString(R.string.prayer_schedule));
        titles.addView(title);
        java.time.LocalDate date = day.isEmpty() ? now.toLocalDate() : day.get(0).at.toLocalDate();
        String when = date.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy",
                new java.util.Locale("ms", "MY")));
        String hijri = day.isEmpty() ? "" : hijri(day.get(0).hijri);
        TextView sub = text(ctx, font, 14, 500, 0xB3FFFFFF);
        sub.setText(hijri.isEmpty() ? when : when + "  ·  " + hijri);
        sub.setPadding(0, Math.round(4 * dp), 0, 0);
        titles.addView(sub);
        head.addView(titles);
        card.addView(head);

        View line = new View(ctx);
        line.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, Math.round(dp)));
        llp.topMargin = Math.round(16 * dp);
        llp.bottomMargin = Math.round(8 * dp);
        card.addView(line, llp);

        // Imsak and Syuruk are listed, but the gold goes to the next prayer itself.
        PrayerTimes.Prayer next = null;
        for (PrayerTimes.Prayer p : day) {
            if (p.at.isAfter(now) && !PrayerTimes.marker(p)) {
                next = p;
                break;
            }
        }
        for (PrayerTimes.Prayer p : day) {
            boolean marker = PrayerTimes.marker(p);
            boolean gone = !p.at.isAfter(now);
            boolean isNext = p == next;
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            int rp = Math.round(18 * dp);
            int vp = Math.round((marker ? 6 : 9) * dp);
            row.setPadding(rp, vp, rp, vp);
            if (isNext) {
                GradientDrawable hl = new GradientDrawable();
                hl.setCornerRadius(16 * dp);
                hl.setColor(0x26E8C27A);
                hl.setStroke(Math.max(1, Math.round(dp)), 0x80E8C27A);
                row.setBackground(hl);
            }
            int ink = isNext ? GOLD : 0xFFFFFFFF;
            TextView name = text(ctx, font, marker ? 16 : 22, isNext ? 600 : 500, ink);
            name.setText(p.name);
            row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (isNext) {
                long mins = java.time.Duration.between(now, p.at).toMinutes() + 1;
                TextView in = text(ctx, font, 13, 600, 0xFF0B0E16);
                in.setText(mins >= 60
                        ? ctx.getString(R.string.prayer_in_hours, (int) (mins / 60), (int) (mins % 60))
                        : ctx.getString(R.string.prayer_in_minutes, (int) mins));
                in.setPadding(Math.round(10 * dp), Math.round(4 * dp), Math.round(10 * dp), Math.round(4 * dp));
                GradientDrawable pill = new GradientDrawable();
                pill.setCornerRadius(12 * dp);
                pill.setColor(GOLD);
                in.setBackground(pill);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                ilp.rightMargin = Math.round(18 * dp);
                row.addView(in, ilp);
            }
            TextView time = text(ctx, font, marker ? 16 : 22, isNext ? 600 : 400, ink);
            time.setText(time(ctx, p));
            row.addView(time);
            row.setAlpha(gone ? 0.38f : marker ? 0.7f : 1f);
            card.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        TextView foot = text(ctx, font, 12, 500, 0x80FFFFFF);
        foot.setText(ctx.getString(R.string.prayer_source, place(zone)));
        foot.setGravity(Gravity.CENTER_HORIZONTAL);
        foot.setPadding(0, Math.round(14 * dp), 0, 0);
        card.addView(foot, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        f.addView(card, new FrameLayout.LayoutParams(Math.round(540 * dp), ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER));
        return f;
    }
}
