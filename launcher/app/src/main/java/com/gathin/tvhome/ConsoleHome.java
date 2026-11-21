package com.gathin.tvhome;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.File;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The console layout ({@code "layout": "console"} in a theme): one row of app tiles at the top, the
 * focused tile grows and its colours fill the screen, its name large below with Open and App info,
 * and a row of cards at the bottom. After a while with no key pressed Home turns into an ambient
 * screen: the week's place picture full-screen with a large clock; any key brings the apps back.
 *
 * MainActivity hands its lifecycle to this class when the layout is on, so the classic layout's code
 * is untouched. Light on purpose: the backdrop is a 32×18 bitmap the GPU stretches, the place picture
 * is decoded off the main thread only while the ambient screen shows, and nothing runs while another
 * app is in front.
 */
final class ConsoleHome implements AppAdapter.TileListener {

    private static final long AMBIENT_AFTER_MS = 120_000L;
    private static final long MINUTE_MS = 60_000L;
    private static final float TILE_W_DP = 124f, ZOOM = 1.34f, GAP_DP = 14f, SIDE_DP = 48f;
    private static final String PREFS = "console", LAST = "last", AMBIENT_INDEX = "ambient_index";
    private static final DecelerateInterpolator EASE = new DecelerateInterpolator(1.6f);

    /** Home while it is in front, so a prayer alarm can announce itself full screen here. */
    static volatile ConsoleHome front;
    /** The next prayer, by the clock (prayer_zone), and the full-screen announcement while it shows. */
    private TextView prayerChip;
    private View prayerPanel;
    /** Today's timetable, opened with OK on the prayer chip. */
    private View scheduleModal;
    private final Runnable scheduleTimeout = this::closeSchedule;
    private final Runnable prayerTimeout = this::closePrayer;

    /** Static so focus comes back to the same app when Android recreates Home. */
    private static String focusedKey;
    private static volatile boolean placesRunning;

    private final Activity act;
    private final Config cfg;
    private final float dp;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final SharedPreferences prefs;
    private Typeface font;

    private FrameLayout root;
    private ImageView bgBack, bgFront;
    /** The week's place, blurred and dimmed, under the app's colours; and a soft light that drifts. */
    private ImageView photo, light;
    private String photoPath;
    private android.animation.ValueAnimator drift, lightTint;
    private int lightColor = 0xFF5A6CFF;
    private RecyclerView row;
    private AppAdapter adapter;
    private TextView eyebrow, title, greeting;
    /** Under the name: when the app was last opened; and the remote's keys, as small keycaps. */
    private TextView meta;
    /** Every app in a grid over Home: the remote's Apps button, or the All apps pill. */
    private FrameLayout gridPanel;
    private RecyclerView grid;
    private AppAdapter gridAdapter;
    private boolean gridOpen;
    private View gridRinged;
    private static final int GRID_COLUMNS = 6;
    /** Top right: the network chip and the round Settings button. */
    private View netCard, settingsCard;
    private TextView netValue;
    /** Bottom: the apps opened last, as small banners, and the name of the place behind Home. */
    private LinearLayout recentRow;
    private TextView recentLabel, placeValue;
    private static final String RECENT = "recent";
    private static final int RECENT_MAX = 5;
    private FrameLayout ambient;
    private ImageView ambientPic;
    private TextView ambientName, ambientWhere, ambientCredit;
    /** The photographer under the place's name (Commons pictures ask for it), the weather chip,
     *  the sleep timer chip, and the dimming layer for late at night ("night_mode"). */
    private TextView placeCredit, weatherChip, sleepLabel, dimLabel;
    private View night;

    private int focused;
    private int tileW, shift;
    /** Focus is on a tile, so the row is spread around the focused one. */
    private boolean rowActive;
    private boolean inAmbient;
    private int swallowUp = -1;
    /** Hold OK on an app: a small menu (Move, App info); then, moving, the app's place in the row. */
    private View tileMenu;
    private int movingPos = -1;
    /** Where focus goes back to when the menu closes: the tile it was opened from. */
    private View menuFrom;
    /** Apps hidden from the row (by key); the grid still has them. */
    private static final String HOME_HIDDEN = "home_hidden";
    /** The session playing (or paused) in another app, for the Recent row; null when none. */
    private android.media.session.MediaController nowPlaying;
    private android.animation.ObjectAnimator wiggle;
    private boolean hiddenSinceResume;
    private int ambientGen;

