package app.lanframe;

import android.graphics.Bitmap;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Photos the user does not want on the frame. Only a list: the originals are never touched.
 * Saved in filesDir/hidden/list.txt, with a small thumbnail for each photo, so the list can be
 * browsed even when the source is offline and the photo is no longer cached.
 */
public final class HiddenPhotos {
    /** Long side of the saved thumbnails, px (also used for the large view). */
    private static final int THUMB_SIDE = 800;

    /** One hidden photo. */
    public static final class Entry {
        /** Cache key of the photo when it was hidden; also the thumbnail name. */
        final String key;
        /** Identity (name + size, or url), so a photo that was only moved stays hidden. "" = not known yet. */
        volatile String id = "";
        volatile String url = "";
        final String date;
        final String place;

        Entry(String key, String date, String place) {
            this.key = key;
            this.date = date == null ? "" : date;
            this.place = place == null ? "" : place;
        }
    }

    /** Files are written one at a time, off the UI thread; never shut down, so nothing is lost. */
    private static final ExecutorService EXEC = Executors.newSingleThreadExecutor();
    private static final List<Entry> LIST = new ArrayList<Entry>();
    private static final Set<String> IDS = new HashSet<String>();
    private static final Set<String> KEYS = new HashSet<String>();
    private static boolean unresolved;
    /** Brought back from the list, not yet put back into the current cycle. */
    private static final List<Entry> RESTORED = new ArrayList<Entry>();
    private static File dir;

    private HiddenPhotos() {
    }

    /** Called at app start. */
    public static synchronized void init(File folder) {
        dir = folder;
        dir.mkdirs();
        LIST.clear();
        File f = new File(dir, "list.txt");
        if (!f.exists()) {
            f = new File(dir, "list.tmp"); // stopped between delete and rename
        }
        if (f.exists()) {
            try {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                try {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String[] a = line.split("\t", -1);
                        if (a.length >= 5 && a[0].length() > 0) {
                            Entry e = new Entry(a[0], a[3], a[4]);
                            e.id = a[1];
                            e.url = a[2];
                            LIST.add(e);
                        }
                    }
                } finally {
                    br.close();
                }
            } catch (Exception e) {
                FileLog.e("Cannot read the hidden photos", e);
            }
        }
        reindex();
    }

    private static void reindex() {
        IDS.clear();
        KEYS.clear();
        unresolved = false;
        for (Entry e : LIST) {
            KEYS.add(e.key);
            if (e.id.length() > 0) {
                IDS.add(e.id);
            } else {
                unresolved = true;
            }
        }
    }

    public static synchronized int size() {
        return LIST.size();
    }

    /** Newest first. */
    public static synchronized List<Entry> all() {
        List<Entry> out = new ArrayList<Entry>(LIST);
        java.util.Collections.reverse(out);
        return out;
    }

    public static synchronized boolean isHidden(PhotoRef r) {
        return !LIST.isEmpty() && (IDS.contains(r.id()) || (unresolved && KEYS.contains(r.key())));
    }

    /** For photos known only by their cache file. */
    public static synchronized boolean isHiddenKey(String key) {
        return key != null && KEYS.contains(key);
    }

    public static File thumb(Entry e) {
        return new File(dir, e.key + ".jpg");
    }

    /** Takes effect immediately; the list and the thumbnail are written in the background. */
    public static Entry hide(final String key, final File cached, String date, String place, final PhotoRepository repo) {
        final Entry e = new Entry(key, date, place);
        synchronized (HiddenPhotos.class) {
            if (KEYS.contains(key)) {
                for (Entry x : LIST) {
                    if (x.key.equals(key)) {
                        return x;
                    }
                }
            }
            LIST.add(e);
            reindex();
        }
        EXEC.execute(new Runnable() {
            @Override
            public void run() {
                PhotoRef r = repo.findByKey(key);
                if (r != null) {
                    synchronized (HiddenPhotos.class) {
                        e.id = r.id();
                        e.url = r.url;
                        reindex();
                    }
                }
                save();
                if (contains(e)) {
                    writeThumb(e, cached);
                }
                FileLog.i("Photo hidden: " + (r != null ? r.url : key));
            }
        });
        return e;
    }

    private static synchronized boolean contains(Entry e) {
        return LIST.contains(e);
    }

    /** Undo right after hiding: the photo is still on its place in the cycle. */
    public static void undo(Entry e) {
        List<Entry> one = new ArrayList<Entry>();
        one.add(e);
        remove(one, false);
    }

    /** Brought back from the list: shown again, in the current cycle too. */
    public static void restore(Collection<Entry> entries) {
        remove(entries, true);
    }

    private static void remove(final Collection<Entry> entries, boolean backIntoCycle) {
        final List<Entry> gone = new ArrayList<Entry>(entries);
        synchronized (HiddenPhotos.class) {
            LIST.removeAll(gone);
            if (backIntoCycle) {
                RESTORED.addAll(gone);
            }
            reindex();
        }
        EXEC.execute(new Runnable() {
            @Override
            public void run() {
                save();
                for (Entry e : gone) {
                    if (!isHiddenKey(e.key)) {
                        thumb(e).delete();
                    }
                }
                FileLog.i("Photos shown again: " + gone.size());
            }
        });
    }

    /** Photos brought back since the last call. */
    public static synchronized List<Entry> takeRestored() {
        List<Entry> out = new ArrayList<Entry>(RESTORED);
        RESTORED.clear();
        return out;
    }

    private static void save() {
        List<Entry> copy;
        synchronized (HiddenPhotos.class) {
            copy = new ArrayList<Entry>(LIST);
        }
        File f = new File(dir, "list.txt");
        File tmp = new File(dir, "list.tmp");
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
            try {
                for (Entry e : copy) {
                    w.write(e.key + "\t" + clean(e.id) + "\t" + clean(e.url) + "\t" + clean(e.date) + "\t"
                            + clean(e.place) + "\n");
                }
            } finally {
                w.close();
            }
            if (!tmp.renameTo(f)) {
                f.delete();
                tmp.renameTo(f);
            }
        } catch (Exception e) {
            FileLog.e("Cannot save the hidden photos", e);
        }
    }

    private static String clean(String s) {
        return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    private static void writeThumb(Entry e, File cached) {
        try {
            Bitmap b = cached.exists() ? BitmapLoader.load(cached, THUMB_SIDE, THUMB_SIDE, false) : null;
            if (b == null) {
                return;
            }
            OutputStream os = new FileOutputStream(thumb(e));
            try {
                b.compress(Bitmap.CompressFormat.JPEG, 85, os);
            } finally {
                os.close();
                b.recycle();
            }
        } catch (Exception ex) {
            FileLog.e("Cannot save the thumbnail", ex);
        } catch (OutOfMemoryError ex) {
            FileLog.e("Not enough memory for the thumbnail", ex);
        }
    }
}
