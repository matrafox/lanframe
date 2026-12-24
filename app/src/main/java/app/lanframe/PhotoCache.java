package app.lanframe;

import android.content.Context;
import android.os.Environment;
import android.graphics.Bitmap;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Local cache of downloaded photos, with a size limit (LRU by access time). */
public class PhotoCache {
    private final File dir;
    private volatile long maxBytes;
    /** Target side (= the screen's long side). Part of the file name. */
    private volatile int side = 1280;
    private volatile PhotoDates dates;

    public void setDates(PhotoDates d) {
        dates = d;
    }

    public PhotoCache(File dir, long maxBytes) {
        this.dir = dir;
        this.maxBytes = maxBytes;
        dir.mkdirs();
        cleanupOldFormat();
    }

    public File getDir() {
        return dir;
    }

    /**
     * "internal" = app memory; "sd" = the app folder on the SD card (no permission needed
     * on Android 4.4). Falls back to internal memory when there is no card.
     * Uses the DATA (files) folders, not the cache ones: Android clears cache folders on its own
     * when space runs low (e.g. during installs), data stays until uninstall.
     */
    public static File resolveDir(Context c, String location) {
        if ("sd".equals(location)) {
            File sd = sdCacheDir(c);
            if (sd != null) {
                return new File(sd, "photos");
            }
        } else if ("primary".equals(location)) {
            File p = primaryDir(c);
            if (p != null) {
                return new File(p, "photos");
            }
        }
        return new File(c.getFilesDir(), "photos");
    }

    /** The tablet's primary storage (/mnt/sdcard), app folder. */
    public static File primaryDir(Context c) {
        File d = c.getExternalFilesDir(null);
        if (d != null && Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
            d.mkdirs();
            if (d.canWrite()) {
                return d;
            }
        }
        return null;
    }

    /** The app folder on the removable SD card, or null if missing / not writable. */
    public static File sdCacheDir(Context c) {
        File[] dirs = c.getExternalFilesDirs(null);
        if (dirs != null) {
            for (int i = 1; i < dirs.length; i++) {
                File d = dirs[i];
                if (d != null && Environment.MEDIA_MOUNTED.equals(Environment.getStorageState(d))) {
                    d.mkdirs();
                    if (d.canWrite()) {
                        return d;
                    }
                }
            }
        }
        return legacySdDir(c);
    }

