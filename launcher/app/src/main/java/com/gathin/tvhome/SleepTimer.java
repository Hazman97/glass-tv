package com.gathin.tvhome;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * The sleep timer on Home: after 30 to 120 minutes the box goes to standby, through the
 * accessibility service's lock-screen action (HomeKeyService), which on Android TV turns it off.
 * An alarm, not a service: nothing runs while the timer waits.
 */
public class SleepTimer extends BroadcastReceiver {
    static final int[] STEPS = {0, 30, 60, 90, 120};
    private static final String PREFS = "sleep";

    /** When the timer ends, in ms since the epoch, or 0 when it is off. */
    static long endsAt(Context ctx) {
        long at = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong("at", 0);
        return at > System.currentTimeMillis() ? at : 0;
    }

    /** Minutes left, rounded up, or 0 when off. */
    static int minutesLeft(Context ctx) {
        long at = endsAt(ctx);
        return at == 0 ? 0 : (int) ((at - System.currentTimeMillis() + 59_999) / 60_000);
    }

    /** Off, 30, 60, 90, 120, off…: the step after the one that is set now. */
    static int nextStep(Context ctx) {
        int left = minutesLeft(ctx);
        for (int s : STEPS) if (s > left + 1) return s;   // +1: a timer just set still steps on
        return 0;
    }

    static void set(Context ctx, int minutes) {
        AlarmManager am = ctx.getSystemService(AlarmManager.class);
        PendingIntent pi = PendingIntent.getBroadcast(ctx, 2, new Intent(ctx, SleepTimer.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        long at = minutes > 0 ? System.currentTimeMillis() + minutes * 60_000L : 0;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("at", at).apply();
        if (am == null) return;
        am.cancel(pi);
        if (at == 0) return;
        try {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (SecurityException e) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        }
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putLong("at", 0).apply();
        if (!HomeKeyService.sleepNow()) Log.w("TvHome.Sleep", "the Home button service is off, so the TV stays on");
    }
}
