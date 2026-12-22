package app.lanframe;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** A connection to an Immich server: address + API key + selected albums. */
public class ImmichConn {
    public static final String PREF_KEY = "immich_conns";

    public String id;
    public String name = "";
    public String url = "";
    public String apiKey = "";
    /** SHA-256 fingerprint of a self-signed certificate confirmed by the user; "" = none (see Tls). */
    public String certPin = "";
    public List<String> albumIds = new ArrayList<String>();
    public List<String> albumNames = new ArrayList<String>();

    public static ImmichConn create() {
        ImmichConn c = new ImmichConn();
        c.id = "im" + Long.toHexString(System.currentTimeMillis()) + Integer.toHexString(new Random().nextInt(0xffff));
        return c;
    }

    public boolean isValid() {
        return url.length() > 0 && apiKey.length() > 0 && !albumIds.isEmpty();
    }

    public String label() {
        return name.trim().isEmpty() ? url : name.trim();
    }

    public boolean isHttps() {
        return url.startsWith("https://");
    }

    /** "192.168.1.10:2283/" -> "http://192.168.1.10:2283"; also strips a trailing "/api". */
    public static String normalizeUrl(String u) {
        u = u.trim();
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (u.endsWith("/api")) {
            u = u.substring(0, u.length() - 4);
        }
        if (u.length() > 0 && !u.startsWith("http://") && !u.startsWith("https://")) {
            u = "http://" + u;
        }
        return u;
    }

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("url", url);
        o.put("apiKey", apiKey);
        o.put("certPin", certPin);
        JSONArray a = new JSONArray();
        for (int i = 0; i < albumIds.size(); i++) {
            JSONObject al = new JSONObject();
            al.put("id", albumIds.get(i));
            al.put("name", i < albumNames.size() ? albumNames.get(i) : "");
            a.put(al);
        }
        o.put("albums", a);
        return o;
    }

    public static ImmichConn fromJson(JSONObject o) {
        ImmichConn c = new ImmichConn();
        c.id = o.optString("id", "im" + Long.toHexString(System.nanoTime()));
        c.name = o.optString("name", "");
        c.url = normalizeUrl(o.optString("url", ""));
        c.apiKey = o.optString("apiKey", "").trim();
        c.certPin = Tls.normalizePin(o.optString("certPin", ""));
        JSONArray a = o.optJSONArray("albums");
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject al = a.optJSONObject(i);
                if (al != null && al.optString("id", "").length() > 0) {
                    c.albumIds.add(al.optString("id"));
                    c.albumNames.add(al.optString("name", ""));
                }
            }
        }
        return c;
    }

    public static List<ImmichConn> loadAll(SharedPreferences p) {
        List<ImmichConn> out = new ArrayList<ImmichConn>();
        try {
            JSONArray a = new JSONArray(p.getString(PREF_KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                out.add(fromJson(a.getJSONObject(i)));
            }
        } catch (Exception e) {
            FileLog.e("Corrupt Immich connections", e);
        }
        return out;
    }

    public static void saveAll(SharedPreferences p, List<ImmichConn> conns) {
        JSONArray a = new JSONArray();
        try {
            for (ImmichConn c : conns) {
                a.put(c.toJson());
            }
        } catch (Exception e) {
            FileLog.e("Cannot save the Immich connections", e);
        }
        p.edit().putString(PREF_KEY, a.toString()).commit();
    }
}
