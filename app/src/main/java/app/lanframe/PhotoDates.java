package app.lanframe;

import android.media.ExifInterface;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Per-photo info (key = PhotoRef.key()), kept separately because cached photos are re-encoded
 * and lose their EXIF: date taken, GPS coordinates, place name.
 * Append-only text file in filesDir (the last line for a key wins):
 *   "key \t date \t gps \t place"   date: yyyy-MM-dd or "?";  gps: "" = not read, "-" = none, "lat,lon"
 *   "#place \t lat2,lon2 \t name"   place-name cache on rounded coordinates (~1 km)
 */
public final class PhotoDates {
    public static final String UNKNOWN = "?";
    private static final Pattern NAME_DATE =
            Pattern.compile("(?<!\\d)((?:19|20)\\d{2})[-_.]?(0[1-9]|1[0-2])[-_.]?(0[1-9]|[12]\\d|3[01])(?!\\d)");

    private static final class Meta {
        String date;
        String gps = "";
        String place = "";
    }

    /** Result of reading EXIF from an original. */
    public static final class Extracted {
        public String date = UNKNOWN;
        public String gps = "-";
    }

    private final File file;
    private final Map<String, Meta> map = new HashMap<String, Meta>();
    private final Map<String, String> places = new HashMap<String, String>();

    public PhotoDates(File file) {
        this.file = file;
        load();
    }

    private void load() {
        if (!file.exists()) {
            return;
        }
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(file), "UTF-8"));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    String[] a = line.split("\t", -1);
                    if (a.length >= 3 && "#place".equals(a[0])) {
                        places.put(a[1], a[2]);
                    } else if (a.length >= 2) {
                        Meta m = new Meta();
                        m.date = a[1];
                        m.gps = a.length > 2 ? a[2] : "";
                        m.place = a.length > 3 ? a[3] : "";
                        map.put(a[0], m);
                    }
                }
            } finally {
                br.close();
            }
        } catch (Exception e) {
            FileLog.e("Cannot read the photo info", e);
        }
    }

    private void append(String line) {
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(file, true), "UTF-8");
            try {
                w.write(line + "\n");
            } finally {
                w.close();
            }
        } catch (Exception e) {
            FileLog.e("Cannot save the photo info", e);
        }
    }

    private void save(String key, Meta m) {
        append(key + "\t" + m.date + "\t" + m.gps + "\t" + m.place.replace('\t', ' '));
    }

    public synchronized boolean has(String key) {
        Meta m = map.get(key);
        return m != null && m.date != null;
    }

    public synchronized String get(String key) {
        Meta m = map.get(key);
        return m != null ? m.date : null;
    }

    /** Must the original be read again? (date missing, or place wanted and GPS not read yet) */
    public synchronized boolean needsBackfill(String key, boolean wantGps) {
        Meta m = map.get(key);
        return m == null || m.date == null || (wantGps && m.gps.isEmpty());
    }

    public synchronized void put(String key, Extracted e) {
        Meta m = map.get(key);
        if (m == null) {
            m = new Meta();
            map.put(key, m);
        }
        m.date = e.date;
        m.gps = e.gps;
        save(key, m);
    }

    /** The photo's coordinates, or null. */
    public synchronized double[] gps(String key) {
        Meta m = map.get(key);
        if (m == null || m.gps.isEmpty() || "-".equals(m.gps)) {
            return null;
        }
        try {
            String[] p = m.gps.split(",");
            return new double[]{Double.parseDouble(p[0]), Double.parseDouble(p[1])};
        } catch (Exception ex) {
            return null;
        }
    }

    public synchronized String place(String key) {
        Meta m = map.get(key);
        return m != null ? m.place : "";
    }

    public synchronized void setPlace(String key, String name) {
        Meta m = map.get(key);
        if (m == null || name == null || name.equals(m.place)) {
            return;
        }
        m.place = name;
        save(key, m);
    }

    public static String coordKey(double lat, double lon) {
        return String.format(Locale.US, "%.2f,%.2f", lat, lon);
    }

    public synchronized String cachedPlace(String coordKey) {
        return places.get(coordKey);
    }

    public synchronized void cachePlace(String coordKey, String name) {
        places.put(coordKey, name);
        append("#place\t" + coordKey + "\t" + name.replace('\t', ' '));
    }

    /** Cache file name is "<key>_<resolution>.img". */
    public static String keyOfCacheFile(File f) {
        if (f == null) {
            return null;
        }
        String n = f.getName();
        int i = n.indexOf('_');
        return i > 0 ? n.substring(0, i) : null;
    }

    /** EXIF: date (DateTimeOriginal / DateTime, otherwise from the file name) and GPS. */
    public static Extracted extract(File original, String fileName) {
        Extracted out = new Extracted();
        try {
            ExifInterface exif = new ExifInterface(original.getPath());
            for (String tag : new String[]{"DateTimeOriginal", ExifInterface.TAG_DATETIME}) {
                String v = exif.getAttribute(tag);
                if (v != null && v.length() >= 10 && !v.startsWith("0000")) {
                    String d = v.substring(0, 10).replace(':', '-');
                    if (d.matches("(19|20)\\d{2}-\\d{2}-\\d{2}")) {
                        out.date = d;
                        break;
                    }
                }
            }
            float[] ll = new float[2];
            if (exif.getLatLong(ll) && !(ll[0] == 0f && ll[1] == 0f)) {
                out.gps = String.format(Locale.US, "%.5f,%.5f", ll[0], ll[1]);
            }
        } catch (Exception ignored) {
        }
        if (UNKNOWN.equals(out.date) && fileName != null) {
            Matcher m = NAME_DATE.matcher(fileName);
            if (m.find()) {
                out.date = m.group(1) + "-" + m.group(2) + "-" + m.group(3);
            }
        }
        return out;
    }

    /** Cache keys of the photos taken on this day (month and day of "today") in earlier years. */
    public synchronized java.util.Set<String> keysOnThisDay(String today) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        for (Map.Entry<String, Meta> e : map.entrySet()) {
            if (yearsAgo(e.getValue().date, today) > 0) {
                out.add(e.getKey());
            }
        }
        return out;
    }

    /** Whole years between two dates (yyyy-MM-dd) on the same day of the year; 0 = another day. */
    public static int yearsAgo(String iso, String today) {
        if (iso == null || iso.length() != 10 || today.length() != 10 || !iso.substring(4).equals(today.substring(4))) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(today.substring(0, 4)) - Integer.parseInt(iso.substring(0, 4)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static String today() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new java.util.Date());
    }

    /** "2023-08-26" -> "26 August 2023" (in the app language). */
    public static String format(String iso) {
        try {
            SimpleDateFormat in = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            return new SimpleDateFormat("d MMMM yyyy", Lang.current()).format(in.parse(iso));
        } catch (Exception e) {
            return iso;
        }
    }

    public static String nameOf(String url) {
        return url.substring(url.lastIndexOf('/') + 1);
    }
}
