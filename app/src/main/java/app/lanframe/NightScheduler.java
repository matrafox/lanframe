package app.lanframe;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

import java.util.Calendar;

/** Night schedule: tells whether it is night and schedules the morning wake-up. */
public final class NightScheduler {
    private NightScheduler() {
    }

    public static boolean isNight(Config cfg) {
        if (!cfg.nightEnabled || cfg.nightStartMin == cfg.nightEndMin) {
            return false;
        }
        Calendar c = Calendar.getInstance();
        int now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE);
        if (cfg.nightStartMin < cfg.nightEndMin) {
            return now >= cfg.nightStartMin && now < cfg.nightEndMin;
        }
        return now >= cfg.nightStartMin || now < cfg.nightEndMin;
    }

    public static void scheduleWake(Context ctx, Config cfg) {
        Calendar c = Calendar.getInstance();
        c.set(Calendar.HOUR_OF_DAY, cfg.nightEndMin / 60);
        c.set(Calendar.MINUTE, cfg.nightEndMin % 60);
        c.set(Calendar.SECOND, 0);
        c.set(Calendar.MILLISECOND, 0);
        if (c.getTimeInMillis() <= System.currentTimeMillis()) {
            c.add(Calendar.DAY_OF_MONTH, 1);
        }
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        am.setExact(AlarmManager.RTC_WAKEUP, c.getTimeInMillis(), wakeIntent(ctx));
        FileLog.i("Wake-up scheduled at " + c.getTime());
    }

    public static void cancelWake(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        am.cancel(wakeIntent(ctx));
    }

    private static PendingIntent wakeIntent(Context ctx) {
        Intent i = new Intent(ctx, WakeReceiver.class);
        return PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