    /**
     * Old firmware (e.g. Allwinner) mounts the card directly (e.g. /mnt/extsd) without reporting
     * it as secondary storage. Look for the mount point and test writing.
     */
    private static File legacySdDir(Context c) {
        java.util.LinkedHashSet<String> roots = new java.util.LinkedHashSet<String>();
        String env = System.getenv("SECONDARY_STORAGE");
        if (env != null) {
            for (String r : env.split(":")) {
                roots.add(r);
            }
        }
        try {
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader("/proc/mounts"));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    String[] f = line.split(" ");
                    // 179:* = mmcblk (SD card); skip asec / secure
                    if (f.length > 2 && f[0].startsWith("/dev/block/vold/179:") && !f[1].contains("secure")
                            && !f[1].contains("asec")) {
                        roots.add(f[1]);
                    }
                }
            } finally {
                br.close();
            }
        } catch (IOException ignored) {
        }
        for (String r : new String[]{"/mnt/extsd", "/storage/extsd", "/storage/sdcard1", "/mnt/sdcard2",
                "/mnt/external_sd", "/storage/external_SD", "/mnt/ext_sdcard"}) {
            roots.add(r);
        }
        String primary = canonical(Environment.getExternalStorageDirectory());
        for (String r : roots) {
            File root = new File(r);
            if (!root.isDirectory() || canonical(root).equals(primary)) {
                continue;
            }
            File d = new File(root, "Android/data/" + c.getPackageName() + "/files");
            d.mkdirs();
            File probe = new File(d, ".probe");
            try {
                if (probe.createNewFile() || probe.exists()) {
                    probe.delete();
                    return d;
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    private static String canonical(File f) {
        try {
            return f.getCanonicalPath();
        } catch (IOException e) {
            return f.getPath();
        }
    }

    /** Moves the converted photos to another location (rename, or copy + delete). */
    public static int moveAll(File from, File to) {
        File[] fs = from.listFiles();
        if (fs == null || from.equals(to)) {
            return 0;
        }
        to.mkdirs();
        int n = 0;
        for (File f : fs) {
            if (!f.getName().endsWith(".img")) {
                f.delete();
                continue;
            }
            File dest = new File(to, f.getName());
            if (f.renameTo(dest) || copyAndDelete(f, dest)) {
                n++;
            }
        }
        return n;
    }

    private static boolean copyAndDelete(File src, File dest) {
        File part = new File(dest.getPath() + ".part");
        try {
            java.io.InputStream in = new java.io.FileInputStream(src);
            try {
                OutputStream os = new FileOutputStream(part);
                try {
                    byte[] buf = new byte[64 * 1024];
                    int r;
                    while ((r = in.read(buf)) > 0) {
                        os.write(buf, 0, r);
                    }
                } finally {
                    os.close();
                }
            } finally {
                in.close();
            }
            if (part.renameTo(dest)) {
                src.delete();
                return true;
            }
        } catch (IOException e) {
            FileLog.e("Cannot move " + src.getName(), e);
        }
        part.delete();
        return false;
    }

    /**
     * On another tablet (another screen) the file names change, so photos are converted again
     * at the new resolution; the old ones leave the cache through LRU.
     */
    public void setTargetSide(int s) {
        side = s;
    }

    public int getTargetSide() {
        return side;
    }

    /** Side of the cached photos, from the setting and the screen's long side. */
    public static int sideFor(String cacheRes, int screenSide) {
        if ("1.5".equals(cacheRes)) {
            return Math.round(screenSide * 1.5f);
        }
        try {
            return Math.max(screenSide, Integer.parseInt(cacheRes));
        } catch (NumberFormatException e) {
            return screenSide;
        }
    }

    /** Deletes photos converted at another resolution than the current one (wasted space). */
    public int purgeOtherSides() {
        File[] fs = dir.listFiles();
        if (fs == null) {
            return 0;
        }
        String suffix = "_" + side + ".img";
        int n = 0;
        for (File f : fs) {
            String name = f.getName();
            if (name.endsWith(".img") && !name.endsWith(suffix) && f.delete()) {
                n++;
            }
        }
        if (n > 0) {
            FileLog.i("Cache: deleted " + n + " photos converted at another resolution");
        }
        return n;
    }

    private File fileFor(PhotoRef r) {
        return new File(dir, r.key() + "_" + side + ".img");
    }

    /** Deletes files without a resolution in the name and leftovers of interrupted downloads. */
    private void cleanupOldFormat() {
        File[] fs = dir.listFiles();
        if (fs == null) {
            return;
        }
        int n = 0;
        for (File f : fs) {
            String name = f.getName();
            if (name.matches("[0-9a-f]{32}\\.img") || name.endsWith(".tmp") || name.endsWith(".part")) {
                if (f.delete()) {
                    n++;
                }
            }
        }
        if (n > 0) {
            FileLog.i("Cache: deleted " + n + " stale files");
        }
    }

    private static final long RESERVE_BYTES = 500L * 1024 * 1024;

    /** 0 = automatic: all free space on the tablet, keeping a 500 MB reserve. */
    public void setMaxBytes(long b) {
        maxBytes = b;
    }

    /** The chosen limit, but never more than fits (always keeps 500 MB free on the tablet). */
    public long effectiveMax() {
        long fits = Math.max(100L * 1024 * 1024, sizeBytes() + dir.getUsableSpace() - RESERVE_BYTES);
        return maxBytes > 0 ? Math.min(maxBytes, fits) : fits;
    }

    /** Checks without touching the access time (keeps the LRU order). */
    public boolean has(PhotoRef r) {
        File f = fileFor(r);
        return f.exists() && f.length() > 0;
    }

    public long sizeBytes() {
        long total = 0;
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                total += f.length();
            }
        }
        return total;
    }

    /** Above 90% of the limit: precache stops so it does not evict its own photos (LRU). */
    public boolean isNearlyFull() {
        return sizeBytes() > effectiveMax() * 9 / 10;
    }

    public File get(PhotoRef r) {
        File f = fileFor(r);
        if (f.exists() && f.length() > 0) {
            f.setLastModified(System.currentTimeMillis());
            return f;
        }
        return null;
    }

    /**
     * Downloads the original, downscales it once (rotated per EXIF) and keeps only the reduced
     * JPEG. Covers both orientations and both fit/fill modes.
     * Returns null if the downloaded file is not a valid image (not a network error).
     */
    public File put(PhotoRef r, RemoteSource src) throws IOException {
        int longSide = side;
        String uniq = r.key() + "." + System.nanoTime();
        File tmp;
        boolean temporary;
        if (r.isLocal()) {
            // local photo: read it directly, no copy
            tmp = r.localFile;
            temporary = false;
            if (!tmp.exists()) {
                return null;
            }
        } else {
            tmp = new File(dir, uniq + ".tmp");
            temporary = true;
            src.download(r, tmp);
        }
        File f = fileFor(r);
        File part = new File(dir, uniq + ".part");
        try {
            PhotoDates pd = dates;
            if (pd != null && !r.url.startsWith("immich://") && pd.needsBackfill(r.key(), true)) {
                // before conversion: EXIF (date, GPS) only exists in the original
                pd.put(r.key(), PhotoDates.extract(tmp, PhotoDates.nameOf(r.url)));
            }
            Bitmap b = BitmapLoader.load(tmp, longSide, longSide, true);
            if (b == null) {
                FileLog.i("Invalid file, skipping: " + r.url);
                return null;
            }
            try {
                OutputStream os = new FileOutputStream(part);
                try {
                    b.compress(Bitmap.CompressFormat.JPEG, 95, os);
                } finally {
                    os.close();
                }
            } finally {
                b.recycle();
            }
            if (!part.renameTo(f)) {
                throw new IOException("Cannot save to cache: " + f);
            }
            FileLog.i("Cache: " + (f.length() / 1024) + " KB (original " + (tmp.length() / 1024) + " KB)");
        } finally {
            if (temporary) {
                tmp.delete();
            }
            part.delete();
        }
        trim();
        return f;
    }

    public List<File> listCached() {
        List<File> out = new ArrayList<File>();
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.getName().endsWith(".img")) {
                    out.add(f);
                }
            }
        }
        return out;
    }

    private void trim() {
        File[] fs = dir.listFiles();
        if (fs == null) {
            return;
        }
        long total = 0;
        for (File f : fs) {
            total += f.length();
        }
        long max = effectiveMax();
        if (total <= max) {
            return;
        }
        Arrays.sort(fs, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.lastModified() < b.lastModified() ? -1 : (a.lastModified() == b.lastModified() ? 0 : 1);
            }
        });
        for (File f : fs) {
            if (total <= max) {
                break;
            }
            long len = f.length();
            if (f.delete()) {
                total -= len;
            }
        }
    }

    /** Like randomCached, but avoids the excluded files (when possible). */
    public File randomCachedExcept(java.util.Random rnd, java.util.Set<String> exclude) {
        List<File> l = new ArrayList<File>();
        for (File f : listCached()) {
            if (!HiddenPhotos.isHiddenKey(PhotoDates.keyOfCacheFile(f))) {
                l.add(f);
            }
        }
        if (l.isEmpty()) {
            return null;
        }
        Collections.shuffle(l, rnd);
        for (File f : l) {
            if (!exclude.contains(f.getName())) {
                return f;
            }
        }
        return l.get(0);
    }

    public File randomCached(java.util.Random rnd) {
        List<File> l = listCached();
        if (l.isEmpty()) {
            return null;
        }
        Collections.shuffle(l, rnd);
        return l.get(0);
    }
}
