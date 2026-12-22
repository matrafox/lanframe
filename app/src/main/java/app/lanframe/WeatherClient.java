package app.lanframe;

import android.content.Context;
import android.content.SharedPreferences;
import android.location.Address;
import android.location.Geocoder;
import android.preference.PreferenceManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URLEncoder;
import java.util.List;
import java.util.Locale;

/** Open-Meteo: no account and no API key. Runs on a background thread. */
public final class WeatherClient {
    private WeatherClient() {
    }

    public static WeatherData fetch(double lat, double lon) throws Exception {
        String url = String.format(Locale.US,
                "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
                        + "&current=temperature_2m,weather_code,is_day"
                        + "&daily=weather_code,temperature_2m_max,temperature_2m_min"
                        + "&timezone=auto&forecast_days=2",
                lat, lon);
        JSONObject o = new JSONObject(Http.get(url));
        JSONObject cur = o.getJSONObject("current");
        JSONObject daily = o.getJSONObject("daily");
        JSONArray codes = daily.getJSONArray("weather_code");
        JSONArray max = daily.getJSONArray("temperature_2m_max");
        JSONArray min = daily.getJSONArray("temperature_2m_min");

        WeatherData d = new WeatherData();
        d.tempNow = cur.getDouble("temperature_2m");
        d.codeNow = cur.getInt("weather_code");
        d.isDay = cur.optInt("is_day", 1) == 1;
        d.maxToday = max.getDouble(0);
        d.minToday = min.getDouble(0);
        d.codeTomorrow = codes.getInt(1);
        d.maxTomorrow = max.getDouble(1);
        d.minTomorrow = min.getDouble(1);
        d.fetchedAt = System.currentTimeMillis();
        return d;
    }

    /** City from settings -> coordinates. The result is remembered so it is not looked up on every update. */
    public static double[] geocode(Context c, String city) throws Exception {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(c);
        if (city.equalsIgnoreCase(p.getString("geo_city", ""))) {
            return new double[]{Double.parseDouble(p.getString("geo_lat", "0")),
                    Double.parseDouble(p.getString("geo_lon", "0"))};
        }
        String url = "https://geocoding-api.open-meteo.com/v1/search?count=1&language=ro&format=json&name="
                + URLEncoder.encode(city, "UTF-8");
        JSONObject o = new JSONObject(Http.get(url));
        JSONArray res = o.optJSONArray("results");
        if (res == null || res.length() == 0) {
            throw new IOException("City not found: " + city);
        }
        JSONObject r = res.getJSONObject(0);
        double lat = r.getDouble("latitude");
        double lon = r.getDouble("longitude");
        p.edit().putString("geo_city", city).putString("geo_lat", String.valueOf(lat))
                .putString("geo_lon", String.valueOf(lon)).putString("geo_name", r.optString("name", city)).commit();
        FileLog.i("Oras " + city + " -> " + r.optString("name") + " " + lat + "," + lon);
        return new double[]{lat, lon};
    }

    /** Name of the manually entered city (as returned by Open-Meteo). */
    public static String cityName(Context c, String fallback) {
        return PreferenceManager.getDefaultSharedPreferences(c).getString("geo_name", fallback);
    }

    /** Coordinates -> town, via the system Geocoder. The result is remembered. Empty if it does not work. */
    public static String placeName(Context c, double lat, double lon) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(c);
        String key = String.format(Locale.US, "%.2f,%.2f", lat, lon);
        if (key.equals(p.getString("rev_key", ""))) {
            return p.getString("rev_name", "");
        }
        if (!Geocoder.isPresent()) {
            return "";
        }
        try {
            List<Address> list = new Geocoder(c, Lang.locale(c)).getFromLocation(lat, lon, 1);
            if (list != null && !list.isEmpty()) {
                Address a = list.get(0);
                String n = a.getLocality();
                if (n == null) {
                    n = a.getSubAdminArea();
                }
                if (n == null) {
                    n = a.getAdminArea();
                }
                if (n != null) {
                    p.edit().putString("rev_key", key).putString("rev_name", n).commit();
                    return n;
                }
            }
        } catch (Exception e) {
            FileLog.e("Cannot resolve the location name", e);
        }
        return "";
    }

    /** WMO codes -> icon. */
    public static int icon(int code, boolean day) {
        if (code == 0) {
            return day ? R.drawable.wx_sun : R.drawable.wx_moon;
        }
        if (code <= 2) {
            return R.drawable.wx_partly;
        }
        if (code == 3) {
            return R.drawable.wx_cloud;
        }
        if (code == 45 || code == 48) {
            return R.drawable.wx_fog;
        }
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) {
            return R.drawable.wx_snow;
        }
        if (code >= 95) {
            return R.drawable.wx_thunder;
        }
        if (code >= 51) {
            return R.drawable.wx_rain;
        }
        return R.drawable.wx_cloud;
    }
}
