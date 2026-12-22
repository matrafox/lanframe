package app.lanframe;

import android.content.Context;
import android.location.Address;
import android.location.Geocoder;

import org.json.JSONObject;

import java.util.List;
import java.util.Locale;

/**
 * Coordinates -> place name ("Nikiti, Greece"). First the system Geocoder (Google), then
 * OpenStreetMap Nominatim (free, no account; at most 1 request/second, so the caller waits).
 * Runs on a background thread. Returns null if it cannot be resolved now (retried later).
 */
public final class PlaceResolver {

    private PlaceResolver() {
    }

    /** true if the result came from Nominatim (the caller must wait 1 s). */
    public static boolean lastWasNetwork;

    public static String resolve(Context c, double lat, double lon) {
        lastWasNetwork = false;
        if (Geocoder.isPresent()) {
            try {
                List<Address> list = new Geocoder(c, Lang.locale(c)).getFromLocation(lat, lon, 1);
                if (list != null && !list.isEmpty()) {
                    Address a = list.get(0);
                    String n = first(a.getLocality(), a.getSubAdminArea(), a.getAdminArea());
                    if (n != null) {
                        return withCountry(n, a.getCountryName());
                    }
                }
            } catch (Exception e) {
                FileLog.i("Geocoder unavailable (" + e.getMessage() + "), using OpenStreetMap");
            }
        }
        try {
            lastWasNetwork = true;
            String url = String.format(Locale.US,
                    "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=10&accept-language=" + Lang.code(c) + "&lat=%.4f&lon=%.4f",
                    lat, lon);
            JSONObject o = new JSONObject(Http.get(url));
            JSONObject a = o.optJSONObject("address");
            if (a == null) {
                return "";
            }
            String n = first(a.optString("city", null), a.optString("town", null), a.optString("village", null),
                    a.optString("municipality", null), a.optString("county", null), a.optString("state", null));
            return n == null ? "" : withCountry(n, a.optString("country", null));
        } catch (Exception e) {
            FileLog.e("Cannot resolve place " + lat + "," + lon, e);
            return null;
        }
    }

    private static String first(String... values) {
        for (String v : values) {
            if (v != null && v.trim().length() > 0) {
                return v.trim();
            }
        }
        return null;
    }

    /** The country is shown only when it is not the tablet's own country. */
    public static String withCountry(String place, String country) {
        if (country == null || country.isEmpty() || isHomeCountry(country)) {
            return place;
        }
        return place + ", " + country;
    }

    /** Compares with the device country's name in the app language, English and the device language. */
    private static boolean isHomeCountry(String country) {
        Locale sys = Lang.systemLocale();
        if (sys.getCountry().isEmpty()) {
            return false;
        }
        Locale home = new Locale("", sys.getCountry());
        for (Locale in : new Locale[]{Lang.current(), Locale.ENGLISH, sys}) {
            if (country.equalsIgnoreCase(home.getDisplayCountry(in))) {
                return true;
            }
        }
        return false;
    }
}
