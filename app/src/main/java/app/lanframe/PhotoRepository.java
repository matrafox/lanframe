package app.lanframe;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Photo list and display order, in cycles: every photo appears once per cycle.
 * Re-indexing keeps the order (new photos are inserted into the rest of the cycle).
 * Order and position are saved in filesDir/index.txt, so they survive restarts.
 */
public class PhotoRepository {
    private final File indexFile;
    private final Random rnd = new Random();
    private List<PhotoRef> order = new ArrayList<PhotoRef>();
    private String orderMode = "random";
    private int pos = 0;
    /** The order changed (shuffle, re-index) and is not yet written to index.txt. */
    private boolean orderDirty;
    private int cycle;

    public PhotoRepository(File indexFile) {
        this.indexFile = indexFile;
    }

    /**
     * The same photo in two places (another folder, share, Immich + share) appears once:
     * same file name + size. Without a known size (0) only the url is compared.
     */
    private static List<PhotoRef> dedupe(List<PhotoRef> list) {
        Set<String> seen = new HashSet<String>();
        List<PhotoRef> out = new ArrayList<PhotoRef>();
        int dup = 0;
        for (PhotoRef r : list) {
            String name = r.url.substring(r.url.lastIndexOf('/') + 1).toLowerCase();
            String k = r.size > 0 ? name + "|" + r.size : r.url;
            if (seen.add(k)) {
                out.add(r);
            } else {
                dup++;
            }
        }
        if (dup > 0) {
            FileLog.i("Index: " + dup + " duplicates ignored (same photo in several places)");
        }
        return out;
    }

    /** New list after re-indexing; keeps the current cycle. */
    public synchronized void setAll(List<PhotoRef> list, String mode) {
        list = dedupe(list);
        if (!mode.equals(orderMode) || order.isEmpty()) {
            order = new ArrayList<PhotoRef>(list);
            setOrder(mode);
            return;
        }
        Map<String, PhotoRef> fresh = new LinkedHashMap<String, PhotoRef>();
        for (PhotoRef r : list) {
            fresh.put(r.url, r);
        }
        List<PhotoRef> shown = new ArrayList<PhotoRef>();
        List<PhotoRef> rest = new ArrayList<PhotoRef>();
        int removed = 0;
        for (int i = 0; i < order.size(); i++) {
            PhotoRef now = fresh.remove(order.get(i).url);
            if (now == null) {
                removed++;
            } else if (i < pos) {
                shown.add(now);
            } else {
                rest.add(now);
            }
        }
        List<PhotoRef> added = new ArrayList<PhotoRef>(fresh.values());

        if ("random".equals(mode)) {
            for (PhotoRef r : added) {
                rest.add(rnd.nextInt(rest.size() + 1), r);
            }
            pos = shown.size();
            order = shown;
            order.addAll(rest);
        } else {
            // last shown photo, to continue after it in the sorted list
            String last = shown.isEmpty() ? null : shown.get(shown.size() - 1).url;
            order = new ArrayList<PhotoRef>(shown);
            order.addAll(rest);
            order.addAll(added);
            sort(mode);
            pos = 0;
            if (last != null) {
                for (int i = 0; i < order.size(); i++) {
                    if (order.get(i).url.equals(last)) {
                        pos = i + 1;
                        break;
                    }
                }
            }
        }
        orderDirty = true;
        if (!added.isEmpty() || removed > 0) {
            FileLog.i("Index: +" + added.size() + " new, -" + removed + " removed, position " + pos + "/" + order.size());
        }
    }

    /** New order from scratch (order mode changed in settings). */
    public synchronized void setOrder(String mode) {
        orderMode = mode;
        if ("random".equals(mode)) {
            Collections.shuffle(order, rnd);
        } else {
            sort(mode);
        }
        pos = 0;
        orderDirty = true;
    }

    private void sort(String mode) {
        if ("date".equals(mode)) {
            Collections.sort(order, new Comparator<PhotoRef>() {
                @Override
                public int compare(PhotoRef a, PhotoRef b) {
                    return a.mtime < b.mtime ? -1 : (a.mtime == b.mtime ? 0 : 1);
                }
            });
        } else {
            Collections.sort(order, new Comparator<PhotoRef>() {
                @Override
                public int compare(PhotoRef a, PhotoRef b) {
                    return a.url.compareToIgnoreCase(b.url);
                }
            });
        }
    }

    public synchronized String getOrderMode() {
        return orderMode;
    }

