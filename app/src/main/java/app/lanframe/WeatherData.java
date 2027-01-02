package app.lanframe;

import android.content.Context;
import android.preference.PreferenceManager;

import org.json.JSONObject;

/** Current weather + today + tomorrow. Kept in preferences so it shows without internet. */
public class WeatherData {
    public double tempNow;
    public int codeNow;
    public boolean isDay;
    public double maxToday;
    public double minToday;
    public int codeTomorrow;
    public double maxTomorrow;
    public double minTomorrow;
    public long fetchedAt;
    public String place = "";

    private static final String KEY = "weather_cache";

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("tempNow", tempNow);
        o.put("codeNow", codeNow);
        o.put("isDay", isDay);
        o.put("maxToday", maxToday);
        o.put("minToday", minToday);
        o.put("codeTomorrow", codeTomorrow);
        o.put("maxTomorrow", maxTomorrow);
        o.put("minTomorrow", minTomorrow);
        o.put("fetchedAt", fetchedAt);
        o.put("place", place);
        return o;
    }

    public static WeatherData fromJson(JSONObject o) {
        WeatherData d = new WeatherData();
        d.tempNow = o.optDouble("tempNow");
        d.codeNow = o.optInt("codeNow");
        d.isDay = o.optBoolean("isDay", true);
        d.maxToday = o.optDouble("maxToday");
        d.minToday = o.optDouble("minToday");
        d.codeTomorrow = o.optInt("codeTomorrow");
        d.maxTomorrow = o.optDouble("maxTomorrow");
        d.minTomorrow = o.optDouble("minTomorrow");
        d.fetchedAt = o.optLong("fetchedAt");
        d.place = o.optString("place", "");
        return d;
    }

    public void save(Context c) {
        try {
            PreferenceManager.getDefaultSharedPreferences(c).edit().putString(KEY, toJson().toString()).commit();
        } catch (Exception e) {
            FileLog.e("Cannot save the weather", e);
        }
    }

    public static WeatherData loadCached(Context c) {
        String s = PreferenceManager.getDefaultSharedPreferences(c).getString(KEY, null);
        if (s == null) {
            return null;
        }
        try {
            return fromJson(new JSONObject(s));
        } catch (Exception e) {
            return null;
        }
    }

    public String currentTemperature(boolean fahrenheit) {
        return deg(tempNow, fahrenheit) + (fahrenheit ? "F" : "C");
    }

    public static String range(double high, double low, boolean fahrenheit) {
        return deg(high, fahrenheit) + " / " + deg(low, fahrenheit);
    }

    /** Keep API and cached values in Celsius. Round only after conversion. */
    private static String deg(double celsius, boolean fahrenheit) {
        double value = fahrenheit ? celsius * 9.0 / 5.0 + 32 : celsius;
        return Math.round(value) + "\u00B0";
    }
}
