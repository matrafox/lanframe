package app.lanframe;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.util.Locale;

/** Battery (Android) and CPU (/sys/class/thermal) temperature. Turns the screen off above the limit. */
public final class ThermalMonitor {
    static final String ACTION_CHECK = "app.lanframe.THERMAL_CHECK";
    private static final long CHECK_MS = 5 * 60 * 1000L;
    /** Hysteresis: after turning off, the screen comes back only below limit - 5 degrees. */
    public static final float HYSTERESIS = 5f;

    private ThermalMonitor() {
    }

    public static float batteryTemp(Context c) {
        Intent i = c.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (i == null) {
            return Float.NaN;
        }
        int t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
        return t == Integer.MIN_VALUE ? Float.NaN : t / 10f;
    }

    /** Maximum over the thermal zones. Some tablets report degrees, others millidegrees. */
    public static float cpuTemp() {
        float max = Float.NaN;
        File[] zones = new File("/sys/class/thermal").listFiles();
        if (zones == null) {
            return max;
        }
        for (File z : zones) {
            if (!z.getName().startsWith("thermal_zone")) {
                continue;
            }
            try {
                BufferedReader br = new BufferedReader(new FileReader(new File(z, "temp")));
                try {
                    float v = Float.parseFloat(br.readLine().trim());
                    if (v >= 1000) {
                        v /= 1000f;
                    }
                    if (v > 0 && v < 150) {
                        max = Float.isNaN(max) ? v : Math.max(max, v);
                    }
                } finally {
                    br.close();
                }
            } catch (Exception ignored) {
            }
        }
        return max;
    }

    /** true if the battery or the CPU is above (limit - margin). */
    public static boolean over(Context c, Config cfg, float margin) {
        float b = batteryTemp(c);
        float p = cpuTemp();
        return (!Float.isNaN(b) && b > cfg.thermalBattery - margin) || (!Float.isNaN(p) && p > cfg.thermalCpu - margin);
    }

    public static String describe(Context c) {
        float b = batteryTemp(c);
        float p = cpuTemp();
        return Lang.s(R.string.temps, Float.isNaN(b) ? "?" : String.format(Locale.US, "%.1f", b),
                Float.isNaN(p) ? "?" : String.format(Locale.US, "%.0f", p));
    }

    public static void scheduleCheck(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.setExact(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + CHECK_MS, checkIntent(c));
    }

    public static void cancelCheck(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        am.cancel(checkIntent(c));
    }

    private static PendingIntent checkIntent(Context c) {
        Intent i = new Intent(c, WakeReceiver.class).setAction(ACTION_CHECK);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
