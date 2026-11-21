package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * Rumah: the house in one screen, over whatever was on. The camera on the left, live, so a switch can
 * be seen working; the devices on the right. One button turns it on and off: the Rumah chip on Home,
 * or a remote button mapped to "camera". On the camera, OK makes it full screen and Left/Right change
 * camera; Back steps out, and closes the panel. Nothing streams while it is closed.
 *
 * The camera's sign-in is never in the theme: it is set once over adb into the launcher's private
 * storage, and used only to sign in to the camera:
 *   am broadcast -n com.gathin.tvhome/.ThemeReceiver --es camera_auth user:password
 */
public class CameraActivity extends Activity implements TextureView.SurfaceTextureListener, RtspPlayer.Listener {
    private static final long HINT_MS = 4000;
    private static final int GOLD = 0xFFF2C46D;
    private static WeakReference<CameraActivity> open = new WeakReference<>(null);

    private final Handler main = new Handler(Looper.getMainLooper());
    private List<String[]> cams;
    private int index;
    private RtspPlayer player;
    private Surface surface;
    private FrameLayout root, card;
    private View panelParts;
    private TextView name, status, hint;
    private LinearLayout camBar;
    private boolean full;
    private Typeface display;
    private LinearLayout devices;
    private View signIn;
    private List<Tapo.Outlet> outlets = new java.util.ArrayList<>();
    private static final java.util.concurrent.ExecutorService NET = java.util.concurrent.Executors.newSingleThreadExecutor();

    /** Opens the panel, or closes it if it is showing. */
    static void toggle(Context ctx) {
        CameraActivity a = open.get();
        if (a != null && !a.isFinishing()) {
            a.finish();
            return;
        }
        ctx.startActivity(new Intent(ctx, CameraActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    static boolean showing() {
        CameraActivity a = open.get();
        return a != null && !a.isFinishing();
    }

    static void setAuth(Context ctx, String userColonPassword) {
        prefs(ctx).edit().putString("auth", userColonPassword == null ? "" : userColonPassword.trim()).apply();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences("camera", Context.MODE_PRIVATE);
    }

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(Config.localized(base));
    }

    // ---- layout ----------------------------------------------------------------------------------------

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        open = new WeakReference<>(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        cams = Config.load(this).cameras();
        index = Math.max(0, Math.min(prefs(this).getInt("last", 0), cams.size() - 1));
        try {
            display = getResources().getFont(R.font.outfit);
        } catch (Exception e) {
            display = Typeface.DEFAULT_BOLD;
        }

        root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xFF141B2A, 0xFF0B0F18, 0xFF1A1310}));

        // Header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(26, 0xFFFFFFFF, true);
        title.setText(R.string.home_panel_title);
        head.addView(title);
        TextView sub = text(13, 0x99FFFFFF, false);
        sub.setText(getResources().getQuantityString(R.plurals.home_panel_cameras, cams.size(), cams.size()));
        head.addView(sub);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(-2, -2);
        hlp.leftMargin = dp(40);
        hlp.topMargin = dp(26);

