package app.lanframe;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.List;

/** App settings, read from SharedPreferences. */
public class Config {
    /** SMB connections (server + account + folders). */
    public final List<SmbConn> conns;
    /** Immich connections (server + API key + albums). */
    public final List<ImmichConn> immichConns;
    /** Local folders on the tablet, absolute paths. */
    public final List<String> localFolders;
    public final boolean recursive;
    public final int intervalSec;
    public final boolean fill;
    public final String order;
    public final boolean showClock;
    public final boolean nightEnabled;
    public final int nightStartMin;
    public final int nightEndMin;
    /** How long a manual wake-up at night lasts (power button / tap), in minutes. */
    public final int nightManualMin;
    public final String orientation;
    public final boolean showWeather;
    public final boolean weatherFahrenheit;
    public final boolean showPlace;
    public final boolean showPhotoDate;
    public final boolean showPhotoPlace;
    public final boolean dualPortrait;
    /** Blurred copy of the photo instead of black bars. */
    public final boolean blurBackground;
    /** Photos taken on this day in other years come up more often. */
    public final boolean onThisDay;
    public final boolean autoBrightness;
    public final float photoDateScale;
    /** Where the photo date and place go: auto (opposite the clock), top, bottom. */
    public final String photoInfoPos;
    public final boolean thermalEnabled;
    public final int thermalBattery;
    public final int thermalCpu;
    /** Clock/weather widget position: br, bl, tr, tl (b=bottom, t=top, r=right, l=left). */
    public final String widgetPos;
    public final float widgetScale;
    public final String weatherCity;
    /** "wifi" (default), "always" or "off". */
    public final String precache;
    /** MB; 0 = automatic (all free space, keeps a reserve). */
    public final int cacheMb;
    /** "internal", "primary" or "sd". */
    public final String cacheLocation;
    /** "auto" (screen), "1.5" (screen x1.5) or the long side in px ("1920", "2560"). */
    public final String cacheRes;

    private Config(SharedPreferences p) {
        conns = SmbConn.loadAll(p);
        immichConns = ImmichConn.loadAll(p);
        localFolders = new ArrayList<String>();
        for (String line : p.getString("local_folders", "").split("[\\r\\n]+")) {
            String f = line.trim();
            if (f.length() > 0 && !localFolders.contains(f)) {
                localFolders.add(f);
            }
        }
        recursive = p.getBoolean("recursive", true);
        intervalSec = parseInt(p.getString("interval", "15"), 15);
        fill = "fill".equals(p.getString("scale", "fit"));
        order = p.getString("order", "random");
        showClock = p.getBoolean("show_clock", true);
        nightEnabled = p.getBoolean("night_enabled", false);
        nightStartMin = parseTime(p.getString("night_start", "22:00"), 22 * 60);
        nightEndMin = parseTime(p.getString("night_end", "07:00"), 7 * 60);
        nightManualMin = parseInt(p.getString("night_manual_min", "30"), 30);
        orientation = p.getString("orientation", "auto");
        showWeather = p.getBoolean("show_weather", true);
        weatherFahrenheit = p.getBoolean("weather_fahrenheit", false);
        showPlace = p.getBoolean("show_place", true);
        showPhotoDate = p.getBoolean("show_photo_date", false);
        showPhotoPlace = p.getBoolean("show_photo_place", false);
        dualPortrait = p.getBoolean("dual_portrait", false);
        blurBackground = p.getBoolean("blur_background", false);
        onThisDay = p.getBoolean("on_this_day", false);
        autoBrightness = p.getBoolean("auto_brightness", false);
        float ds = 1f;
        try {
            ds = Float.parseFloat(p.getString("photo_date_scale", "1"));
        } catch (Exception ignored) {
        }
        photoDateScale = ds > 0.3f && ds < 4f ? ds : 1f;
        photoInfoPos = p.getString("photo_info_pos", "auto");
        thermalEnabled = p.getBoolean("thermal_enabled", true);
        thermalBattery = parseInt(p.getString("thermal_battery", "45"), 45);
        thermalCpu = parseInt(p.getString("thermal_cpu", "70"), 70);
        widgetPos = p.getString("widget_pos", "br");
        float sc = 1f;
        try {
            sc = Float.parseFloat(p.getString("widget_scale", "1"));
        } catch (Exception ignored) {
        }
        widgetScale = sc > 0.3f && sc < 4f ? sc : 1f;
        weatherCity = p.getString("weather_city", "").trim();
        precache = p.getString("precache", "wifi");
        String cm = p.getString("cache_mb", "500");
        cacheMb = "auto".equals(cm) ? 0 : parseInt(cm, 500);
        cacheLocation = p.getString("cache_location", "internal");
        cacheRes = p.getString("cache_res", "auto");
    }

    public int screenOrientation() {
        if ("landscape".equals(orientation)) {
            return ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
        }
        if ("portrait".equals(orientation)) {
            return ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
        }
        if ("system".equals(orientation)) {
            return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        }
        return ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR;
    }

    public static Config load(Context c) {
        return new Config(PreferenceManager.getDefaultSharedPreferences(c));
    }

    public boolean hasSmb() {
        for (SmbConn c : conns) {
            if (c.isValid()) {
                return true;
            }
        }
        return false;
    }

    public boolean hasLocal() {
        return !localFolders.isEmpty();
    }

    public boolean hasImmich() {
        for (ImmichConn c : immichConns) {
            if (c.isValid()) {
                return true;
            }
        }
        return false;
    }

    /** Any network source (SMB or Immich). */
    public boolean hasRemote() {
        return hasSmb() || hasImmich();
    }

    public boolean isSourceConfigured() {
        return hasRemote() || hasLocal();
    }

    /** Changes when the connections and the index must be rebuilt. */
    public String sourceKey() {
        StringBuilder sb = new StringBuilder();
        for (SmbConn c : conns) {
            sb.append(c.host).append('|').append(c.folders).append('|').append(c.domain).append('|')
                    .append(c.user).append('|').append(c.pass).append(';');
        }
        for (ImmichConn c : immichConns) {
            sb.append(c.url).append('|').append(c.apiKey).append('|').append(c.certPin).append('|')
                    .append(c.albumIds).append(';');
        }
        return sb + "|" + localFolders + "|" + recursive;
    }

    /** Also accepts forms like "\\PC\Photos" or "smb://pc/". */
    static String clean(String s) {
        if (s == null) {
            return "";
        }
        s = s.trim().replace('\\', '/');
        if (s.toLowerCase().startsWith("smb://")) {
            s = s.substring(6);
        }
        while (s.startsWith("/")) {
            s = s.substring(1);
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    static int parseInt(String s, int def) {
        try {
            int v = Integer.parseInt(s.trim());
            return v > 0 ? v : def;
        } catch (Exception e) {
            return def;
        }
    }

    static int parseTime(String s, int def) {
        try {
            String[] a = s.trim().split(":");
            int h = Integer.parseInt(a[0].trim());
            int m = a.length > 1 ? Integer.parseInt(a[1].trim()) : 0;
            if (h < 0 || h > 23 || m < 0 || m > 59) {
                return def;
            }
            return h * 60 + m;
        } catch (Exception e) {
            return def;
        }
    }
}
