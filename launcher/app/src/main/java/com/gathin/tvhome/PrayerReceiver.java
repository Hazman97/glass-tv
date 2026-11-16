package com.gathin.tvhome;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import java.time.ZonedDateTime;
import java.util.List;

/** The alarm at a prayer's time (see PrayerTimes.schedule): shows it, then sets the next one. */
public class PrayerReceiver extends BroadcastReceiver {
    /** How late an alarm may be and still be announced, e.g. after the TV woke from standby. */
    private static final long LATE_MS = 10 * 60_000L;

    @Override
    public void onReceive(Context ctx, Intent intent) {
        String zone = intent.getStringExtra("zone");
        if (zone == null) return;
        Context app = ctx.getApplicationContext();
        if (intent.getBooleanExtra("refresh", false)) {
            PrayerTimes.refreshIfDue(app, zone, () -> PrayerTimes.schedule(app, zone));
            PrayerTimes.schedule(app, zone);
            return;
        }
        // An alarm is never early, but a few seconds' slack keeps the boundary safe.
        ZonedDateTime now = ZonedDateTime.now(PrayerTimes.MALAYSIA).plusSeconds(30);
        List<PrayerTimes.Prayer> all = PrayerTimes.all(app, zone);
        if (intent.getBooleanExtra("remind", false)) {
            PrayerTimes.Prayer soon = PrayerTimes.next(all, now);
            if (soon != null) PrayerAlert.remind(app, soon, zone);
            PrayerTimes.schedule(app, zone);
            return;
        }
        PrayerTimes.Prayer p = PrayerTimes.current(all, now, LATE_MS);
        if (p != null) PrayerAlert.show(app, p, zone);
        // "auto_dim": Isyak dims the screen until Subuh, unless someone has set the dimmer already.
        int auto = Config.load(app).autoDim();
        if (p != null && auto > 0 && "Isyak".equals(p.name) && HomeKeyService.dimLevel(app) == 0) {
            PrayerTimes.Prayer subuh = PrayerTimes.next(all, p.at);
            long until = subuh != null ? subuh.at.toInstant().toEpochMilli()
                    : p.at.plusHours(10).toInstant().toEpochMilli();
            HomeKeyService.setDim(app, auto, until);
        }
        PrayerTimes.schedule(app, zone);
    }
}
