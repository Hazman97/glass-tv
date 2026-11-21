package com.gathin.tvhome;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.provider.Settings;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import java.util.Collections;
import java.util.Map;

/**
 * Sends the remote's Home button to this launcher on remotes that emit KEYCODE_ALL_APPS for Home
 * (Xiaomi sticks and boxes). Android TV 9 routes that key only to the system-image launcher, so once
 * the stock launcher is disabled the button does nothing. Every other key passes through untouched.
 *
 * Enable over adb:
 *   settings put secure enabled_accessibility_services com.gathin.tvhome/.HomeKeyService
 *   settings put secure accessibility_enabled 1
 */
public class HomeKeyService extends AccessibilityService {

    /** Scancodes of remote buttons that should open Settings (config.xml, settings_key_scancodes). */
    private int[] settingsScancodes = new int[0];

    /**
     * Remote buttons that open an app (a theme's "remote_buttons", keycode → package): the shortcut
     * buttons the stock launcher handled, which do nothing once it is disabled. Reloaded when a theme
     * arrives (ThemeReceiver).
     */
    private static volatile Map<Integer, String> buttons = Collections.emptyMap();

    static void reload(Context ctx) {
        buttons = Config.load(ctx).remoteButtons;
    }

    /** The running service, for the sleep timer; null while it is off. */
    private static volatile HomeKeyService running;

    /** Puts the TV in standby (SleepTimer); false when the service is off or the TV refuses. */
    static boolean sleepNow() {
        HomeKeyService s = running;
        if (s == null || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) return false;
        return s.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    // ---- dimmer -------------------------------------------------------------------------------

    /** Dimmer steps, in percent: off, then darker. A box on HDMI cannot reach the TV's backlight. */
    static final int[] DIM_STEPS = {0, 25, 45, 65};
    /** The darkest the panel goes: past this the picture is hard to make out. */
    static final int DIM_MAX = 80;
    private android.view.View dimView;

    private static android.content.SharedPreferences screen(Context ctx) {
        return ctx.getSharedPreferences("screen", Context.MODE_PRIVATE);
    }

    /** The dimmer's level in percent; 0 once 6 am has passed since it was set. */
    static int dimLevel(Context ctx) {
        android.content.SharedPreferences p = screen(ctx);
        int pct = p.getInt("dim", 0);
        return pct > 0 && System.currentTimeMillis() < p.getLong("dim_until", 0) ? pct : 0;
    }

    /** The step after the current one, wrapping back to off. */
    static int nextDim(Context ctx) {
        int now = dimLevel(ctx);
        for (int s : DIM_STEPS) if (s > now) return s;
        return 0;
    }

    /**
     * Dims everything on screen, apps and video included, with a warm dark layer the service keeps
     * above them, until 6 am. False when the service is off, so nothing can be dimmed.
     */
    static boolean setDim(Context ctx, int pct) {
        java.time.ZonedDateTime now = java.time.ZonedDateTime.now();
        java.time.ZonedDateTime six = now.toLocalDate().atTime(6, 0).atZone(now.getZone());
        if (!six.isAfter(now)) six = six.plusDays(1);
        return setDim(ctx, pct, six.toInstant().toEpochMilli());
    }

    /** The dimmer at {@code pct} until {@code untilMs} (auto_dim: Isyak to Subuh). */
    static boolean setDim(Context ctx, int pct, long untilMs) {
        screen(ctx).edit().putInt("dim", pct).putLong("dim_until", untilMs).apply();
        HomeKeyService s = running;
        if (s == null) return false;
        s.applyDim();
        return true;
    }

    /** Puts the layer on, changes it, or takes it off, to match the saved level. */
    void applyDim() {
        android.view.WindowManager wm = getSystemService(android.view.WindowManager.class);
        if (wm == null) return;
        int pct = dimLevel(this);
        if (pct <= 0) {
            removeDim(wm);
            return;
        }
        int color = android.graphics.Color.argb(Math.round(pct * 2.55f), 18, 9, 0);
        if (dimView == null) {
            dimView = new android.view.View(this);
            android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.MATCH_PARENT,
                    android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    android.graphics.PixelFormat.TRANSLUCENT);
            try {
                wm.addView(dimView, lp);
            } catch (Exception e) {
                Log.w("TvHome.Dim", "dimmer not shown", e);
                dimView = null;
                return;
            }
            // The panel, if open, goes back on top so it stays readable.
            if (dimPanel != null) {
                android.view.ViewGroup.LayoutParams plp = dimPanel.getLayoutParams();
                try {
                    wm.removeView(dimPanel);
                    wm.addView(dimPanel, plp);
                } catch (Exception ignored) {
                }
            }
        }
        dimView.setBackgroundColor(color);
    }

