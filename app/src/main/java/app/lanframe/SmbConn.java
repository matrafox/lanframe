package app.lanframe;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** An SMB connection: server + account + selected folders. There can be several (PC, NAS, another user). */
public class SmbConn {
    public static final String PREF_KEY = "smb_conns";

    public String id;
    public String name = "";
    public String host = "";
    public String user = "";
    public String pass = "";
    public String domain = "";
    public List<String> folders = new ArrayList<String>();

    public static SmbConn create() {
        SmbConn c = new SmbConn();
        c.id = Long.toHexString(System.currentTimeMillis()) + Integer.toHexString(new Random().nextInt(0xffff));
        return c;
    }

    public boolean isValid() {
        return host.length() > 0 && !folders.isEmpty();
    }

    public String label() {
        return name.trim().isEmpty() ? host : name.trim();
    }

    public List<String> smbUrls() {
        List<String> out = new ArrayList<String>();
        for (String f : folders) {
            out.add("smb://" + host + "/" + f + "/");
        }
        return out;
    }

    /** true if the photo url is inside one of this connection's folders. */
    public int matchLength(String url) {
        int best = -1;
        String u = url.toLowerCase();
        for (String base : smbUrls()) {
            if (u.startsWith(base.toLowerCase()) && base.length() > best) {
                best = base.length();
            }
        }
        return best;
    }

    public JSONObject toJson() throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("host", host);
        o.put("user", user);
        o.put("pass", pass);
        o.put("domain", domain);
        JSONArray f = new JSONArray();
        for (String s : folders) {
            f.put(s);
        }
        o.put("folders", f);
        return o;
    }

    public static SmbConn fromJson(JSONObject o) {
        SmbConn c = new SmbConn();
        c.id = o.optString("id", Long.toHexString(System.nanoTime()));
        c.name = o.optString("name", "");
        c.host = Config.clean(o.optString("host", ""));
        c.user = o.optString("user", "").trim();
        c.pass = o.optString("pass", "");
        c.domain = o.optString("domain", "").trim();
        JSONArray f = o.optJSONArray("folders");
        if (f != null) {
            for (int i = 0; i < f.length(); i++) {
                String s = Config.clean(f.optString(i, ""));
                if (s.length() > 0 && !c.folders.contains(s)) {
                    c.folders.add(s);
                }
            }
        }
        return c;
    }

    /** Folder list from text: one folder per line; also accepts "\\PC\Share\Sub". */
    public void setFoldersFromText(String text) {
        folders = new ArrayList<String>();
        for (String line : text.split("[\\r\\n;]+")) {
            String s = Config.clean(line);
            if (s.length() > 0 && !folders.contains(s)) {
                folders.add(s);
            }
        }
    }

    public static List<SmbConn> loadAll(SharedPreferences p) {
        List<SmbConn> out = new ArrayList<SmbConn>();
        try {
            JSONArray a = new JSONArray(p.getString(PREF_KEY, "[]"));
            for (int i = 0; i < a.length(); i++) {
                out.add(fromJson(a.getJSONObject(i)));
            }
        } catch (Exception e) {
            FileLog.e("Corrupt SMB connections", e);
        }
        return out;
    }

    public static void saveAll(SharedPreferences p, List<SmbConn> conns) {
        JSONArray a = new JSONArray();
        try {
            for (SmbConn c : conns) {
                a.put(c.toJson());
            }
        } catch (Exception e) {
            FileLog.e("Cannot save the connections", e);
        }
        p.edit().putString(PREF_KEY, a.toString()).commit();
    }
}