        // Camera card
        card = new FrameLayout(this);
        card.setBackgroundColor(Color.BLACK);
        card.setClipToOutline(true);
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), full ? 0 : dp(18));
            }
        });
        TextureView video = new TextureView(this);
        video.setSurfaceTextureListener(this);
        card.addView(video, new FrameLayout.LayoutParams(-1, -1));
        camBar = new LinearLayout(this);
        // Bottom right: cameras print their own clock top left and their logo bottom left.
        camBar.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        camBar.setPadding(dp(16), dp(24), dp(18), dp(14));
        camBar.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0x99000000, 0x00000000}));
        name = text(16, 0xFFFFFFFF, true);
        camBar.addView(name);
        TextView live = text(10, 0xFFFFFFFF, true);
        live.setText("●  LIVE");
        live.setLetterSpacing(0.14f);
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0xCCE5483B);
        pill.setCornerRadius(dp(5));
        live.setBackground(pill);
        live.setPadding(dp(8), dp(3), dp(8), dp(3));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(-2, -2);
        llp.leftMargin = dp(12);
        camBar.addView(live, llp);
        card.addView(camBar, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        status = text(14, 0xCCFFFFFF, false);
        card.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        card.setFocusable(true);
        card.setDefaultFocusHighlightEnabled(false);   // the gold ring is the highlight
        card.setOnFocusChangeListener((v, has) -> ring());
        card.setOnClickListener(v -> setFull(!full));

        // Devices
        LinearLayout side = new LinearLayout(this);
        side.setOrientation(LinearLayout.VERTICAL);
        TextView label = text(11, 0x99FFFFFF, true);
        label.setText(R.string.home_panel_devices);
        label.setAllCaps(true);
        label.setLetterSpacing(0.16f);
        side.addView(label);
        devices = new LinearLayout(this);
        devices.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(-1, -2);
        elp.topMargin = dp(10);
        side.addView(devices, elp);

        hint = text(12, 0x99FFFFFF, false);

        FrameLayout parts = new FrameLayout(this);
        parts.addView(head, hlp);
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(dp(276), -2);
        slp.leftMargin = dp(644);
        slp.topMargin = dp(92);
        parts.addView(side, slp);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START);
        tlp.leftMargin = dp(40);
        tlp.bottomMargin = dp(26);
        panelParts = parts;
        root.addView(parts, new FrameLayout.LayoutParams(-1, -1));
        root.addView(card, cardParams());
        root.addView(hint, tlp);   // over the card, so it shows in full screen too
        setContentView(root);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        card.requestFocus();
        loadDevices();
        showLabels();
        ring();
    }

    private FrameLayout.LayoutParams cardParams() {
        if (full) return new FrameLayout.LayoutParams(-1, -1);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(576), dp(324));
        p.leftMargin = dp(40);
        p.topMargin = dp(92);
        return p;
    }

    private void setFull(boolean on) {
        full = on;
        card.setLayoutParams(cardParams());
        card.invalidateOutline();
        panelParts.setVisibility(on ? View.GONE : View.VISIBLE);
        // Full screen: the hint bottom centre, clear of the camera's own clock and logo.
        FrameLayout.LayoutParams h = (FrameLayout.LayoutParams) hint.getLayoutParams();
        h.gravity = Gravity.BOTTOM | (on ? Gravity.CENTER_HORIZONTAL : Gravity.START);
        hint.setLayoutParams(h);
        ring();
        showLabels();
    }

    /** A gold ring round the camera while it is selected in the panel. */
    private void ring() {
        if (full || !card.hasFocus()) {
            card.setForeground(null);
            return;
        }
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(18));
        g.setStroke(dp(3), GOLD);
        card.setForeground(g);
    }

    private TextView text(int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(display, Typeface.BOLD);
        else t.setTypeface(display);
        t.setShadowLayer(dp(4), 0, dp(1), 0x88000000);
        return t;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private final Runnable fade = () -> {
        if (!full) return;
        camBar.animate().alpha(0f).setDuration(400).start();
        hint.animate().alpha(0f).setDuration(400).start();
    };

    private void showLabels() {
        hint.setText(!full ? R.string.home_panel_hint : canTurn() ? R.string.camera_hint_turn
                : cams.size() > 1 ? R.string.camera_hint_many : R.string.camera_hint);
        if (cams.isEmpty()) {
            name.setText(R.string.camera_title);
            status.setText(R.string.camera_none);
            return;
        }
        name.setText(cams.get(index)[0]);
        camBar.animate().cancel();
        camBar.setAlpha(1f);
        hint.animate().cancel();
        hint.setAlpha(1f);
        main.removeCallbacks(fade);
        main.postDelayed(fade, HINT_MS);
    }

    // ---- the stream --------------------------------------------------------------------------------------

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
        surface = new Surface(st);
        play();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
        stop();
        if (surface != null) surface.release();
        surface = null;
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture st) {
    }

    private void play() {
        stop();
        if (surface == null || cams.isEmpty()) return;
        status.setText(R.string.camera_connecting);
        status.setVisibility(View.VISIBLE);
        String auth = prefs(this).getString("auth", "");
        int c = auth.indexOf(':');
        player = new RtspPlayer(cams.get(index)[1], c < 0 ? auth : auth.substring(0, c),
                c < 0 ? "" : auth.substring(c + 1), surface, this);
        player.start();
    }

    private void stop() {
        if (player != null) player.stop();
        player = null;
    }

    @Override
    public void onFirstFrame() {
        main.post(() -> status.setVisibility(View.GONE));
    }

    @Override
    public void onError(String why) {
        main.post(() -> {
            status.setText(R.string.camera_failed);
            status.setVisibility(View.VISIBLE);
        });
    }

    // ---- keys ----------------------------------------------------------------------------------------------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        boolean up = e.getAction() == KeyEvent.ACTION_UP;
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                if (!full) return super.dispatchKeyEvent(e);
                if (canTurn()) {
                    // Full screen on a turning camera: the arrows turn it, a step a press (held: every third repeat).
                    if (!up && e.getRepeatCount() % 3 == 0) turn(code);
                } else if (up && cams.size() > 1
                        && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                    next(code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1);
                } else if (up) {
                    showLabels();
                }
                return true;
            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_MEDIA_NEXT:
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                if (up && cams.size() > 1) {
                    next(code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_MEDIA_NEXT ? 1 : -1);
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
                if (up) {
                    if (signIn != null) closeSignIn();
                    else if (full) setFull(false);
                    else finish();
                }
                return true;
            default:
                return super.dispatchKeyEvent(e);
        }
    }

    // ---- devices (Tapo) --------------------------------------------------------------------------------

    private static SharedPreferences tapo(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences("tapo", Context.MODE_PRIVATE);
    }

    private void loadDevices() {
        final List<String> hosts = Config.load(this).tapoHosts();
        final String email = tapo(this).getString("email", ""), pass = tapo(this).getString("password", "");
        if (hosts.isEmpty()) {
            showMessage(getString(R.string.home_panel_no_devices), false);
            return;
        }
        if (email.isEmpty()) {
            showMessage(getString(R.string.tapo_sign_in_why), true);
            return;
        }
        if (outlets.isEmpty()) showMessage(getString(R.string.tapo_loading), false);
        NET.execute(() -> {
            List<Tapo.Outlet> all = new java.util.ArrayList<>();
            String problem = null;
            boolean auth = false;
            for (String h : hosts) {
                try {
                    all.addAll(Tapo.outlets(h, email, pass));
                } catch (Tapo.AuthException e) {
                    auth = true;
                } catch (Exception e) {
                    android.util.Log.w("TvHome.Tapo", h + ": " + e);
                    problem = getString(R.string.tapo_not_answering);
                }
            }
            final String why = problem;
            final boolean badAuth = auth;
            main.post(() -> {
                if (isFinishing()) return;
                if (badAuth) showMessage(getString(R.string.tapo_rejected), true);
                else if (all.isEmpty()) showMessage(why != null ? why : getString(R.string.home_panel_no_devices), false);
                else showOutlets(all);
            });
        });
    }

    private GradientDrawable glass(boolean focused, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(16));
        if (focused) {
            g.setColor(0xFFFFFFFF);
        } else {
            g.setColor(on ? 0x2E7EE2B0 : 0x1AFFFFFF);
            g.setStroke(Math.max(1, dp(1)), on ? 0x667EE2B0 : 0x26FFFFFF);
        }
        return g;
    }

    /** A note in the devices column, with a Sign in button when the Tapo account is needed. */
    private void showMessage(String message, boolean signInButton) {
        devices.removeAllViews();
        outlets = new java.util.ArrayList<>();
        TextView t = text(14, 0xCCFFFFFF, false);
        t.setText(message);
        t.setLineSpacing(0, 1.25f);
        t.setPadding(dp(18), dp(16), dp(18), dp(16));
        t.setBackground(glass(false, false));
        devices.addView(t, new LinearLayout.LayoutParams(-1, -2));
        if (!signInButton) return;
        final TextView b = text(15, 0xFFFFFFFF, true);
        b.setText(R.string.tapo_sign_in);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(16), dp(12), dp(16), dp(12));
        b.setFocusable(true);
        b.setDefaultFocusHighlightEnabled(false);
        b.setBackground(glass(false, false));
        b.setOnFocusChangeListener((v, has) -> {
            b.setBackground(glass(has, false));
            b.setTextColor(has ? 0xFF0B0E16 : 0xFFFFFFFF);
        });
        b.setOnClickListener(v -> openSignIn());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(10);
        devices.addView(b, lp);
    }

    /** The sockets as tiles, two to a row: OK turns one on or off, and the camera shows it happen. */
    private void showOutlets(List<Tapo.Outlet> list) {
        View had = getCurrentFocus();
        int focusedAt = had != null && had.getTag() instanceof Integer ? (Integer) had.getTag() : -1;
        devices.removeAllViews();
        outlets = list;
        LinearLayout row = null;
        for (int i = 0; i < list.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) rl.topMargin = dp(10);
                devices.addView(row, rl);
            }
            final int at = i;
            final Tapo.Outlet o = list.get(i);
            final LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setPadding(dp(14), dp(12), dp(14), dp(12));
            tile.setFocusable(true);
            tile.setDefaultFocusHighlightEnabled(false);
            tile.setTag(i);
            final TextView state = text(12, o.on ? 0xFF7EE2B0 : 0x99FFFFFF, true);
            state.setText(o.on ? "●  " + getString(R.string.device_on) : "○  " + getString(R.string.device_off));
            final TextView label = text(16, 0xFFFFFFFF, true);
            label.setText(o.name);
            label.setSingleLine(true);
            label.setEllipsize(android.text.TextUtils.TruncateAt.END);
            tile.addView(state);
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-2, -2);
            nl.topMargin = dp(6);
            tile.addView(label, nl);
            tile.setBackground(glass(false, o.on));
            tile.setOnFocusChangeListener((v, has) -> {
                tile.setBackground(glass(has, o.on));
                label.setTextColor(has ? 0xFF0B0E16 : 0xFFFFFFFF);
                state.setTextColor(has ? (o.on ? 0xFF1F8A58 : 0x990B0E16) : (o.on ? 0xFF7EE2B0 : 0x99FFFFFF));
            });
            tile.setOnClickListener(v -> toggle(at));
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, dp(78), 1f);
            if (i % 2 == 1) tl.leftMargin = dp(10);
            row.addView(tile, tl);
            if (i == focusedAt) tile.post(tile::requestFocus);
        }
        if (list.size() % 2 == 1 && row != null) {
            View spacer = new View(this);
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(0, dp(78), 1f);
            sl.leftMargin = dp(10);
            row.addView(spacer, sl);
        }
    }

    private void toggle(int at) {
        if (at >= outlets.size()) return;
        final Tapo.Outlet o = outlets.get(at);
        final String email = tapo(this).getString("email", ""), pass = tapo(this).getString("password", "");
        // Shown switched at once; the next read puts it right if the plug did not follow.
        List<Tapo.Outlet> now = new java.util.ArrayList<>(outlets);
        now.set(at, new Tapo.Outlet(o.host, o.childId, o.name, !o.on));
        showOutlets(now);
        NET.execute(() -> {
            try {
                Tapo.set(o, !o.on, email, pass);
            } catch (Exception e) {
                android.util.Log.w("TvHome.Tapo", "set: " + e);
            }
            main.postDelayed(this::loadDevices, 400);
        });
    }

    /** Email and password typed on the TV, checked against the plug, then kept on this TV only. */
    private void openSignIn() {
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(0xCC05070C);
        f.setClickable(true);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(28), dp(24), dp(28), dp(24));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{0xF51A2133, 0xF50C1019});
        bg.setCornerRadius(dp(24));
        bg.setStroke(Math.max(1, dp(1)), 0x33FFFFFF);
        box.setBackground(bg);
        TextView title = text(22, 0xFFFFFFFF, true);
        title.setText(R.string.tapo_sign_in);
        box.addView(title);
        TextView sub = text(13, 0x99FFFFFF, false);
        sub.setText(R.string.tapo_sign_in_note);
        sub.setPadding(0, dp(4), 0, dp(14));
        box.addView(sub);
        final android.widget.EditText email = field(getString(R.string.tapo_email),
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        email.setText(tapo(this).getString("email", ""));
        final android.widget.EditText pass = field(getString(R.string.tapo_password),
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(email, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, -2);
        pl.topMargin = dp(10);
        box.addView(pass, pl);
        final TextView msg = text(13, 0xFFFF8A80, false);
        msg.setPadding(0, dp(10), 0, 0);
        box.addView(msg);
        final TextView go = text(16, 0xFF0B0E16, true);
        go.setText(R.string.tapo_sign_in);
        go.setGravity(Gravity.CENTER);
        go.setPadding(dp(16), dp(12), dp(16), dp(12));
        go.setFocusable(true);
        go.setDefaultFocusHighlightEnabled(false);
        go.setBackground(glass(true, false));
        go.setOnFocusChangeListener((v, has) -> {
            GradientDrawable g = glass(true, false);
            g.setColor(has ? 0xFFF2C46D : 0xFFFFFFFF);
            go.setBackground(g);
        });
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(-1, -2);
        gl.topMargin = dp(14);
        box.addView(go, gl);
        go.setOnClickListener(v -> {
            final String e = email.getText().toString().trim(), p = pass.getText().toString();
            if (e.isEmpty() || p.isEmpty()) {
                msg.setText(R.string.tapo_fill_both);
                return;
            }
            msg.setTextColor(0x99FFFFFF);
            msg.setText(R.string.tapo_checking);
            final List<String> hosts = Config.load(this).tapoHosts();
            NET.execute(() -> {
                String error = null;
                try {
                    if (!hosts.isEmpty()) Tapo.outlets(hosts.get(0), e, p);
                } catch (Tapo.AuthException x) {
                    error = getString(R.string.tapo_rejected);
                } catch (Exception x) {
                    error = getString(R.string.tapo_not_answering);
                }
                final String err = error;
                main.post(() -> {
                    if (err != null) {
                        msg.setTextColor(0xFFFF8A80);
                        msg.setText(err);
                        return;
                    }
                    tapo(this).edit().putString("email", e).putString("password", p).apply();
                    closeSignIn();
                    loadDevices();
                });
            });
        });
        f.addView(box, new FrameLayout.LayoutParams(dp(400), -2, Gravity.CENTER));
        signIn = f;
        root.addView(f, new FrameLayout.LayoutParams(-1, -1));
        (email.getText().length() == 0 ? email : pass).requestFocus();
    }

    private android.widget.EditText field(String hintText, int type) {
        android.widget.EditText t = new android.widget.EditText(this);
        t.setHint(hintText);
        t.setInputType(type);
        t.setSingleLine(true);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setTextColor(0xFFFFFFFF);
        t.setHintTextColor(0x66FFFFFF);
        t.setPadding(dp(14), dp(10), dp(14), dp(10));
        t.setBackground(glass(false, false));
        t.setOnFocusChangeListener((v, has) -> {
            GradientDrawable g = glass(false, false);
            if (has) g.setStroke(dp(2), GOLD);
            v.setBackground(g);
        });
        return t;
    }

    private void closeSignIn() {
        if (signIn == null) return;
        root.removeView(signIn);
        signIn = null;
        card.requestFocus();
    }

    private boolean canTurn() {
        return !cams.isEmpty() && "ptz".equals(cams.get(index)[2]);
    }

    private void turn(int code) {
        // Tapo pans the other way round from the ONVIF convention: positive x turns the view left.
        float x = code == KeyEvent.KEYCODE_DPAD_LEFT ? 0.05f : code == KeyEvent.KEYCODE_DPAD_RIGHT ? -0.05f : 0f;
        float y = code == KeyEvent.KEYCODE_DPAD_UP ? 0.05f : code == KeyEvent.KEYCODE_DPAD_DOWN ? -0.05f : 0f;
        String auth = prefs(this).getString("auth", "");
        int c = auth.indexOf(':');
        Ptz.move(Ptz.serviceFor(cams.get(index)[1]), c < 0 ? auth : auth.substring(0, c),
                c < 0 ? "" : auth.substring(c + 1), x, y);
        showLabels();
    }

    private void next(int step) {
        index = (index + step + cams.size()) % cams.size();
        prefs(this).edit().putInt("last", index).apply();
        showLabels();
        play();
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Off when anything else comes in front (Home, an app button): no stream left running.
        stop();
        if (!isFinishing()) finish();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(fade);
        stop();
        if (open.get() == this) open = new WeakReference<>(null);
        super.onDestroy();
    }
}