    public synchronized PhotoRef next() {
        if (order.isEmpty()) {
            return null;
        }
        if (pos >= order.size()) {
            pos = 0;
            if ("random".equals(orderMode)) {
                reshuffleAvoidingRecent();
                orderDirty = true;
            }
            FileLog.i("New cycle: " + order.size() + " photos");
        }
        PhotoRef r = order.get(pos++);
        // the position is written for every photo (small file), so a restart / update
        // never replays photos already shown
        if (orderDirty) {
            save();
        } else {
            savePos();
        }
        return r;
    }

    /** "3/450" for the log. */
    public synchronized String position() {
        return pos + "/" + order.size();
    }

    private File posFile() {
        return new File(indexFile.getPath() + ".pos");
    }

    private void savePos() {
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(posFile()), "UTF-8");
            try {
                w.write(orderMode + "\t" + order.size() + "\t" + pos + "\n");
            } finally {
                w.close();
            }
        } catch (IOException e) {
            FileLog.e("Cannot save the position", e);
        }
    }

    /** Position from index.txt.pos if it matches the loaded index; otherwise -1. */
    private int loadPos(String mode) {
        File f = posFile();
        if (!f.exists()) {
            return -1;
        }
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            try {
                String[] a = br.readLine().split("\t");
                if (a.length == 3 && a[0].equals(mode) && Integer.parseInt(a[1]) == order.size()) {
                    return Integer.parseInt(a[2]);
                }
            } finally {
                br.close();
            }
        } catch (Exception ignored) {
        }
        return -1;
    }

    /**
     * New cycle: the last quarter of the old cycle does not appear in the first quarter of the new
     * one, so a photo seen near the end does not come back a few minutes later.
     */
    private void reshuffleAvoidingRecent() {
        int n = order.size();
        int k = n >= 8 ? n / 4 : 0;
        Set<String> recent = new HashSet<String>();
        for (int i = n - k; i < n; i++) {
            recent.add(order.get(i).url);
        }
        Collections.shuffle(order, rnd);
        // later positions holding non-recent photos, in random order
        List<Integer> free = new ArrayList<Integer>();
        for (int j = k; j < n; j++) {
            if (!recent.contains(order.get(j).url)) {
                free.add(j);
            }
        }
        Collections.shuffle(free, rnd);
        int f = 0;
        for (int i = 0; i < k && f < free.size(); i++) {
            if (recent.contains(order.get(i).url)) {
                Collections.swap(order, i, free.get(f++));
            }
        }
        cycle++;
    }

    /** Current cycle number (memory only), used to detect repeats. */
    public synchronized int cycle() {
        return cycle;
    }

    public synchronized List<PhotoRef> snapshot() {
        return new ArrayList<PhotoRef>(order);
    }

    public synchronized int size() {
        return order.size();
    }

    public synchronized void clear() {
        order = new ArrayList<PhotoRef>();
        pos = 0;
        indexFile.delete();
        posFile().delete();
    }

    public Random random() {
        return rnd;
    }

    public synchronized void save() {
        File tmp = new File(indexFile.getPath() + ".tmp");
        try {
            Writer w = new OutputStreamWriter(new FileOutputStream(tmp), "UTF-8");
            try {
                w.write("#mode\t" + orderMode + "\n");
                w.write("#pos\t" + pos + "\n");
                for (PhotoRef r : order) {
                    w.write(r.size + "\t" + r.mtime + "\t" + r.url + "\n");
                }
            } finally {
                w.close();
            }
            if (!tmp.renameTo(indexFile)) {
                indexFile.delete();
                tmp.renameTo(indexFile);
            }
            orderDirty = false;
            savePos();
        } catch (IOException e) {
            FileLog.e("Cannot save the index", e);
        }
    }

    public synchronized void load(String mode) {
        List<PhotoRef> list = new ArrayList<PhotoRef>();
        String savedMode = null;
        int savedPos = 0;
        if (indexFile.exists()) {
            try {
                BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(indexFile), "UTF-8"));
                try {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String[] a = line.split("\t", 3);
                        if (line.startsWith("#mode\t")) {
                            savedMode = a[1];
                        } else if (line.startsWith("#pos\t")) {
                            savedPos = Integer.parseInt(a[1]);
                        } else if (a.length == 3) {
                            list.add(PhotoRef.fromIndex(a[2], Long.parseLong(a[0]), Long.parseLong(a[1])));
                        }
                    }
                } finally {
                    br.close();
                }
            } catch (Exception e) {
                FileLog.e("Corrupt index, ignoring it", e);
                list.clear();
                savedMode = null;
            }
        }
        order = list;
        if (mode.equals(savedMode)) {
            orderMode = mode;
            int p = loadPos(mode);
            if (p >= 0) {
                savedPos = p;
            }
            pos = Math.max(0, Math.min(savedPos, order.size()));
            FileLog.i("Resuming cycle: " + pos + "/" + order.size());
        } else {
            setOrder(mode);
        }
    }
}
