package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.service.dreams.DreamService;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Screensaver: the places pictures full screen, drifting slowly closer, with the date and a large
 * frosted clock at the top, the way a Mac's lock screen shows them, and each picture's name, place
 * and photographer at the bottom. One picture in memory at a time; it fades to black between them.
 * Pick it in Settings, or: settings put secure screensaver_components com.gathin.tvhome/.PhotoDream
 */
public class PhotoDream extends DreamService {
    private static final long MIN_MS = 60_000L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private ImageView pic;
    private LinearLayout lock;
    private TextView name, where, credit;
    private List<File> pictures = new ArrayList<>();
    private int index;
    private long everyMs;
    private float dp;

    private final Runnable next = new Runnable() {
        @Override
        public void run() {
            show(index + 1);
            handler.postDelayed(this, everyMs);
        }
    };

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Config.localized(base));
    }

    @Override
    public void onAttachedToWindow() {
        super.onAttachedToWindow();
        setInteractive(false);
        setFullscreen(true);
        dp = getResources().getDisplayMetrics().density;
        Config cfg = Config.load(this);
        if (cfg.places) pictures = PlaceWallpapers.list(this);
        else if (!cfg.wallpapers.isEmpty()) pictures = cfg.wallpapers;
        else if (cfg.wallpaper != null) pictures = Collections.singletonList(cfg.wallpaper);
        everyMs = Math.max(MIN_MS, cfg.wallpaperIntervalMs);
        index = getSharedPreferences("console", MODE_PRIVATE).getInt("ambient_index", 0);
        Typeface font = PrayerAlert.font(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        pic = new ImageView(this);
        pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(pic, new FrameLayout.LayoutParams(-1, -1));
        View top = new View(this);
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x66000000, 0x00000000}));
        root.addView(top, new FrameLayout.LayoutParams(-1, Math.round(320 * dp)));
        View bottom = new View(this);
        bottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0x99000000, 0x00000000}));
        root.addView(bottom, new FrameLayout.LayoutParams(-1, Math.round(220 * dp), Gravity.BOTTOM));

        lock = new LinearLayout(this);
        lock.setOrientation(LinearLayout.VERTICAL);
        lock.setGravity(Gravity.CENTER_HORIZONTAL);
        TextClock d = new TextClock(this);
        style(d, font, 22, 600, 0xE6FFFFFF);
        d.setFormat12Hour("EEEE, d MMMM");
        d.setFormat24Hour("EEEE, d MMMM");
        d.setShadowLayer(12 * dp, 0, 0, 0x40000000);
        lock.addView(d);
        TextClock t = new TextClock(this);
        style(t, font, 180, 600, 0xFFFFFFFF);
        t.setFormat12Hour("h:mm");
        t.setFormat24Hour("HH:mm");
        t.setLetterSpacing(-0.035f);
        t.addOnLayoutChangeListener((v, l, tp, r, b, ol, ot, or, ob) -> {
            if (b - tp == ob - ot) return;
            ((TextView) v).getPaint().setShader(new LinearGradient(0, 0, 0, b - tp,
                    Color.argb(235, 255, 255, 255), Color.argb(140, 255, 255, 255), Shader.TileMode.CLAMP));
            v.invalidate();
        });
        lock.addView(t);
        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        llp.topMargin = Math.round(44 * dp);
        root.addView(lock, llp);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        name = new TextView(this);
        style(name, font, 24, 500, 0xFFFFFFFF);
        where = new TextView(this);
        style(where, font, 13, 500, 0xCCFFFFFF);
        where.setAllCaps(true);
        where.setLetterSpacing(0.2f);
        where.setPadding(0, Math.round(6 * dp), 0, 0);
        credit = new TextView(this);
        style(credit, font, 11, 400, 0x99FFFFFF);
        credit.setPadding(0, Math.round(6 * dp), 0, 0);
        info.addView(name);
        info.addView(where);
        info.addView(credit);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        ilp.leftMargin = Math.round(56 * dp);
        ilp.bottomMargin = Math.round(40 * dp);
        root.addView(info, ilp);
        setContentView(root);
    }

    private static void style(TextView t, Typeface font, float sp, int weight, int color) {
        t.setTypeface(font);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setFontVariationSettings("'wght' " + weight);
        t.setIncludeFontPadding(false);
    }

    @Override
    public void onDreamingStarted() {
        super.onDreamingStarted();
        // Android puts the process back in the TV's language on any configuration change; the
        // clock's day and month follow the default locale, so set the theme's again.
        Config.localized(getBaseContext());
        show(index);
        handler.postDelayed(next, everyMs);
    }

    /** Fades to black, swaps in picture {@code i}, fades back, and drifts the clock a little. */
    private void show(int i) {
        if (pictures.isEmpty()) return;
        index = Math.floorMod(i, pictures.size());
        getSharedPreferences("console", MODE_PRIVATE).edit().putInt("ambient_index", index).apply();
        final File file = pictures.get(index);
        final String[] about = PlaceWallpapers.describe(file);
        pic.animate().cancel();
        pic.animate().alpha(0f).setDuration(pic.getDrawable() == null ? 0 : 900).withEndAction(() -> {
            pic.setImageDrawable(null);   // let the last picture go before the next is decoded
            decoder.execute(() -> {
                Bitmap b = decode(file);
                handler.post(() -> {
                    if (b == null || pic == null) return;
                    pic.setImageBitmap(b);
                    name.setText(about != null ? about[0] : "");
                    where.setText(about != null && about.length > 2 ? about[2] : "");
                    credit.setText(PlaceWallpapers.credit(about));
                    // A slow push in over the picture's time on screen, and the clock a few pixels
                    // elsewhere each time so nothing stays in one place.
                    pic.setScaleX(1f);
                    pic.setScaleY(1f);
                    pic.animate().alpha(1f).setDuration(1400).withEndAction(() ->
                            pic.animate().scaleX(1.08f).scaleY(1.08f).setDuration(everyMs).setInterpolator(null).start()).start();
                    lock.setTranslationX((float) ((Math.random() * 2 - 1) * 12 * dp));
                    lock.setTranslationY((float) ((Math.random() * 2 - 1) * 8 * dp));
                });
            });
        }).start();
    }

    private Bitmap decode(File file) {
        try {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= dm.widthPixels && o.outHeight / (sample * 2) >= dm.heightPixels) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(file.getPath(), o);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    @Override
    public void onDreamingStopped() {
        handler.removeCallbacks(next);
        super.onDreamingStopped();
    }

    @Override
    public void onDetachedFromWindow() {
        handler.removeCallbacks(next);
        decoder.shutdownNow();
        if (pic != null) pic.setImageDrawable(null);
        super.onDetachedFromWindow();
    }
}