    // ---- dimmer panel, from a remote button ------------------------------------------------------

    private static final long PANEL_MS = 5_000L;
    private android.view.View dimPanel;
    private android.view.View dimFill;
    private android.widget.TextView dimValue;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable closePanel = this::hideDimPanel;

    /**
     * A small glass panel at the bottom of the screen, over whatever is playing: the dimmer's level
     * as a bar, which the arrows move. It takes no focus; this service reads the keys while it shows.
     */
    private void showDimPanel() {
        if (dimPanel != null) {
            hideDimPanel();
            return;
        }
        android.view.WindowManager wm = getSystemService(android.view.WindowManager.class);
        if (wm == null) return;
        Context ui = Config.localized(this);
        float dp = getResources().getDisplayMetrics().density;
        android.graphics.Typeface font = PrayerAlert.font(this);

        android.widget.LinearLayout card = new android.widget.LinearLayout(this);
        card.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = Math.round(26 * dp);
        card.setPadding(pad, Math.round(20 * dp), pad, Math.round(18 * dp));
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR, new int[]{0xF51A2133, 0xF50C1019});
        bg.setCornerRadius(24 * dp);
        bg.setStroke(Math.max(1, Math.round(dp)), 0x33FFFFFF);
        card.setBackground(bg);

        android.widget.LinearLayout head = new android.widget.LinearLayout(this);
        head.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.TextView title = PrayerAlert.text(this, font, 20, 600, 0xFFFFFFFF);
        title.setText("🌙  " + ui.getString(R.string.dim_label));
        head.addView(title, new android.widget.LinearLayout.LayoutParams(0, -2, 1f));
        dimValue = PrayerAlert.text(this, font, 20, 600, PrayerAlert.GOLD);
        head.addView(dimValue);
        card.addView(head);

        // The bar: a track, and a gold fill as wide as the level is dark.
        android.widget.FrameLayout track = new android.widget.FrameLayout(this);
        android.graphics.drawable.GradientDrawable tbg = new android.graphics.drawable.GradientDrawable();
        tbg.setCornerRadius(4 * dp);
        tbg.setColor(0x26FFFFFF);
        track.setBackground(tbg);
        dimFill = new android.view.View(this);
        android.graphics.drawable.GradientDrawable fbg = new android.graphics.drawable.GradientDrawable();
        fbg.setCornerRadius(4 * dp);
        fbg.setColor(PrayerAlert.GOLD);
        dimFill.setBackground(fbg);
        dimFill.setPivotX(0f);
        track.addView(dimFill, new android.widget.FrameLayout.LayoutParams(-1, -1));
        android.widget.LinearLayout.LayoutParams tlp = new android.widget.LinearLayout.LayoutParams(
                Math.round(360 * dp), Math.round(8 * dp));
        tlp.topMargin = Math.round(16 * dp);
        tlp.bottomMargin = Math.round(14 * dp);
        card.addView(track, tlp);

        android.widget.TextView hint = PrayerAlert.text(this, font, 13, 500, 0x99FFFFFF);
        hint.setText(ui.getString(R.string.dim_hint));
        card.addView(hint);

        android.view.WindowManager.LayoutParams lp = new android.view.WindowManager.LayoutParams(
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                android.view.WindowManager.LayoutParams.WRAP_CONTENT,
                android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | android.view.WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
        lp.y = Math.round(64 * dp);
        try {
            wm.addView(card, lp);
        } catch (Exception e) {
            Log.w("TvHome.Dim", "panel not shown", e);
            return;
        }
        dimPanel = card;
        showDimLevel();
        card.setAlpha(0f);
        card.setTranslationY(24 * dp);
        card.animate().alpha(1f).translationY(0f).setDuration(220).start();
        main.removeCallbacks(closePanel);
        main.postDelayed(closePanel, PANEL_MS);
    }

