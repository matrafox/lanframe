package app.lanframe;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Photos from the albums of an Immich server (REST API, API key in the x-api-key header).
 * Downloads the "preview" rendition made by Immich (~1440 px), not the original.
 * Date and place come from Immich's exifInfo, so the photos' EXIF is not read.
 * Photo url: immich://<connection id>/<asset id>/<original file name> (name + original size
 * allow removing duplicates of the same photo on a share). Urls without a name also work.
 */
public class ImmichSource implements RemoteSource {
    public final ImmichConn conn;
    private volatile PhotoDates dates;

    public ImmichSource(ImmichConn conn) {
        this.conn = conn;
    }

    public void setDates(PhotoDates d) {
        dates = d;
    }

    @Override
    public String id() {
        return conn.id;
    }

    @Override
    public String label() {
        return conn.label();
    }

    @Override
    public int matchLength(String url) {
        return url.startsWith("immich://" + conn.id + "/") ? 10000 : -1;
    }

    // ---------- HTTP ----------

    private HttpURLConnection open(String path, String method) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(conn.url + "/api" + path).openConnection();
        Tls.setup(c, conn.certPin);
        c.setRequestMethod(method);
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setRequestProperty("x-api-key", conn.apiKey);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "LanFrame");
        return c;
    }

    private static String readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toString("UTF-8");
        } finally {
            in.close();
        }
    }

    private static void check(HttpURLConnection c, String what) throws IOException {
        int code = c.getResponseCode();
        if (code == 401 || code == 403) {
            throw new IOException(Lang.s(R.string.immich_err_key, code, what));
        }
        if (code != 200 && code != 201) {
            throw new IOException(Lang.s(R.string.immich_err_code, code, what));
        }
    }

    private String get(String path) throws IOException {
        HttpURLConnection c = open(path, "GET");
        try {
            check(c, path);
            return readAll(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    private String post(String path, String json) throws IOException {
        HttpURLConnection c = open(path, "POST");
        try {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            OutputStream os = c.getOutputStream();
            try {
                os.write(json.getBytes("UTF-8"));
            } finally {
                os.close();
            }
            check(c, path);
            return readAll(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    // ---------- albums ----------

    /**
     * Own and shared albums: {id, name, photo count}. Up to Immich v2 the shared ones need a second
     * request; from v3 on the first one already returns them, and "shared" may be rejected.
     */
    public List<String[]> listAlbums() throws IOException {
        Map<String, String[]> out = new LinkedHashMap<String, String[]>();
        for (String path : new String[]{"/albums", "/albums?shared=true"}) {
            String json;
            try {
                json = get(path);
            } catch (IOException e) {
                if (path.equals("/albums")) {
                    throw e;
                }
                FileLog.i("Immich " + conn.label() + ": no separate list of shared albums (" + e.getMessage() + ")");
                continue;
            }
            try {
                JSONArray a = new JSONArray(json);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject al = a.getJSONObject(i);
                    String id = al.optString("id");
                    if (!out.containsKey(id)) {
                        out.put(id, new String[]{id, al.optString("albumName", "?"),
                                String.valueOf(al.optInt("assetCount", 0))});
                    }
                }
            } catch (Exception e) {
                throw new IOException(Lang.s(R.string.immich_err_bad, e.getMessage()));
            }
        }
        return new ArrayList<String[]>(out.values());
    }

    // ---------- photos ----------

    @Override
    public List<PhotoRef> list() throws IOException {
        List<PhotoRef> out = new ArrayList<PhotoRef>();
        for (int i = 0; i < conn.albumIds.size(); i++) {
            String albumId = conn.albumIds.get(i);
            int before = out.size();
            try {
                JSONObject album = new JSONObject(get("/albums/" + albumId));
                JSONArray assets = album.optJSONArray("assets");
                if (assets == null || (assets.length() == 0 && album.optInt("assetCount", 0) > 0)) {
                    // newer Immich versions no longer return the assets with the album: search them
                    assets = searchAlbum(albumId);
                }
                for (int k = 0; k < assets.length(); k++) {
                    addAsset(assets.getJSONObject(k), out);
                }
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(Lang.s(R.string.immich_err_album, albumId, e.getMessage()));
            }
            String name = i < conn.albumNames.size() ? conn.albumNames.get(i) : albumId;
            FileLog.i("Immich " + conn.label() + " / " + name + ": " + (out.size() - before) + " photos");
        }
        return out;
    }

    private JSONArray searchAlbum(String albumId) throws Exception {
        JSONArray all = new JSONArray();
        int page = 1;
        while (page > 0 && page < 200) {
            String body = "{\"albumIds\":[\"" + albumId + "\"],\"type\":\"IMAGE\",\"withExif\":true,\"size\":500,\"page\":"
                    + page + "}";
            JSONObject res = new JSONObject(post("/search/metadata", body));
            JSONObject assets = res.getJSONObject("assets");
            JSONArray items = assets.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                all.put(items.get(i));
            }
            String next = assets.optString("nextPage", null);
            page = next == null || "null".equals(next) || next.isEmpty() ? 0 : Integer.parseInt(next);
        }
        return all;
    }

    private void addAsset(JSONObject a, List<PhotoRef> out) {
        if (!"IMAGE".equals(a.optString("type", "IMAGE")) || a.optBoolean("isTrashed", false)) {
            return;
        }
        String id = a.optString("id");
        if (id.isEmpty()) {
            return;
        }
        // the checksum changes when the photo is replaced: convert it again
        long version = a.optString("checksum", a.optString("updatedAt", "")).hashCode();
        // name + original size: the same photo on an SMB share appears only once (see PhotoRepository.dedupe)
        String orig = a.optString("originalFileName", "").replace('/', '_').trim();
        JSONObject ex = a.optJSONObject("exifInfo");
        long size = ex != null && !ex.isNull("fileSizeInByte") ? ex.optLong("fileSizeInByte", 0) : 0;
        PhotoRef ref = new PhotoRef("immich://" + conn.id + "/" + id + (orig.isEmpty() ? "" : "/" + orig), size, version);
        out.add(ref);

        PhotoDates pd = dates;
        if (pd != null && pd.needsBackfill(ref.key(), true)) {
            JSONObject exif = a.optJSONObject("exifInfo");
            PhotoDates.Extracted e = new PhotoDates.Extracted();
            String when = exif != null ? exif.optString("dateTimeOriginal", "") : "";
            if (when.length() < 10 || "null".equals(when)) {
                when = a.optString("localDateTime", a.optString("fileCreatedAt", ""));
            }
            if (when.length() >= 10 && when.substring(0, 10).matches("(19|20)\\d{2}-\\d{2}-\\d{2}")) {
                e.date = when.substring(0, 10);
            }
            if (exif != null && !exif.isNull("latitude") && !exif.isNull("longitude")) {
                e.gps = String.format(java.util.Locale.US, "%.5f,%.5f",
                        exif.optDouble("latitude"), exif.optDouble("longitude"));
            }
            pd.put(ref.key(), e);
            if (exif != null) {
                String city = exif.isNull("city") ? "" : exif.optString("city", "");
                String country = exif.isNull("country") ? "" : exif.optString("country", "");
                if (city.length() > 0) {
                    pd.setPlace(ref.key(), PlaceResolver.withCountry(city, country));
                }
            }
        }
    }

    @Override
    public void download(PhotoRef ref, File dest) throws IOException {
        String rest = ref.url.substring(("immich://" + conn.id + "/").length());
        int slash = rest.indexOf('/');
        String assetId = slash >= 0 ? rest.substring(0, slash) : rest;
        HttpURLConnection c = open("/assets/" + assetId + "/thumbnail?size=preview", "GET");
        c.setRequestProperty("Accept", "image/*");
        try {
            check(c, "/assets/" + assetId + "/thumbnail");
            InputStream in = c.getInputStream();
            try {
                OutputStream os = new FileOutputStream(dest);
                try {
                    byte[] buf = new byte[32 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        os.write(buf, 0, n);
                    }
                } finally {
                    os.close();
                }
            } finally {
                in.close();
            }
        } catch (IOException e) {
            dest.delete();
            throw e;
        } finally {
            c.disconnect();
        }
    }
}
