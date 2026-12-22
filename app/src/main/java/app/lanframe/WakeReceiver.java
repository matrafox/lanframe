package app.lanframe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;

/** Turns the screen on in the morning and brings the frame to the front. */
public class WakeReceiver extends BroadcastReceiver {
    @Override
    @SuppressWarnings("deprecation")
    public void onReceive(Context context, Intent intent) {
        if (ThermalMonitor.ACTION_CHECK.equals(intent.getAction())) {
            Config cfg = Config.load(context);
            if (cfg.thermalEnabled && ThermalMonitor.over(context, cfg, ThermalMonitor.HYSTERESIS)) {
                FileLog.i("Still too hot (" + ThermalMonitor.describe(context) + "), checking again in 5 min");
                ThermalMonitor.scheduleCheck(context);
                return;
            }
            if (NightScheduler.isNight(cfg)) {
                // cooled down, but it is night: stays off until morning
                NightScheduler.scheduleWake(context, cfg);
                return;
            }
            FileLog.i("Cooled down (" + ThermalMonitor.describe(context) + "), turning the screen on");
        } else {
            FileLog.i("Morning wake-up");
        }
        PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        PowerManager.WakeLock wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "lanframe:wake");
        wl.acquire(10000);

        Intent i = new Intent(context, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        context.startActivity(i);
    }
}