    private void showDimLevel() {
        if (dimPanel == null) return;
        int pct = dimLevel(this);
        dimValue.setText(pct > 0 ? pct + "%" : "0%");
        dimFill.setScaleX(pct / (float) DIM_MAX);
    }

    private void hideDimPanel() {
        main.removeCallbacks(closePanel);
        android.view.View panel = dimPanel;
        dimPanel = null;
        if (panel == null) return;
        android.view.WindowManager wm = getSystemService(android.view.WindowManager.class);
        panel.animate().alpha(0f).setDuration(150).withEndAction(() -> {
            try {
                if (wm != null) wm.removeView(panel);
            } catch (Exception ignored) {
            }
        }).start();
    }

    /** Keys while the panel shows: arrows change the level, OK, Back and its own button close it. */
    private boolean dimPanelKey(KeyEvent event) {
        int code = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT: {
                if (down) {
                    boolean darker = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_RIGHT;
                    int pct = Math.max(0, Math.min(DIM_MAX, dimLevel(this) + (darker ? 5 : -5)));
                    setDim(this, pct);
                    showDimLevel();
                    main.removeCallbacks(closePanel);
                    main.postDelayed(closePanel, PANEL_MS);
                }
                return true;
            }
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BACK:
                if (!down) hideDimPanel();
                return true;
            default:
                if ("dim".equals(buttons.get(code))) {
                    if (!down) hideDimPanel();
                    return true;
                }
                hideDimPanel();   // any other key closes it and does what it does
                return false;
        }
    }

    private void removeDim(android.view.WindowManager wm) {
        if (dimView == null) return;
        try {
            wm.removeView(dimView);
        } catch (Exception ignored) {
        }
        dimView = null;
    }

    @Override
    public boolean onUnbind(Intent intent) {
        running = null;
        android.view.WindowManager wm = getSystemService(android.view.WindowManager.class);
        if (wm != null) removeDim(wm);
        return super.onUnbind(intent);
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        running = this;
        applyDim();
        settingsScancodes = getResources().getIntArray(R.array.settings_key_scancodes);
        reload(this);
    }

    /** Opens the app a remote button is mapped to; true when the key was used. */
    private boolean appButton(KeyEvent event) {
        String pkg = buttons.get(event.getKeyCode());
        if (pkg == null) return false;
        if ("dim".equals(pkg)) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) showDimPanel();
            return true;
        }
        if ("camera".equals(pkg)) {
            // The house cameras on, or off again, over whatever is playing.
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) CameraActivity.toggle(this);
            return true;
        }
        if ("all_apps".equals(pkg)) {
            // Home with every app in a grid (console layout); the classic layout just shows Home.
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                        .setPackage(getPackageName()).putExtra("all_apps", true)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
            }
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
            Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
            if (i == null) i = getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                try {
                    startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
                } catch (Exception e) {
                    Log.w("TvHome.Keys", "can't open " + pkg, e);
                }
            }
        }
        return true;
    }

    private boolean isSettingsKey(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_SETTINGS) return true;
        for (int code : settingsScancodes) if (event.getScanCode() == code) return true;
        return false;
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        // Names the buttons that are not the usual D-pad and media keys, so a remote's shortcut
        // buttons can be found for "remote_buttons": logcat -s TvHome.Keys, then press them.
        int code = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                && (code < KeyEvent.KEYCODE_DPAD_UP || code > KeyEvent.KEYCODE_DPAD_CENTER)
                && code != KeyEvent.KEYCODE_BACK && code != KeyEvent.KEYCODE_ENTER
                && (code < KeyEvent.KEYCODE_0 || code > KeyEvent.KEYCODE_9)) {
            Log.i("TvHome.Keys", KeyEvent.keyCodeToString(code) + " scancode " + event.getScanCode());
        }
        if (dimPanel != null && dimPanelKey(event)) return true;
        if (appButton(event)) return true;
        // The stock launcher handled the remote's Settings button; with it disabled the button does nothing.
        if (isSettingsKey(event)) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            }
            return true;
        }
        if (event.getKeyCode() != KeyEvent.KEYCODE_ALL_APPS) return false;
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
            Intent home = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .setPackage(getPackageName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            startActivity(home);
        }
        return true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }
}
