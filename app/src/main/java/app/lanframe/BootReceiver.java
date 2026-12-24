package app.lanframe;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.preference.PreferenceManager;

import java.io.File;

/** Starts the frame after the tablet restarts (optional setting). */
public class BootReceiver extends BroadcastReceiver {
    /** On MainActivity's intent: started by the system, not by a person. */
    public static final String EXTRA_BOOT = "boot";
    private static final String ACTION_RETRY = "app.lanframe.BOOT_RETRY";
    private static final int MAX_TRIES = 8;
    private static final long RETRY_MS = 10 * 1000L;

    @Override
    public void onReceive(Context c, Intent intent) {
        String a = intent.getAction();
        boolean retry = ACTION_RETRY.equals(a);
        if (!retry && !Intent.ACTION_BOOT_COMPLETED.equals(a) && !"android.intent.action.QUICKBOOT_POWERON".equals(a)) {
            return;
        }
        if (!PreferenceManager.getDefaultSharedPreferences(c).getBoolean("autostart", false)) {
            return;
        }
        int tries = intent.getIntExtra("tries", 0);
        // the SD card may be mounted later than the boot message: without this the frame would
        // start with an empty cache in internal memory and download everything again
        String loc = Config.load(c).cacheLocation;
        boolean missing = !"internal".equals(loc)
                && PhotoCache.resolveDir(c, loc).equals(new File(c.getFilesDir(), "photos"));
        if (missing && tries < MAX_TRIES) {
            FileLog.i("Tablet restarted, waiting for the storage (" + (tries + 1) + "/" + MAX_TRIES + ")");
            Intent i = new Intent(c, BootReceiver.class).setAction(ACTION_RETRY).putExtra("tries", tries + 1);
            PendingIntent pi = PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT);
            ((AlarmManager) c.getSystemService(Context.ALARM_SERVICE))
                    .setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + RETRY_MS, pi);
            return;
        }
        FileLog.i("Tablet restarted: starting the frame");
        Intent i = new Intent(c, MainActivity.class);
        i.putExtra(EXTRA_BOOT, true);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        c.startActivity(i);
    }
}