    private final IntentFilter packageFilter = new IntentFilter();
    private final BroadcastReceiver packageReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                    && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return;
            reloadApps();
        }
    };

    private final Runnable idle = this::enterAmbient;
    private final Runnable minuteTick = new Runnable() {
        @Override
        public void run() {
            updateGreeting();
            updateNetwork();
            updatePrayer();
            refreshPlaces();
            updateWeather();
            updateSleep();
            updateNight();
            updateDim();
            updateNowPlaying();
            handler.postDelayed(this, MINUTE_MS);
        }
    };
    private final Runnable cacheClean = new Runnable() {
        @Override
        public void run() {
            if (act.hasWindowFocus()) CacheCleaner.maybeRun(act, cfg.cacheCleanDays);
        }
    };
    private final Runnable ambientNext = new Runnable() {
        @Override
        public void run() {
            if (!inAmbient) return;
            showAmbientPicture(true);
            if (cfg.wallpaperIntervalMs > 0) handler.postDelayed(this, Math.max(30_000L, cfg.wallpaperIntervalMs));
        }
    };

    ConsoleHome(Activity act, Config cfg) {
        this.act = act;
        this.cfg = cfg;
        this.dp = act.getResources().getDisplayMetrics().density;
        this.prefs = act.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ---- building the screen ---------------------------------------------------------------------

    void create() {
        try {
            font = act.getResources().getFont(R.font.outfit);
        } catch (Exception e) {
            font = Typeface.DEFAULT;
        }
        root = new FrameLayout(act);
        root.setBackgroundColor(cfg.backgroundColor);
        root.setClipChildren(false);   // focused pills and cards grow past their rows' edges
        act.setContentView(root);
        int side = px(SIDE_DP);

        photo = new ImageView(act);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        photo.setColorFilter(0xFFC4C4C4, android.graphics.PorterDuff.Mode.MULTIPLY);
        root.addView(photo, match());
        bgBack = fullImage();
        bgFront = fullImage();
        root.addView(bgBack, match());
        root.addView(bgFront, match());
        // A soft round light in the app's colour, drifting slowly across the top right: one small
        // bitmap the GPU stretches and moves, so it costs no redraw of its own.
        light = new ImageView(act);
        light.setScaleType(ImageView.ScaleType.FIT_XY);
        light.setImageBitmap(radialSpot());
        light.setAlpha(0.4f);
        light.setColorFilter(lightColor, android.graphics.PorterDuff.Mode.MULTIPLY);
        int screenH = act.getResources().getDisplayMetrics().heightPixels;
        int screenW = act.getResources().getDisplayMetrics().widthPixels;
        int spot = Math.round(screenH * 1.5f);
        FrameLayout.LayoutParams lightLp = new FrameLayout.LayoutParams(spot, spot);
        lightLp.leftMargin = screenW - Math.round(spot * 0.62f);
        lightLp.topMargin = -Math.round(spot * 0.42f);
        root.addView(light, lightLp);
        View scrimLeft = new View(act);
        scrimLeft.setBackground(new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{0xCC05070C, 0x5505070C, 0x0005070C}));
        root.addView(scrimLeft, match());
        View scrimBottom = new View(act);
        scrimBottom.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x8005070C, 0x0005070C, 0x8005070C, 0xF205070C}));
        root.addView(scrimBottom, match());
        // Late at night ("night_mode") the picture and colours behind the apps go darker and warmer;
        // the apps and text in front stay as they are.
        night = new View(act);
        night.setBackgroundColor(0x660C0600);
        night.setAlpha(0f);
        root.addView(night, match());

        // The time, large and glassy behind everything else, the way a Mac's lock screen shows it.
        LinearLayout glassClock = new LinearLayout(act);
        glassClock.setOrientation(LinearLayout.VERTICAL);
        glassClock.setGravity(Gravity.END);
        TextClock glassDate = style(new TextClock(act), 17, 600, 0xBFFFFFFF);
        glassDate.setFormat12Hour("EEEE, d MMMM");
        glassDate.setFormat24Hour("EEEE, d MMMM");
        glassDate.setPadding(0, 0, px(10), 0);
        glassClock.addView(glassDate);
        glassClock.addView(glassTime(150, 0.62f, 0.16f));
        FrameLayout.LayoutParams gcLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        gcLp.rightMargin = side - px(8);
        gcLp.topMargin = px(214);
        root.addView(glassClock, gcLp);

        // Top bar: greeting on the left, prayer, network and settings on the right.
        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout left = new LinearLayout(act);
        left.setOrientation(LinearLayout.VERTICAL);
        greeting = style(new TextView(act), 20, 500, 0xFFFFFFFF);
        left.addView(greeting);
        if (!cfg.weatherAt().isEmpty() || !cfg.prayerZone.isEmpty()) {
            // Under the greeting, quietly: "6 Jamadilakhir 1448  ·  ☁ 26° · Hujan 12:00 PG".
            weatherChip = style(new TextView(act), 15, 500, 0xCCFFFFFF);
            weatherChip.setPadding(0, px(6), 0, 0);
            weatherChip.setShadowLayer(px(6), 0, 0, 0x66000000);
            weatherChip.setVisibility(View.GONE);
            left.addView(weatherChip);
        }
        top.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        buildTopIcons(top);
        FrameLayout.LayoutParams topLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.leftMargin = side;
        topLp.rightMargin = side;
        topLp.topMargin = px(26);
        root.addView(top, topLp);

        buildRow(side);
        buildHero(side);
        buildCards(side);
        buildAmbient(side);

        root.getViewTreeObserver().addOnGlobalFocusChangeListener((oldF, newF) -> {
            boolean onTile = newF != null && newF.getId() == R.id.card;
            if (onTile != rowActive) {
                rowActive = onTile;
                spreadRow(true);
            }
        });

        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        packageFilter.addDataScheme("package");
    }

    private void buildRow(int side) {
        tileW = px(TILE_W_DP);
        shift = Math.round(tileW * (ZOOM - 1f));
        row = new RecyclerView(act);
        row.setClipChildren(false);
        row.setClipToPadding(false);
        row.setOverScrollMode(View.OVER_SCROLL_NEVER);
        row.setHorizontalScrollBarEnabled(false);
        row.setItemAnimator(null);
        row.setHasFixedSize(true);
        row.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        int screenW = act.getResources().getDisplayMetrics().widthPixels;
        // A wide right padding lets even the last tile scroll to the row's start, so the focused tile
        // always sits in the same place.
        row.setPadding(side, px(16), Math.max(side, screenW - side - tileW - shift), px(10));
        row.setLayoutManager(new LinearLayoutManager(act, LinearLayoutManager.HORIZONTAL, false) {
            @Override
            public boolean requestChildRectangleOnScreen(@NonNull RecyclerView parent, @NonNull View child,
                                                         @NonNull Rect rect, boolean immediate,
                                                         boolean focusedChildVisible) {
                int dx = child.getLeft() - parent.getPaddingLeft();
                if (dx == 0) return false;
                if (immediate || cfg.reducedMotion) parent.scrollBy(dx, 0);
                else parent.smoothScrollBy(dx, 0);
                return true;
            }
        });
        row.addItemDecoration(new RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(@NonNull Rect out, @NonNull View view, @NonNull RecyclerView parent,
                                       @NonNull RecyclerView.State state) {
                out.right = px(GAP_DP);
            }
        });
        row.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View view) {
                place(view, false);
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View view) {
                view.animate().cancel();
            }
        });
        adapter = new AppAdapter(act, this, Integer.MAX_VALUE, cfg);
        adapter.useRow(tileW, ZOOM);
        adapter.exclude(homeHidden());
        row.setAdapter(adapter);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = px(80);
        root.addView(row, lp);
    }

    private void buildHero(int side) {
        LinearLayout hero = new LinearLayout(act);
        hero.setOrientation(LinearLayout.VERTICAL);
        eyebrow = style(new TextView(act), 12, 600, 0xB3FFFFFF);
        eyebrow.setAllCaps(true);
        eyebrow.setLetterSpacing(0.22f);
        eyebrow.setVisibility(View.GONE);
        title = style(new TextView(act), 54, 500, 0xFFFFFFFF);
        title.setLetterSpacing(-0.025f);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setMaxWidth(Math.round(act.getResources().getDisplayMetrics().widthPixels * 0.62f));
        title.setPadding(0, px(8), 0, px(10));
        title.setShadowLayer(px(16), 0, px(2), 0x66000000);
        meta = style(new TextView(act), 15, 400, 0xB3FFFFFF);
        meta.setVisibility(View.GONE);
        hero.addView(eyebrow);
        hero.addView(title);
        hero.addView(meta);

        // The remote's keys instead of buttons: OK opens, holding OK shows App info, Apps shows all.
        LinearLayout keys = new LinearLayout(act);
        keys.setOrientation(LinearLayout.HORIZONTAL);
        keys.setGravity(Gravity.CENTER_VERTICAL);
        keys.setPadding(0, px(18), 0, 0);
        addKeyHint(keys, act.getString(R.string.console_key_ok), act.getString(R.string.console_open));
        addKeyHint(keys, act.getString(R.string.console_key_hold), act.getString(R.string.console_options));
        addKeyHint(keys, act.getString(R.string.console_key_apps), act.getString(R.string.console_all_apps));
        hero.addView(keys);

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = side;
        lp.topMargin = px(222);
        root.addView(hero, lp);
    }

    /** A keycap ("OK") and what it does ("Open"), quiet enough to read past. */
    private void addKeyHint(LinearLayout parent, String key, String does) {
        TextView cap = style(new TextView(act), 11, 600, 0xE6FFFFFF);
        cap.setText(key);
        cap.setAllCaps(true);
        cap.setLetterSpacing(0.08f);
        cap.setGravity(Gravity.CENTER);
        cap.setMinWidth(px(30));
        cap.setPadding(px(7), px(4), px(7), px(4));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(6));
        bg.setColor(0x1AFFFFFF);
        bg.setStroke(Math.max(1, px(1)), 0x59FFFFFF);
        cap.setBackground(bg);
        parent.addView(cap);
        TextView label = style(new TextView(act), 13, 400, 0x99FFFFFF);
        label.setText(does);
        label.setPadding(px(8), 0, px(22), 0);
        parent.addView(label);
    }

    /** Network chip and Settings, beside the clock, the way Google TV keeps them out of the way. */
    private void buildTopIcons(LinearLayout top) {
        if (!cfg.prayerZone.isEmpty()) {
            prayerChip = style(new TextView(act), 13, 500, 0xFFFFFFFF);
            prayerChip.setGravity(Gravity.CENTER_VERTICAL);
            prayerChip.setPadding(px(12), 0, px(16), 0);
            android.graphics.drawable.BitmapDrawable moon = new android.graphics.drawable.BitmapDrawable(
                    act.getResources(), PrayerAlert.crescent(px(18), PrayerAlert.GOLD));
            moon.setBounds(0, 0, px(18), px(18));
            prayerChip.setCompoundDrawables(moon, null, null, null);
            prayerChip.setCompoundDrawablePadding(px(8));
            GradientDrawable pbg = new GradientDrawable();
            pbg.setCornerRadius(px(20));
            pbg.setColor(0x1FFFFFFF);
            pbg.setStroke(Math.max(1, px(1)), 0x40E8C27A);
            prayerChip.setBackground(pbg);
            prayerChip.setVisibility(View.GONE);
            prayerChip.setFocusable(true);
            prayerChip.setClickable(true);
            prayerChip.setOnClickListener(v -> openSchedule());
            prayerChip.setOnFocusChangeListener((v, has) -> {
                GradientDrawable b = new GradientDrawable();
                b.setCornerRadius(px(20));
                if (has) {
                    b.setColor(PrayerAlert.GOLD);
                } else {
                    b.setColor(0x1FFFFFFF);
                    b.setStroke(Math.max(1, px(1)), 0x40E8C27A);
                }
                v.setBackground(b);
                prayerChip.setTextColor(has ? 0xFF0B0E16 : 0xFFFFFFFF);
                prayerChip.getCompoundDrawables()[0].setColorFilter(has ? 0xFF0B0E16 : PrayerAlert.GOLD,
                        android.graphics.PorterDuff.Mode.SRC_IN);
                float sc = has ? 1.06f : 1f;
                v.animate().cancel();
                v.animate().scaleX(sc).scaleY(sc).setDuration(cfg.reducedMotion ? 0 : 150).setInterpolator(EASE).start();
            });
            prayerChip.setOnKeyListener((v, code, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                switch (code) {
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        focusTile(focused);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        netCard.requestFocus();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        return true;
                    default:
                        return false;
                }
            });
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40));
            plp.rightMargin = px(10);
            top.addView(prayerChip, plp);
        }
        LinearLayout net = new LinearLayout(act);
        net.setOrientation(LinearLayout.HORIZONTAL);
        net.setGravity(Gravity.CENTER_VERTICAL);
        net.setPadding(px(14), 0, px(16), 0);
        ImageView wifi = new ImageView(act);
        wifi.setImageResource(R.drawable.ic_wifi);
        net.addView(wifi, new LinearLayout.LayoutParams(px(18), px(18)));
        netValue = style(new TextView(act), 13, 500, 0xFFFFFFFF);
        netValue.setSingleLine(true);
        netValue.setEllipsize(TextUtils.TruncateAt.END);
        netValue.setMaxWidth(px(170));
        netValue.setPadding(px(8), 0, 0, 0);
        net.addView(netValue);
        net.setFocusable(true);
        net.setClickable(true);
        netCard = net;

        ImageView gear = new ImageView(act);
        gear.setImageResource(R.drawable.ic_settings);
        gear.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        gear.setPadding(px(10), px(10), px(10), px(10));
        gear.setFocusable(true);
        gear.setClickable(true);
        gear.setContentDescription(act.getString(R.string.settings));
        settingsCard = gear;

        LinearLayout sleep = new LinearLayout(act);
        sleep.setGravity(Gravity.CENTER_VERTICAL);
        sleep.setPadding(px(14), 0, px(16), 0);
        sleepLabel = style(new TextView(act), 13, 500, 0xFFFFFFFF);
        sleep.addView(sleepLabel);
        sleep.setFocusable(true);
        sleep.setClickable(true);
        sleep.setOnClickListener(v -> {
            SleepTimer.set(act, SleepTimer.nextStep(act));
            updateSleep();
        });

        LinearLayout dim = new LinearLayout(act);
        dim.setGravity(Gravity.CENTER_VERTICAL);
        dim.setPadding(px(14), 0, px(16), 0);
        dimLabel = style(new TextView(act), 13, 500, 0xFFFFFFFF);
        dim.addView(dimLabel);
        dim.setFocusable(true);
        dim.setClickable(true);
        dim.setOnClickListener(v -> {
            HomeKeyService.setDim(act, HomeKeyService.nextDim(act));
            updateDim();
        });

        // The house cameras: OK turns them on full screen; OK or Back there turns them off.
        LinearLayout cam = null;
        if (!cfg.cameras().isEmpty()) {
            cam = new LinearLayout(act);
            cam.setGravity(Gravity.CENTER_VERTICAL);
            cam.setPadding(px(14), 0, px(16), 0);
            TextView camLabel = style(new TextView(act), 13, 500, 0xFFFFFFFF);
            camLabel.setText("🏠  " + act.getString(R.string.camera_label));
            cam.addView(camLabel);
            cam.setFocusable(true);
            cam.setClickable(true);
            cam.setOnClickListener(v -> CameraActivity.toggle(act));
        }
        final View[] row = cam != null ? new View[]{cam, net, dim, sleep, gear} : new View[]{net, dim, sleep, gear};
        for (View v : row) {
            chipStyle(v, false);
            v.setOnFocusChangeListener((x, has) -> chipStyle(x, has));
        }
        net.setOnClickListener(v -> open(Settings.ACTION_WIFI_SETTINGS));
        gear.setOnClickListener(v -> open(Settings.ACTION_SETTINGS));
        View.OnKeyListener keys = (v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    focusTile(focused);
                    return true;
                case KeyEvent.KEYCODE_DPAD_UP:
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT: {
                    int at = java.util.Arrays.asList(row).indexOf(v);
                    if (at > 0) row[at - 1].requestFocus();
                    else if (prayerChip != null && prayerChip.getVisibility() == View.VISIBLE) prayerChip.requestFocus();
                    return true;
                }
                case KeyEvent.KEYCODE_DPAD_RIGHT: {
                    int at = java.util.Arrays.asList(row).indexOf(v);
                    if (at < row.length - 1) row[at + 1].requestFocus();
                    return true;
                }
                default:
                    return false;
            }
        };
        for (View v : row) v.setOnKeyListener(keys);

        LinearLayout.LayoutParams netLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40));
        netLp.rightMargin = px(10);
        if (cam != null) {
            LinearLayout.LayoutParams camLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40));
            camLp.rightMargin = px(10);
            top.addView(cam, top.indexOfChild(net) >= 0 ? top.indexOfChild(net) : top.getChildCount(), camLp);
        }
        top.addView(net, netLp);
        LinearLayout.LayoutParams dimLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40));
        dimLp.rightMargin = px(10);
        top.addView(dim, dimLp);
        LinearLayout.LayoutParams sleepLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(40));
        sleepLp.rightMargin = px(10);
        top.addView(sleep, sleepLp);
        LinearLayout.LayoutParams gearLp = new LinearLayout.LayoutParams(px(40), px(40));
        gearLp.rightMargin = px(22);
        top.addView(gear, gearLp);
    }

    /** Glass chips that turn white, with dark content, when focused. */
    private void chipStyle(View v, boolean has) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(px(20));
        if (has) {
            bg.setColor(0xFFFFFFFF);
        } else {
            bg.setColor(0x1FFFFFFF);
            bg.setStroke(Math.max(1, px(1)), 0x29FFFFFF);
        }
        v.setBackground(bg);
        int ink = has ? 0xFF0B0E16 : 0xFFFFFFFF;
        if (v instanceof ImageView) ((ImageView) v).setColorFilter(ink);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View c = g.getChildAt(i);
                if (c instanceof ImageView) ((ImageView) c).setColorFilter(ink);
                if (c instanceof TextView) ((TextView) c).setTextColor(ink);
            }
        }
        float sc = has ? 1.06f : 1f;
        v.animate().cancel();
        if (cfg.reducedMotion) {
            v.setScaleX(sc);
            v.setScaleY(sc);
        } else {
            v.animate().scaleX(sc).scaleY(sc).setDuration(150).setInterpolator(EASE).start();
        }
    }

    /** Bottom: "Recent" and the last apps opened as small banners; the place's name at the right. */
    private void buildCards(int side) {
        LinearLayout recent = new LinearLayout(act);
        recent.setOrientation(LinearLayout.VERTICAL);
        recent.setClipChildren(false);
        recentLabel = style(new TextView(act), 11, 600, 0x99FFFFFF);
        recentLabel.setText(R.string.console_recent);
        recentLabel.setAllCaps(true);
        recentLabel.setLetterSpacing(0.18f);
        recentLabel.setPadding(0, 0, 0, px(12));
        recent.addView(recentLabel);
        recentRow = new LinearLayout(act);
        recentRow.setOrientation(LinearLayout.HORIZONTAL);
        recentRow.setClipChildren(false);
        recent.addView(recentRow);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        lp.leftMargin = side;
        lp.bottomMargin = px(34);
        root.addView(recent, lp);

        LinearLayout about = new LinearLayout(act);
        about.setOrientation(LinearLayout.VERTICAL);
        about.setGravity(Gravity.END);
        placeValue = style(new TextView(act), 12, 500, 0xB3FFFFFF);
        placeValue.setLetterSpacing(0.04f);
        placeValue.setShadowLayer(px(6), 0, 0, 0x99000000);
        placeCredit = style(new TextView(act), 10, 400, 0x80FFFFFF);
        placeCredit.setShadowLayer(px(6), 0, 0, 0x99000000);
        placeCredit.setSingleLine(true);
        placeCredit.setEllipsize(TextUtils.TruncateAt.END);
        placeCredit.setMaxWidth(px(420));
        placeCredit.setPadding(0, px(5), 0, 0);
        about.addView(placeValue);
        about.addView(placeCredit);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
        plp.rightMargin = side;
        plp.bottomMargin = px(36);
        root.addView(about, plp);
    }

    /** The apps opened last, newest first (apps since removed are skipped), then All apps. */
    private void rebuildRecents() {
        recentRow.removeAllViews();
        String saved = prefs.getString(RECENT, prefs.getString(LAST, ""));
        int shown = 0;
        int w = px(132), h = AppAdapter.tileHeightPx(w);
        if (nowPlaying != null && nowPlaying.getMetadata() != null) {
            miniTile(nowPlayingTile(h), px(300), h);
            shown++;
        }
        for (String key : saved.split("\n")) {
            if (shown >= 3) break;   // three, so the row ends before the place's name at the right
            final int pos = adapter.positionOf(key.trim());
            if (key.trim().isEmpty() || pos < 0) continue;
            Drawable art = adapter.artAt(pos);
            ImageView tile = new ImageView(act);
            tile.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if (art != null && art.getConstantState() != null) tile.setImageDrawable(art.getConstantState().newDrawable().mutate());
            tile.setContentDescription(adapter.labelAt(pos));
            tile.setOnClickListener(v -> adapter.launchAt(pos));
            miniTile(tile, w, h);
            shown++;
        }
        recentLabel.setVisibility(shown > 0 ? View.VISIBLE : View.INVISIBLE);

        TextView all = style(new TextView(act), 13, 600, 0xFFFFFFFF);
        all.setText("⊞  " + act.getString(R.string.console_all_apps));
        all.setGravity(Gravity.CENTER);
        all.setOnClickListener(v -> openGrid());
        miniTile(all, w, h);
    }

    /** Recent tiles and All apps: rounded, glass behind, a white ring and a little lift on focus. */
    private void miniTile(View tile, int w, int h) {
        final float radius = AppAdapter.cornerRadius(w, dp);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x26FFFFFF);
        bg.setCornerRadius(radius);
        bg.setStroke(Math.max(1, px(1)), 0x1FFFFFFF);
        tile.setBackground(bg);
        tile.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        tile.setClipToOutline(true);
        tile.setFocusable(true);
        tile.setClickable(true);
        tile.setAlpha(0.85f);
        tile.setOnFocusChangeListener((v, has) -> {
            if (has) {
                GradientDrawable ring = new GradientDrawable();
                ring.setCornerRadius(radius);
                ring.setStroke(px(2), 0xFFFFFFFF);
                v.setForeground(ring);
            } else {
                v.setForeground(null);
            }
            float sc = has ? 1.08f : 1f;
            v.animate().cancel();
            v.animate().scaleX(sc).scaleY(sc).alpha(has ? 1f : 0.85f)
                    .setDuration(cfg.reducedMotion ? 0 : 160).setInterpolator(EASE).start();
        });
        final int at = recentRow.getChildCount();
        tile.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_UP:
                    focusTile(focused);
                    return true;
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (at > 0) recentRow.getChildAt(at - 1).requestFocus();
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (at < recentRow.getChildCount() - 1) recentRow.getChildAt(at + 1).requestFocus();
                    return true;
                default:
                    return false;
            }
        });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(w, h);
        tlp.rightMargin = px(14);
        recentRow.addView(tile, tlp);
    }

    private void addRecent(String key) {
        if (key == null) return;
        List<String> keys = new ArrayList<>();
        keys.add(key);
        for (String k : prefs.getString(RECENT, "").split("\n")) {
            if (!k.trim().isEmpty() && !k.equals(key) && keys.size() < RECENT_MAX) keys.add(k);
        }
        prefs.edit().putString(RECENT, TextUtils.join("\n", keys)).putString(LAST, key)
                .putLong("opened_" + key, System.currentTimeMillis()).apply();
    }

    /** Down from the row: the first recent app, or All apps. */
    private void focusRecent() {
        if (recentRow.getChildCount() > 0) recentRow.getChildAt(0).requestFocus();
    }

    private void buildAmbient(int side) {
        ambient = new FrameLayout(act);
        ambient.setBackgroundColor(0xFF000000);
        ambient.setAlpha(0f);
        ambient.setVisibility(View.GONE);
        ambientPic = new ImageView(act);
        ambientPic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        ambient.addView(ambientPic, match());
        View scrim = new View(act);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x00000000, 0x00000000, 0x66000000, 0xCC000000}));
        ambient.addView(scrim, match());
        View topShade = new View(act);
        topShade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x59000000, 0x00000000}));
        ambient.addView(topShade, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(300)));
        LinearLayout lock = new LinearLayout(act);
        lock.setOrientation(LinearLayout.VERTICAL);
        lock.setGravity(Gravity.CENTER_HORIZONTAL);
        TextClock lockDate = style(new TextClock(act), 22, 600, 0xE6FFFFFF);
        lockDate.setFormat12Hour("EEEE, d MMMM");
        lockDate.setFormat24Hour("EEEE, d MMMM");
        lockDate.setShadowLayer(px(12), 0, 0, 0x40000000);
        lock.addView(lockDate);
        lock.addView(glassTime(180, 0.92f, 0.55f));
        FrameLayout.LayoutParams lockLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        lockLp.topMargin = px(48);
        ambient.addView(lock, lockLp);
        LinearLayout info = new LinearLayout(act);
        info.setOrientation(LinearLayout.VERTICAL);
        ambientName = style(new TextView(act), 26, 400, 0xFFFFFFFF);
        ambientName.setPadding(0, px(10), 0, px(6));
        ambientWhere = style(new TextView(act), 13, 500, 0xCCFFFFFF);
        ambientWhere.setAllCaps(true);
        ambientWhere.setLetterSpacing(0.2f);
        info.addView(ambientName);
        info.addView(ambientWhere);
        ambientCredit = style(new TextView(act), 11, 400, 0x99FFFFFF);
        ambientCredit.setPadding(0, px(8), 0, 0);
        info.addView(ambientCredit);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.START);
        lp.leftMargin = side;
        lp.bottomMargin = px(44);
        ambient.addView(info, lp);
        root.addView(ambient, match());
    }

    // ---- the row ---------------------------------------------------------------------------------

    @Override
    public void onTileFocused(int position, View card) {
        focused = position;
        focusedKey = adapter.keyAt(position);
        rowActive = true;
        spreadRow(true);
        showApp(position);
    }

    @Override
    public boolean onTileVerticalKey(int position, int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_DPAD_DOWN:
                focusRecent();
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                (netCard.getVisibility() == View.VISIBLE ? netCard : settingsCard).requestFocus();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (position > 0) focusTile(position - 1);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (position < adapter.getItemCount() - 1) focusTile(position + 1);
                return true;
            default:
                return false;
        }
    }

    @Override
    public boolean onTileHeld(int position, View card) {
        if (movingPos >= 0 || tileMenu != null || !adapter.canMove(position)) return false;
        openTileMenu(position);
        return true;
    }

    // ---- arranging the row -----------------------------------------------------------------------

    private void openTileMenu(final int position) {
        final String key = adapter.keyAt(position);
        openMenu(adapter.labelAt(position),
                new String[]{"↔   " + act.getString(R.string.tile_move),
                        "⊘   " + act.getString(R.string.menu_hide),
                        "ⓘ   " + act.getString(R.string.tile_app_info)},
                new Runnable[]{() -> startMove(position), () -> setHidden(key, true),
                        () -> adapter.openAppInfo(position)});
    }

    /** A small card of choices over a dimmed Home: Up and Down pick, OK chooses, Back closes. */
    private void openMenu(String title, String[] items, final Runnable[] actions) {
        menuFrom = act.getCurrentFocus();
        FrameLayout f = new FrameLayout(act);
        f.setBackgroundColor(0x99020306);
        f.setClickable(true);
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(px(14), px(18), px(14), px(14));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xF51A2133, 0xF50C1019});
        bg.setCornerRadius(px(24));
        bg.setStroke(Math.max(1, px(1)), 0x33FFFFFF);
        card.setBackground(bg);
        TextView name = style(new TextView(act), 13, 600, 0x99FFFFFF);
        name.setText(title);
        name.setAllCaps(true);
        name.setLetterSpacing(0.16f);
        name.setPadding(px(14), 0, px(14), px(10));
        card.addView(name);
        final TextView[] rows = new TextView[items.length];
        for (int i = 0; i < items.length; i++) {
            final int at = i;
            rows[i] = menuRow(items[i]);
            rows[i].setOnClickListener(v -> {
                closeTileMenu(false);
                actions[at].run();
            });
            rows[i].setOnKeyListener((v, code, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                switch (code) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                        if (at > 0) rows[at - 1].requestFocus();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        if (at < rows.length - 1) rows[at + 1].requestFocus();
                        return true;
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        return true;
                    default:
                        return false;
                }
            });
            card.addView(rows[i]);
        }
        f.addView(card, new FrameLayout.LayoutParams(px(320), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        tileMenu = f;
        root.addView(f, match());
        f.setAlpha(0f);
        f.animate().alpha(1f).setDuration(cfg.reducedMotion ? 0 : 180).start();
        rows[0].requestFocus();
    }

    // ---- hiding apps from the row --------------------------------------------------------------------

    private java.util.Set<String> homeHidden() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String k : prefs.getString(HOME_HIDDEN, "").split("\n")) if (!k.trim().isEmpty()) out.add(k.trim());
        return out;
    }

    /** Takes an app off the row, or puts it back at its end; the grid keeps every app either way. */
    private void setHidden(String key, boolean hide) {
        if (key == null) return;
        java.util.Set<String> keys = homeHidden();
        if (hide) keys.add(key);
        else keys.remove(key);
        prefs.edit().putString(HOME_HIDDEN, TextUtils.join("\n", keys)).apply();
        adapter.exclude(keys);
        reloadApps();
        if (!gridOpen) focusTile(Math.min(focused, adapter.getItemCount() - 1));
    }

    private TextView menuRow(String text) {
        TextView t = style(new TextView(act), 18, 500, 0xFFFFFFFF);
        t.setText(text);
        t.setPadding(px(16), px(12), px(16), px(12));
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnFocusChangeListener((v, has) -> {
            GradientDrawable b = new GradientDrawable();
            b.setCornerRadius(px(14));
            b.setColor(has ? 0xFFFFFFFF : 0x00000000);
            v.setBackground(b);
            ((TextView) v).setTextColor(has ? 0xFF0B0E16 : 0xFFFFFFFF);
        });
        return t;
    }

    private void closeTileMenu(boolean refocus) {
        final View menu = tileMenu;
        if (menu == null) return;
        tileMenu = null;
        root.removeView(menu);
        View from = menuFrom;
        menuFrom = null;
        if (!refocus) return;
        if (from != null && from.isAttachedToWindow()) from.requestFocus();
        else focusTile(focused);
    }

    /** Lifts the app: it tilts to and fro while Left and Right carry it along the row. */
    private void startMove(int position) {
        movingPos = position;
        focusTile(position);
        eyebrow.setText(act.getString(R.string.tile_move));
        eyebrow.setVisibility(View.VISIBLE);
        meta.setText(R.string.console_move_hint);
        meta.setVisibility(View.VISIBLE);
        row.post(this::wiggleMoving);
    }

    private void wiggleMoving() {
        if (wiggle != null) wiggle.cancel();
        RecyclerView.ViewHolder vh = row.findViewHolderForAdapterPosition(movingPos);
        if (vh == null || movingPos < 0) return;
        View card = vh.itemView.findViewById(R.id.card);
        if (cfg.reducedMotion) return;
        wiggle = android.animation.ObjectAnimator.ofFloat(card, View.ROTATION, -2f, 2f);
        wiggle.setDuration(130);
        wiggle.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        wiggle.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        wiggle.start();
    }

    private void moveBy(int step) {
        int to = movingPos + step;
        if (to < 0 || to > adapter.lastMovable() || !adapter.move(movingPos, to)) return;
        movingPos = to;
        row.post(() -> {
            focusTile(movingPos);
            wiggleMoving();
        });
    }

    /** Puts the app down where it is; the adapter kept the order as it moved. */
    private void endMove() {
        if (movingPos < 0) return;
        if (wiggle != null) {
            wiggle.cancel();
            Object target = wiggle.getTarget();
            if (target instanceof View) ((View) target).setRotation(0f);
        }
        wiggle = null;
        int at = movingPos;
        movingPos = -1;
        focused = at;
        focusedKey = adapter.keyAt(at);
        showApp(at);
        if (gridAdapter != null) {
            gridAdapter.readOrder();
            gridAdapter.reload(Collections.emptyList());
        }
    }

    @Override
    public void onTileLaunched(int position) {
        addRecent(adapter.keyAt(position));
    }

    private void spreadRow(boolean animate) {
        for (int i = 0; i < row.getChildCount(); i++) place(row.getChildAt(i), animate);
    }

    /** Tiles after the focused one move aside for it; tiles before it fade, as they scroll off. */
    private void place(View item, boolean animate) {
        int pos = row.getChildAdapterPosition(item);
        if (pos == RecyclerView.NO_POSITION) return;
        float tx = rowActive && pos > focused ? shift : 0f;
        float a = pos < focused ? 0.3f : (pos == focused || !rowActive ? 1f : 0.82f);
        item.animate().cancel();
        if (animate && !cfg.reducedMotion) {
            item.animate().translationX(tx).alpha(a).setDuration(240).setInterpolator(EASE).start();
        } else {
            item.setTranslationX(tx);
            item.setAlpha(a);
        }
        View card = item.findViewById(R.id.card);
        if (card == null) return;
        if (pos == focused && rowActive) {
            if (!(card.getForeground() instanceof GradientDrawable)) {
                GradientDrawable ring = new GradientDrawable();
                ring.setCornerRadius(AppAdapter.cornerRadius(tileW, dp));
                ring.setStroke(px(2), 0xFFFFFFFF);
                card.setForeground(ring);
            }
        } else if (card.getForeground() != null) {
            card.setForeground(null);
        }
    }

    private void focusTile(int position) {
        int count = adapter.getItemCount();
        if (count == 0) {
            settingsCard.requestFocus();
            return;
        }
        final int pos = Math.max(0, Math.min(position, count - 1));
        RecyclerView.ViewHolder vh = row.findViewHolderForAdapterPosition(pos);
        if (vh != null) {
            View card = vh.itemView.findViewById(R.id.card);
            if (card.isFocused()) onTileFocused(pos, card);
            else card.requestFocus();
            return;
        }
        ((LinearLayoutManager) row.getLayoutManager()).scrollToPositionWithOffset(pos, 0);
        row.post(() -> {
            RecyclerView.ViewHolder h = row.findViewHolderForAdapterPosition(pos);
            if (h != null) h.itemView.findViewById(R.id.card).requestFocus();
        });
    }

    private void showApp(int position) {
        String label = adapter.labelAt(position);
        String key = focusedKey;
        String kind = category(key);
        long opened = key != null ? prefs.getLong("opened_" + key, 0) : 0;
        String when = opened > 0 ? act.getString(R.string.console_opened, ago(opened)) : "";
        title.animate().cancel();
        Runnable swap = () -> {
            title.setText(label);
            title.setTextSize(label.length() > 18 ? 38 : 54);
            String top = kind;
            eyebrow.setText(top);
            eyebrow.setVisibility(top != null ? View.VISIBLE : View.GONE);
            meta.setText(when);
            meta.setVisibility(when.isEmpty() ? View.GONE : View.VISIBLE);
        };
        if (cfg.reducedMotion || title.getText().length() == 0) {
            swap.run();
            title.setAlpha(1f);
        } else {
            title.animate().alpha(0f).setDuration(90).withEndAction(() -> {
                swap.run();
                title.animate().alpha(1f).setDuration(180).start();
            }).start();
        }
        setBackdrop(position);
    }

    /** "5 min ago", "2 hours ago", "yesterday", "3 days ago", in the launcher's language. */
    private String ago(long at) {
        long mins = Math.max(0, (System.currentTimeMillis() - at) / 60_000L);
        if (mins < 1) return act.getString(R.string.console_ago_now);
        if (mins < 60) return act.getString(R.string.console_ago_min, (int) mins);
        int hours = (int) (mins / 60);
        if (hours < 24) return act.getResources().getQuantityString(R.plurals.console_ago_hours, hours, hours);
        int days = hours / 24;
        return act.getResources().getQuantityString(R.plurals.console_ago_days, days, days);
    }

    /** The kind of app Android files it under (Video, Games, Audio…), or null. */
    private String category(String key) {
        if (key == null || key.indexOf('/') < 0) return null;
        try {
            android.content.pm.ApplicationInfo ai = act.getPackageManager()
                    .getApplicationInfo(key.substring(0, key.indexOf('/')), 0);
            switch (ai.category) {
                case android.content.pm.ApplicationInfo.CATEGORY_GAME:
                    return act.getString(R.string.category_game);
                case android.content.pm.ApplicationInfo.CATEGORY_AUDIO:
                    return act.getString(R.string.category_audio);
                case android.content.pm.ApplicationInfo.CATEGORY_VIDEO:
                    return act.getString(R.string.category_video);
                case android.content.pm.ApplicationInfo.CATEGORY_IMAGE:
                    return act.getString(R.string.category_image);
                case android.content.pm.ApplicationInfo.CATEGORY_SOCIAL:
                    return act.getString(R.string.category_social);
                case android.content.pm.ApplicationInfo.CATEGORY_NEWS:
                    return act.getString(R.string.category_news);
                case android.content.pm.ApplicationInfo.CATEGORY_MAPS:
                    return act.getString(R.string.category_maps);
                case android.content.pm.ApplicationInfo.CATEGORY_PRODUCTIVITY:
                    return act.getString(R.string.category_productivity);
                default:
                    return null;
            }
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * The focused app's colours across the screen: its banner over its own vivid colour, drawn into
     * a tiny bitmap and softened, which the GPU stretches into a smooth full-screen wash.
     */
    private void setBackdrop(int position) {
        int color = adapter.ambientColorAt(position);
        Bitmap small = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(small);
        // Translucent, so the blurred place picture shows through the app's colours.
        c.drawColor((shade(color, 0.30f) & 0x00FFFFFF) | 0x48000000);
        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        glow.setShader(new RadialGradient(24, 4, 22, (shade(color, 0.95f) & 0x00FFFFFF) | 0x70000000, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, 32, 18, glow);
        Drawable art = adapter.artAt(position);
        Drawable copy = art != null && art.getConstantState() != null ? art.getConstantState().newDrawable().mutate() : null;
        if (copy != null) {
            copy.setBounds(12, 0, 32, 12);
            copy.setAlpha(60);
            copy.draw(c);
        }
        Bitmap soft = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(small, 8, 5, true), 32, 18, true);
        tintLight(shade(color, 1f));
        bgBack.setImageDrawable(bgFront.getDrawable());
        bgBack.setAlpha(1f);
        bgFront.setImageBitmap(soft);
        bgFront.animate().cancel();
        if (cfg.reducedMotion) {
            bgFront.setAlpha(1f);
        } else {
            bgFront.setAlpha(0f);
            bgFront.animate().alpha(1f).setDuration(450).start();
        }
    }

    /** A white disc fading to clear at its edge; the colour filter tints it. */
    private static Bitmap radialSpot() {
        Bitmap b = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(32, 32, 32, new int[]{0xFFFFFFFF, 0x66FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        new Canvas(b).drawRect(0, 0, 64, 64, p);
        return b;
    }

    private void tintLight(int to) {
        if (lightTint != null) lightTint.cancel();
        final int from = lightColor;
        lightColor = to;
        if (cfg.reducedMotion) {
            light.setColorFilter(to, android.graphics.PorterDuff.Mode.MULTIPLY);
            return;
        }
        lightTint = android.animation.ValueAnimator.ofObject(new android.animation.ArgbEvaluator(), from, to);
        lightTint.setDuration(600);
        lightTint.addUpdateListener(a -> light.setColorFilter((Integer) a.getAnimatedValue(),
                android.graphics.PorterDuff.Mode.MULTIPLY));
        lightTint.start();
    }

    /** The light wanders slowly while Home is in front, and stops when anything else is. */
    private void startDrift() {
        if (cfg.reducedMotion || drift != null) return;
        final int w = act.getResources().getDisplayMetrics().widthPixels;
        final int h = act.getResources().getDisplayMetrics().heightPixels;
        drift = android.animation.ValueAnimator.ofFloat(0f, 1f);
        drift.setDuration(16_000);
        drift.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        drift.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        drift.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        drift.addUpdateListener(a -> {
            float v = (float) a.getAnimatedValue();
            light.setTranslationX(-w * 0.22f * v);
            light.setTranslationY(h * 0.10f * (float) Math.sin(v * Math.PI));
            float s = 1f + 0.12f * v;
            light.setScaleX(s);
            light.setScaleY(s);
        });
        drift.start();
    }

    private void stopDrift() {
        if (drift != null) drift.cancel();
        drift = null;
    }

    /** The current place picture, softened by shrinking it, off the main thread. */
    private void loadPhoto() {
        List<File> pics = pictures();
        if (pics.isEmpty()) return;
        final File file = pics.get(Math.floorMod(prefs.getInt(AMBIENT_INDEX, 0), pics.size()));
        if (file.getPath().equals(photoPath)) return;
        photoPath = file.getPath();
        decoder.execute(() -> {
            Bitmap soft = null;
            try {
                android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
                o.inSampleSize = 4;
                Bitmap small = android.graphics.BitmapFactory.decodeFile(file.getPath(), o);
                if (small != null) {
                    // Soft, but still the place: a 320-pixel copy the GPU stretches to the screen.
                    soft = Bitmap.createScaledBitmap(small, 320, 180, true);
                    if (soft != small) small.recycle();
                }
            } catch (Exception | OutOfMemoryError ignored) {
            }
            final Bitmap ready = soft;
            handler.post(() -> {
                if (ready == null || act.isDestroyed()) return;
                photo.setImageBitmap(ready);
                if (!cfg.reducedMotion) {
                    photo.setAlpha(0f);
                    photo.animate().alpha(1f).setDuration(800).start();
                }
            });
        });
    }

    private static int shade(int color, float value) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[2] = Math.min(hsv[2], value);
        return Color.HSVToColor(hsv);
    }

    // ---- ambient screen --------------------------------------------------------------------------

    private List<File> pictures() {
        if (cfg.places) return PlaceWallpapers.list(act);
        if (!cfg.wallpapers.isEmpty()) return cfg.wallpapers;
        if (cfg.wallpaper != null) return Collections.singletonList(cfg.wallpaper);
        return new ArrayList<>();
    }

    private void enterAmbient() {
        if (inAmbient || !act.hasWindowFocus()) return;
        inAmbient = true;
        handler.removeCallbacks(idle);
        stopDrift();
        ambient.setVisibility(View.VISIBLE);
        ambient.animate().cancel();
        ambient.animate().alpha(1f).setDuration(cfg.reducedMotion ? 150 : 700).start();
        showAmbientPicture(false);
        if (cfg.wallpaperIntervalMs > 0) {
            handler.removeCallbacks(ambientNext);
            handler.postDelayed(ambientNext, Math.max(30_000L, cfg.wallpaperIntervalMs));
        }
    }

    private void exitAmbient() {
        if (!inAmbient) return;
        inAmbient = false;
        ambientGen++;
        handler.removeCallbacks(ambientNext);
        startDrift();
        ambient.animate().cancel();
        ambient.animate().alpha(0f).setDuration(cfg.reducedMotion ? 100 : 250).withEndAction(() -> {
            ambient.setVisibility(View.GONE);
            ambientPic.setImageDrawable(null);   // only one picture in memory, and only while it shows
        }).start();
        poke();
    }

    private void showAmbientPicture(boolean next) {
        List<File> pics = pictures();
        if (pics.isEmpty()) {
            ambientName.setText("");
            ambientWhere.setText("");
            ambientCredit.setText("");
            return;
        }
        int index = prefs.getInt(AMBIENT_INDEX, 0);
        if (next) index++;
        index = Math.floorMod(index, pics.size());
        prefs.edit().putInt(AMBIENT_INDEX, index).apply();
        final File file = pics.get(index);
        final int gen = ++ambientGen;
        String[] about = cfg.places ? PlaceWallpapers.describe(file) : null;
        decoder.execute(() -> {
            Bitmap bmp = decode(file);
            handler.post(() -> {
                if (act.isDestroyed() || !inAmbient || gen != ambientGen || bmp == null) return;
                ambientPic.setImageBitmap(bmp);
                ambientName.setText(about != null ? about[0] : "");
                ambientWhere.setText(about != null && about.length > 2 ? about[2] : "");
                ambientCredit.setText(PlaceWallpapers.credit(about));
            });
        });
    }

    /** Downsampled to the screen, without alpha: a 4K picture costs a 1080p bitmap at most. */
    private Bitmap decode(File file) {
        try {
            android.util.DisplayMetrics dm = act.getResources().getDisplayMetrics();
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(file.getPath(), o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= dm.widthPixels && o.outHeight / (sample * 2) >= dm.heightPixels) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return android.graphics.BitmapFactory.decodeFile(file.getPath(), o);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        }
    }

    private void poke() {
        handler.removeCallbacks(idle);
        if (!inAmbient) handler.postDelayed(idle, AMBIENT_AFTER_MS);
    }

    // ---- cards and top bar -----------------------------------------------------------------------

    private void updateGreeting() {
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        greeting.setText(h >= 5 && h < 12 ? R.string.console_good_morning
                : h >= 12 && h < 18 ? R.string.console_good_afternoon : R.string.console_good_evening);
    }

    private void updateLastCard() {
        rebuildRecents();
    }

    private void updatePlaceCard() {
        List<File> pics = pictures();
        String text = "";
        if (!pics.isEmpty() && cfg.places) {
            String[] about = PlaceWallpapers.describe(pics.get(Math.floorMod(prefs.getInt(AMBIENT_INDEX, 0), pics.size())));
            if (about != null) text = about.length > 2 && !about[2].isEmpty() ? about[0] + "  ·  " + about[2] : about[0];
        }
        placeValue.setText(text);
        placeCredit.setText(!pics.isEmpty() && cfg.places ? PlaceWallpapers.credit(PlaceWallpapers.describe(
                pics.get(Math.floorMod(prefs.getInt(AMBIENT_INDEX, 0), pics.size())))) : "");
    }

    private void updateNetwork() {
        String name = act.getString(R.string.offline);
        boolean vpn = false;
        try {
            ConnectivityManager cm = act.getSystemService(ConnectivityManager.class);
            if (cm != null) {
                for (Network n : cm.getAllNetworks()) {
                    NetworkCapabilities c = cm.getNetworkCapabilities(n);
                    if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) vpn = true;
                }
                Network active = cm.getActiveNetwork();
                NetworkCapabilities c = active != null ? cm.getNetworkCapabilities(active) : null;
                if (c != null) {
                    if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                        name = act.getString(R.string.ethernet);
                    } else {
                        name = act.getString(R.string.wifi);
                        WifiManager wm = act.getApplicationContext().getSystemService(WifiManager.class);
                        WifiInfo wi = wm != null ? wm.getConnectionInfo() : null;
                        String ssid = wi != null ? wi.getSSID() : null;
                        if (ssid != null && ssid.length() > 2 && !ssid.contains("unknown ssid")) {
                            name = ssid.startsWith("\"") && ssid.endsWith("\"") ? ssid.substring(1, ssid.length() - 1) : ssid;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        netValue.setText(vpn ? name + " · " + act.getString(R.string.vpn) : name);
    }

    private void open(String action) {
        try {
            act.startActivity(new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            try {
                act.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignored) {
            }
        }
    }

    private void refreshPlaces() {
        if (!cfg.places || placesRunning || !PlaceWallpapers.due(act)) return;
        placesRunning = true;
        Context app = act.getApplicationContext();
        new Thread(() -> {
            PlaceWallpapers.refresh(app);
            handler.post(() -> {
                placesRunning = false;
                if (!act.isDestroyed()) updatePlaceCard();
            });
        }, "place-wallpapers").start();
    }

    private void reloadApps() {
        boolean rebuilt = adapter.reload(Collections.emptyList());
        int count = adapter.getItemCount();
        updateLastCard();
        if (count == 0) {
            settingsCard.requestFocus();
            return;
        }
        int pos = adapter.positionOf(focusedKey);
        final int target = pos >= 0 ? pos : Math.min(focused, count - 1);
        View now = act.getCurrentFocus();
        if (now == null || (rebuilt && now.getId() == R.id.card)) {
            row.post(() -> focusTile(target));
        } else if (rebuilt) {
            focused = target;
            showApp(target);
        }
    }

    // ---- lifecycle, called by MainActivity --------------------------------------------------------

    void resume() {
        front = this;
        // Home shows the next place each time it comes back after a while.
        long now = System.currentTimeMillis();
        if (now - prefs.getLong("photo_at", 0) > Math.max(15 * MINUTE_MS, cfg.wallpaperIntervalMs)) {
            prefs.edit().putInt(AMBIENT_INDEX, prefs.getInt(AMBIENT_INDEX, 0) + 1).putLong("photo_at", now).apply();
        }
        PrayerAlert.fetchAzan(act, cfg);
        updateWeather();
        updateSleep();
        updateNight();
        updateDim();
        updateNowPlaying();
        if (!cfg.prayerZone.isEmpty()) {
            PrayerTimes.refreshIfDue(act, cfg.prayerZone, () -> {
                updatePrayer();
                PrayerTimes.schedule(act, cfg.prayerZone);
            });
            PrayerTimes.schedule(act, cfg.prayerZone);
            updatePrayer();
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            act.registerReceiver(packageReceiver, packageFilter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            act.registerReceiver(packageReceiver, packageFilter);
        }
        reloadApps();
        updateGreeting();
        updateNetwork();
        updatePlaceCard();
        refreshPlaces();
        handler.removeCallbacks(minuteTick);
        handler.postDelayed(minuteTick, MINUTE_MS);
        handler.removeCallbacks(cacheClean);
        handler.postDelayed(cacheClean, CacheCleaner.IDLE_MS);
        hiddenSinceResume = false;
        loadPhoto();
        startDrift();
        poke();
    }

    void pause() {
        if (front == this) front = null;
        stopDrift();
        act.unregisterReceiver(packageReceiver);
        handler.removeCallbacks(minuteTick);
        handler.removeCallbacks(idle);
        handler.removeCallbacks(ambientNext);
    }

    void stop() {
        hiddenSinceResume = true;
        handler.removeCallbacks(cacheClean);
        if (inAmbient) {
            inAmbient = false;
            ambientGen++;
            ambient.animate().cancel();
            ambient.setAlpha(0f);
            ambient.setVisibility(View.GONE);
            ambientPic.setImageDrawable(null);
        }
    }

    void destroy() {
        handler.removeCallbacksAndMessages(null);
        decoder.shutdownNow();
    }

    void trimMemory() {
        if (!inAmbient) ambientPic.setImageDrawable(null);
    }

    /** Home pressed on Home: back to the first app, or out of the ambient screen. */
    void newIntent(Intent intent) {
        if (intent == null || !intent.hasCategory(Intent.CATEGORY_HOME)) return;
        boolean allApps = intent.getBooleanExtra("all_apps", false);
        if (inAmbient) {
            exitAmbient();
            if (!allApps) return;
        }
        if (allApps) {
            if (gridOpen) closeGrid();
            else row.post(this::openGrid);
            return;
        }
        if (gridOpen) {
            closeGrid();
            return;
        }
        if (hiddenSinceResume) return;
        row.scrollToPosition(0);
        focusedKey = adapter.keyAt(0);
        row.post(() -> focusTile(0));
    }

    void back() {
        if (inAmbient) {
            exitAmbient();
            return;
        }
        if (gridOpen) {
            closeGrid();
            return;
        }
        View now = act.getCurrentFocus();
        if (now == null || now.getId() != R.id.card) focusTile(focused);
    }

    /** True when the key was used here: any key leaves the ambient screen, and is not passed on. */
    boolean dispatchKey(KeyEvent e) {
        int code = e.getKeyCode();
        if (code == swallowUp && e.getAction() == KeyEvent.ACTION_UP) {
            swallowUp = -1;
            return true;
        }
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE) return false;
        poke();
        if (tileMenu != null && code == KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == KeyEvent.ACTION_UP) closeTileMenu(true);
            return true;
        }
        if (movingPos >= 0) {
            boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
            switch (code) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    if (down) moveBy(-1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    if (down) moveBy(1);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_BACK:
                    if (!down) endMove();
                    return true;
                default:
                    return true;   // up and down wait until the app is put down
            }
        }
        if (scheduleModal != null) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                swallowUp = code;
                closeSchedule();
            }
            return true;
        }
        if (prayerPanel != null) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                swallowUp = code;
                closePrayer();
            }
            return true;
        }
        if (!inAmbient) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            swallowUp = code;
            exitAmbient();
        }
        return true;
    }

    // ---- prayer times ----------------------------------------------------------------------------

    /** The chip by the clock: the next prayer and its time, or how soon it is within the hour. */
    private void updatePrayer() {
        if (prayerChip == null) return;
        java.time.ZonedDateTime now = java.time.ZonedDateTime.now(PrayerTimes.MALAYSIA);
        PrayerTimes.Prayer p = PrayerTimes.next(PrayerTimes.all(act, cfg.prayerZone), now);
        if (p == null) {
            prayerChip.setVisibility(View.GONE);
            return;
        }
        String name = p.name;
        if (ramadan(p.hijri)) {
            if ("Maghrib".equals(p.name)) name = act.getString(R.string.prayer_iftar);
            if ("Subuh".equals(p.name)) {
                for (PrayerTimes.Prayer d : PrayerTimes.day(act, cfg.prayerZone, p.at.toLocalDate())) {
                    if ("Imsak".equals(d.name) && d.at.isAfter(now)) {
                        p = d;
                        name = d.name;
                    }
                }
            }
        }
        long mins = java.time.Duration.between(now, p.at).toMinutes() + 1;
        prayerChip.setText(mins <= 60 ? act.getString(R.string.prayer_in, name, (int) mins)
                : name + "  " + PrayerAlert.time(act, p));
        prayerChip.setVisibility(View.VISIBLE);
    }

    /** e-Solat's Hijri date ("1448-09-05") falls in Ramadan. */
    private static boolean ramadan(String hijri) {
        String[] parts = hijri != null ? hijri.split("-") : new String[0];
        return parts.length == 3 && "09".equals(parts[1]);
    }

    private void updateWeather() {
        if (weatherChip == null) return;
        Weather.refreshIfDue(act, cfg.weatherAt(), this::updateWeather);
        String weather = cfg.weatherAt().isEmpty() ? null : Weather.chip(act);
        String hijri = "";
        if (!cfg.prayerZone.isEmpty()) {
            List<PrayerTimes.Prayer> today = PrayerTimes.day(act, cfg.prayerZone,
                    java.time.LocalDate.now(PrayerTimes.MALAYSIA));
            if (!today.isEmpty()) hijri = PrayerAlert.hijri(today.get(0).hijri);
        }
        String text = hijri.isEmpty() ? weather : weather == null ? hijri : hijri + "    ·    " + weather;
        weatherChip.setText(text);
        weatherChip.setVisibility(text != null && !text.isEmpty() ? View.VISIBLE : View.GONE);
    }

    // ---- now playing -----------------------------------------------------------------------------

    /** What another app is playing or has paused, through MediaListener; none until it is enabled. */
    private void updateNowPlaying() {
        android.media.session.MediaController pick = null;
        try {
            android.media.session.MediaSessionManager msm = act.getSystemService(android.media.session.MediaSessionManager.class);
            List<android.media.session.MediaController> list = msm != null
                    ? msm.getActiveSessions(new android.content.ComponentName(act, MediaListener.class))
                    : Collections.emptyList();
            for (android.media.session.MediaController c : list) {
                android.media.session.PlaybackState st = c.getPlaybackState();
                android.media.MediaMetadata md = c.getMetadata();
                if (st == null || md == null || TextUtils.isEmpty(md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE))) continue;
                int s = st.getState();
                if (s == android.media.session.PlaybackState.STATE_PLAYING) {
                    pick = c;
                    break;
                }
                if (s == android.media.session.PlaybackState.STATE_PAUSED && pick == null) pick = c;
            }
        } catch (SecurityException e) {
            pick = null;   // the listener is not enabled
        }
        boolean changed = (pick == null) != (nowPlaying == null)
                || (pick != null && !sameMedia(pick, nowPlaying));
        nowPlaying = pick;
        if (changed && recentRow != null) rebuildRecents();
    }

    private static boolean sameMedia(android.media.session.MediaController a, android.media.session.MediaController b) {
        android.media.MediaMetadata ma = a.getMetadata(), mb = b.getMetadata();
        android.media.session.PlaybackState sa = a.getPlaybackState(), sb = b.getPlaybackState();
        return a.getPackageName().equals(b.getPackageName()) && ma != null && mb != null
                && TextUtils.equals(ma.getString(android.media.MediaMetadata.METADATA_KEY_TITLE),
                mb.getString(android.media.MediaMetadata.METADATA_KEY_TITLE))
                && sa != null && sb != null && sa.getState() == sb.getState();
    }

    /** The playing card: the art, "Sedang dimainkan", the title and artist; OK plays or pauses. */
    private View nowPlayingTile(int h) {
        final android.media.session.MediaController c = nowPlaying;
        android.media.MediaMetadata md = c.getMetadata();
        LinearLayout t = new LinearLayout(act);
        t.setOrientation(LinearLayout.HORIZONTAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        android.graphics.Bitmap art = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_ART);
        if (art == null) art = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (art == null) art = md.getBitmap(android.media.MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        ImageView pic = new ImageView(act);
        pic.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (art != null) pic.setImageBitmap(art);
        else pic.setBackgroundColor(0x33FFFFFF);
        t.addView(pic, new LinearLayout.LayoutParams(h, h));
        LinearLayout words = new LinearLayout(act);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(px(12), 0, px(10), 0);
        boolean playing = c.getPlaybackState() != null
                && c.getPlaybackState().getState() == android.media.session.PlaybackState.STATE_PLAYING;
        TextView label = style(new TextView(act), 9, 600, 0xB3FFFFFF);
        label.setText((playing ? "▶  " : "❚❚  ") + act.getString(R.string.now_playing));
        label.setAllCaps(true);
        label.setLetterSpacing(0.14f);
        TextView title = style(new TextView(act), 13, 600, 0xFFFFFFFF);
        title.setText(md.getString(android.media.MediaMetadata.METADATA_KEY_TITLE));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(0, px(4), 0, px(2));
        String by = md.getString(android.media.MediaMetadata.METADATA_KEY_ARTIST);
        if (TextUtils.isEmpty(by)) by = md.getString(android.media.MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE);
        TextView artist = style(new TextView(act), 11, 400, 0x99FFFFFF);
        artist.setText(by != null ? by : "");
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        words.addView(label);
        words.addView(title);
        words.addView(artist);
        t.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        t.setOnClickListener(v -> {
            android.media.session.PlaybackState st = c.getPlaybackState();
            if (st != null && st.getState() == android.media.session.PlaybackState.STATE_PLAYING) c.getTransportControls().pause();
            else c.getTransportControls().play();
            handler.postDelayed(this::updateNowPlaying, 600);
        });
        return t;
    }

    private void updateSleep() {
        if (sleepLabel == null) return;
        int left = SleepTimer.minutesLeft(act);
        sleepLabel.setText("💤  " + (left > 0 ? act.getString(R.string.sleep_left, left)
                : act.getString(R.string.sleep_label)));
    }

    /** The dimmer chip: "Malap", or how dark it is set. */
    private void updateDim() {
        if (dimLabel == null) return;
        int pct = HomeKeyService.dimLevel(act);
        dimLabel.setText("🌙  " + (pct > 0 ? pct + "%" : act.getString(R.string.dim_label)));
    }

    /** Home a little darker and warmer from 10 pm to 6 am ("night_mode"). */
    private void updateNight() {
        if (night == null) return;
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        boolean on = cfg.nightMode() && (h >= 22 || h < 6);
        float to = on ? 1f : 0f;
        if (night.getAlpha() == to) return;
        night.animate().cancel();
        night.animate().alpha(to).setDuration(cfg.reducedMotion ? 0 : 1500).start();
    }

    /** Full screen over Home when a prayer's time begins; any key, or three minutes, closes it. */
    void showPrayer(PrayerTimes.Prayer p, String zone) {
        handler.post(() -> {
            if (act.isDestroyed()) return;
            if (inAmbient) {
                inAmbient = false;
                ambientGen++;
                handler.removeCallbacks(ambientNext);
                ambient.animate().cancel();
                ambient.setAlpha(0f);
                ambient.setVisibility(View.GONE);
                ambientPic.setImageDrawable(null);
            }
            if (prayerPanel != null) root.removeView(prayerPanel);
            prayerPanel = PrayerAlert.fullScreen(act, p, zone);
            root.addView(prayerPanel, match());
            prayerPanel.setAlpha(0f);
            prayerPanel.animate().alpha(1f).setDuration(cfg.reducedMotion ? 150 : 900).start();
            handler.removeCallbacks(prayerTimeout);
            handler.postDelayed(prayerTimeout, 3 * MINUTE_MS);
            updatePrayer();
        });
    }

    /** Today's timetable over Home (tomorrow's once Isyak has passed); any key, or a minute, closes it. */
    private void openSchedule() {
        if (scheduleModal != null || prayerPanel != null) return;
        java.time.ZonedDateTime now = java.time.ZonedDateTime.now(PrayerTimes.MALAYSIA);
        List<PrayerTimes.Prayer> day = PrayerTimes.day(act, cfg.prayerZone, now.toLocalDate());
        boolean isTomorrow = false;
        if (day.isEmpty() || !day.get(day.size() - 1).at.isAfter(now)) {
            List<PrayerTimes.Prayer> tomorrow = PrayerTimes.day(act, cfg.prayerZone, now.toLocalDate().plusDays(1));
            if (!tomorrow.isEmpty()) {
                day = tomorrow;
                isTomorrow = true;
            }
        }
        if (day.isEmpty()) return;
        scheduleModal = PrayerAlert.schedule(act, day, now, cfg.prayerZone, isTomorrow);
        root.addView(scheduleModal, match());
        scheduleModal.setAlpha(0f);
        View card = ((ViewGroup) scheduleModal).getChildAt(0);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        int ms = cfg.reducedMotion ? 0 : 260;
        scheduleModal.animate().alpha(1f).setDuration(ms).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(ms).setInterpolator(EASE).start();
        handler.removeCallbacks(scheduleTimeout);
        handler.postDelayed(scheduleTimeout, MINUTE_MS);
    }

    private void closeSchedule() {
        handler.removeCallbacks(scheduleTimeout);
        final View modal = scheduleModal;
        if (modal == null) return;
        scheduleModal = null;
        modal.animate().cancel();
        modal.animate().alpha(0f).setDuration(cfg.reducedMotion ? 0 : 200)
                .withEndAction(() -> {
                    root.removeView(modal);
                    if (prayerChip != null) prayerChip.requestFocus();
                }).start();
    }

    private void closePrayer() {
        handler.removeCallbacks(prayerTimeout);
        PrayerAlert.stopAzan();
        final View panel = prayerPanel;
        if (panel == null) return;
        prayerPanel = null;
        panel.animate().cancel();
        panel.animate().alpha(0f).setDuration(cfg.reducedMotion ? 100 : 350)
                .withEndAction(() -> root.removeView(panel)).start();
        poke();
    }

    // ---- all apps grid ---------------------------------------------------------------------------

    /** Built on first use: a second adapter over the same apps, six to a row, names under each. */
    private void buildGrid() {
        gridPanel = new FrameLayout(act);
        gridPanel.setBackgroundColor(0xFA07090F);
        gridPanel.setClickable(true);
        gridPanel.setVisibility(View.GONE);
        int side = px(SIDE_DP);
        TextView heading = style(new TextView(act), 26, 500, 0xFFFFFFFF);
        heading.setText(R.string.console_all_apps);
        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.leftMargin = side;
        hLp.topMargin = px(30);
        gridPanel.addView(heading, hLp);
        TextView hint = style(new TextView(act), 12, 400, 0x99FFFFFF);
        hint.setText(R.string.console_grid_hint);
        FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.TOP);
        tLp.rightMargin = side;
        tLp.topMargin = px(40);
        gridPanel.addView(hint, tLp);

        grid = new RecyclerView(act);
        grid.setClipChildren(false);
        grid.setClipToPadding(false);
        grid.setOverScrollMode(View.OVER_SCROLL_NEVER);
        grid.setVerticalScrollBarEnabled(false);
        grid.setItemAnimator(null);
        grid.setPadding(side - px(8), px(8), side - px(8), px(40));
        grid.setLayoutManager(new androidx.recyclerview.widget.GridLayoutManager(act, GRID_COLUMNS));
        gridAdapter = new AppAdapter(act, new AppAdapter.TileListener() {
            @Override
            public void onTileFocused(int position, View card) {
                if (gridRinged != null && gridRinged != card) gridRinged.setForeground(null);
                GradientDrawable ring = new GradientDrawable();
                ring.setCornerRadius(AppAdapter.cornerRadius(card.getWidth(), dp));
                ring.setStroke(px(2), 0xFFFFFFFF);
                card.setForeground(ring);
                gridRinged = card;
            }

            @Override
            public boolean onTileVerticalKey(int position, int keyCode) {
                int count = gridAdapter.getItemCount();
                int col = position % GRID_COLUMNS;
                switch (keyCode) {
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                        return col == 0;
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                        return col == GRID_COLUMNS - 1 || position == count - 1;
                    case KeyEvent.KEYCODE_DPAD_UP:
                        if (position >= GRID_COLUMNS) focusGridTile(position - GRID_COLUMNS);
                        return true;
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                        int lastRow = (count - 1) / GRID_COLUMNS;
                        if (position / GRID_COLUMNS < lastRow) focusGridTile(Math.min(position + GRID_COLUMNS, count - 1));
                        return true;
                    default:
                        return false;
                }
            }

            @Override
            public boolean onTileHeld(int position, View card) {
                final String key = gridAdapter.keyAt(position);
                if (key == null || tileMenu != null) return false;
                final boolean hidden = homeHidden().contains(key);
                openMenu(gridAdapter.labelAt(position),
                        new String[]{(hidden ? "⊕   " + act.getString(R.string.menu_show) : "⊘   " + act.getString(R.string.menu_hide)),
                                "ⓘ   " + act.getString(R.string.tile_app_info)},
                        new Runnable[]{() -> {
                            setHidden(key, !hidden);
                            if (card.isAttachedToWindow()) card.requestFocus();
                        }, () -> gridAdapter.openAppInfo(position)});
                return true;
            }

            @Override
            public void onTileLaunched(int position) {
                String key = gridAdapter.keyAt(position);
                addRecent(key);
                if (key != null) focusedKey = key;
                handler.postDelayed(ConsoleHome.this::closeGridNow, 400);
            }
        }, GRID_COLUMNS, cfg);
        gridAdapter.showAllNames();
        grid.setAdapter(gridAdapter);
        FrameLayout.LayoutParams gLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT);
        gLp.topMargin = px(84);
        gridPanel.addView(grid, gLp);
        root.addView(gridPanel, match());
    }

    private void focusGridTile(int pos) {
        RecyclerView.ViewHolder vh = grid.findViewHolderForAdapterPosition(pos);
        if (vh != null) {
            vh.itemView.findViewById(R.id.card).requestFocus();
            return;
        }
        grid.scrollToPosition(pos);
        grid.post(() -> {
            RecyclerView.ViewHolder h = grid.findViewHolderForAdapterPosition(pos);
            if (h != null) h.itemView.findViewById(R.id.card).requestFocus();
        });
    }

    /** The row, pills and cards under the panel must not take focus while it is open. */
    private void blockUnderGrid(boolean block) {
        for (int i = 0; i < root.getChildCount(); i++) {
            View c = root.getChildAt(i);
            if (c != gridPanel && c instanceof ViewGroup) {
                ((ViewGroup) c).setDescendantFocusability(block ? ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        : ViewGroup.FOCUS_AFTER_DESCENDANTS);
            }
        }
    }

    private void openGrid() {
        if (gridOpen) return;
        if (gridPanel == null) buildGrid();
        gridAdapter.reload(Collections.emptyList());
        gridOpen = true;
        blockUnderGrid(true);
        gridPanel.setVisibility(View.VISIBLE);
        gridPanel.setAlpha(0f);
        gridPanel.animate().alpha(1f).setDuration(cfg.reducedMotion ? 80 : 220).start();
        final int start = Math.max(0, gridAdapter.positionOf(focusedKey));
        grid.scrollToPosition(start);
        grid.post(() -> focusGridTile(start));
    }

    private void closeGrid() {
        if (!gridOpen) return;
        gridPanel.animate().cancel();
        gridPanel.animate().alpha(0f).setDuration(cfg.reducedMotion ? 60 : 160)
                .withEndAction(this::closeGridNow).start();
    }

    private void closeGridNow() {
        if (!gridOpen) return;
        gridOpen = false;
        gridPanel.animate().cancel();
        gridPanel.setVisibility(View.GONE);
        if (gridRinged != null) gridRinged.setForeground(null);
        gridRinged = null;
        blockUnderGrid(false);
        int pos = adapter.positionOf(focusedKey);
        focusTile(pos >= 0 ? pos : focused);
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private int px(float dpValue) {
        return Math.round(dpValue * dp);
    }

    private ImageView fullImage() {
        ImageView v = new ImageView(act);
        v.setScaleType(ImageView.ScaleType.FIT_XY);
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }

    /**
     * The time in large, rounded, heavy figures, white fading from {@code top} to {@code bottom}
     * opacity down their height: the frosted look of the clock on a Mac's lock screen.
     */
    private TextClock glassTime(float sp, float top, float bottom) {
        TextClock t = style(new TextClock(act), sp, 600, 0xFFFFFFFF);
        t.setFormat12Hour("h:mm");
        t.setFormat24Hour("HH:mm");
        t.setLetterSpacing(-0.035f);
        t.addOnLayoutChangeListener((v, l, tp, r, b, ol, ot, or, ob) -> {
            if (b - tp == ob - ot) return;
            ((TextView) v).getPaint().setShader(new android.graphics.LinearGradient(0, 0, 0, b - tp,
                    Color.argb(Math.round(top * 255), 255, 255, 255),
                    Color.argb(Math.round(bottom * 255), 255, 255, 255), Shader.TileMode.CLAMP));
            v.invalidate();
        });
        return t;
    }

    private static FrameLayout.LayoutParams match() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private <T extends TextView> T style(T t, float sp, int weight, int color) {
        t.setTypeface(font);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setFontVariationSettings("'wght' " + weight);
        t.setIncludeFontPadding(false);
        return t;
    }
}
