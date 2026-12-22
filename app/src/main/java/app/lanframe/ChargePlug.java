package app.lanframe;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.preference.PreferenceManager;
import android.util.Base64;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Smart plug for charging: on below the low threshold, off above the high one, so the battery
 * does not sit at 100% all the time. Commands are generic HTTP GET URLs
 * (Shelly, Tasmota, OpenBeken, a tinytuya bridge, etc.).
 */
public class ChargePlug extends BroadcastReceiver {
    static final String ACTION = "app.lanframe.PLUG_CHECK";
    private static final long CHECK_MS = 5 * 60 * 1000L;
    /** After a command, wait this long before resending it if the state did not change. */
    private static final long RETRY_MS = 4 * 60 * 1000L;
    /** Below this level, when not charging, the on command is sent on every check. */
    private static final int CRITICAL = 20;

    @Override
    public void onReceive(Context context, Intent intent) {
        final Context app = context.getApplicationContext();
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    check(app, false);
                } finally {
                    pr.finish();
                }
            }
        }).start();
    }

    /** Starts or stops the periodic check according to the settings. */
    public static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = pending(c);
        am.cancel(pi);
        if (PreferenceManager.getDefaultSharedPreferences(c).getBoolean("plug_enabled", false)) {
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 60 * 1000L, CHECK_MS, pi);
        }
    }

    private static PendingIntent pending(Context c) {
        Intent i = new Intent(c, ChargePlug.class).setAction(ACTION);
        return PendingIntent.getBroadcast(c, 3, i, PendingIntent.FLAG_UPDATE_CURRENT);
    }

    public static int low(SharedPreferences p) {
        return Config.parseInt(p.getString("plug_low", "40"), 40);
    }

    public static int high(SharedPreferences p) {
        return Config.parseInt(p.getString("plug_high", "80"), 80);
    }

    /** {level %, 1 if charging} or null. */
    public static int[] battery(Context c) {
        Intent i = c.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (i == null) {
            return null;
        }
        int level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level < 0 || scale <= 0) {
            return null;
        }
        int plugged = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        return new int[]{level * 100 / scale, plugged != 0 ? 1 : 0};
    }

    /** Runs on a background thread (does HTTP). force = send the command even if it seems applied. */
    public static synchronized void check(Context c, boolean force) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(c);
        if (!p.getBoolean("plug_enabled", false)) {
            return;
        }
        int[] b = battery(c);
        if (b == null) {
            return;
        }
        int level = b[0];
        boolean charging = b[1] == 1;
        int lo = low(p);
        int hi = high(p);
        Boolean want = null;
        if (level <= lo || (level < CRITICAL && !charging)) {
            want = Boolean.TRUE;
        } else if (level >= hi) {
            want = Boolean.FALSE;
        }
        if (want == null) {
            return; // between thresholds: leave as is
        }
        boolean on = want.booleanValue();
        if (on == charging && !force) {
            p.edit().putString("plug_last", on ? "on" : "off").apply();
            return; // already in the wanted state
        }
        String last = p.getString("plug_last", "");
        long sentAt = p.getLong("plug_sent_at", 0);
        long now = System.currentTimeMillis();
        boolean critical = level < CRITICAL && !charging;
        if (!force && !critical && last.equals(on ? "on" : "off") && now - sentAt < RETRY_MS) {
            return; // command sent recently, waiting for its effect
        }
        String url = p.getString(on ? "plug_on_url" : "plug_off_url", "").trim();
        if (url.isEmpty()) {
            return;
        }
        String what = (on ? "Plug on" : "Plug off") + " (battery " + level + "%, "
                + (charging ? "charging" : "not charging") + ")";
        try {
            int code = get(url);
            FileLog.i(what + ": HTTP " + code);
        } catch (Exception e) {
            FileLog.e(what + ": error", e);
        }
        p.edit().putString("plug_last", on ? "on" : "off").putLong("plug_sent_at", now).apply();
    }

    /** Simple GET; user:password in the URL becomes Basic auth. Returns the HTTP code (error if >= 400). */
    public static int get(String url) throws IOException {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            url = "http://" + url;
        }
        URL u = new URL(url);
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        try {
            Tls.setup(c, "");
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            String ui = u.getUserInfo();
            if (ui != null && ui.length() > 0) {
                c.setRequestProperty("Authorization", "Basic "
                        + Base64.encodeToString(java.net.URLDecoder.decode(ui, "UTF-8").getBytes("UTF-8"), Base64.NO_WRAP));
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null) {
                byte[] buf = new byte[1024];
                while (in.read(buf) > 0) {
                    // drain the response
                }
                in.close();
            }
            if (code >= 400) {
                throw new IOException("HTTP " + code);
            }
            return code;
        } finally {
            c.disconnect();
        }
    }
}
