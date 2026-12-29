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
    /** Dates of the photos, used to keep photos of the same day apart; null = not used. */
    private PhotoDates dates;

    public PhotoRepository(File indexFile) {
        this.indexFile = indexFile;
    }

    public synchronized void setDates(PhotoDates d) {
        dates = d;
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
            if (seen.add(r.id())) {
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
            order = Spread.order(order, new HashSet<String>(), dates, rnd);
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
        if (!hasVisible()) {
            return null;
        }
        PhotoRef r;
        do {
            if (pos >= order.size()) {
                pos = 0;
                if ("random".equals(orderMode)) {
                    reshuffleAvoidingRecent();
                    orderDirty = true;
                }
                FileLog.i("New cycle: " + order.size() + " photos");
            }
            r = order.get(pos++);
        } while (HiddenPhotos.isHidden(r));
        shownTotal++;
        if (memoryUrls.contains(r.url)) {
            memoryShown.put(r.url, shownTotal);
        }
        saveProgress();
        return r;
    }

    private void saveProgress() {
        // the position is written for every photo (small file), so a restart / update
        // never replays photos already shown
        if (orderDirty) {
            save();
        } else {
            savePos();
        }
    }

    /** At least one photo that is not hidden. */
    public synchronized boolean hasVisible() {
        for (PhotoRef r : order) {
            if (!HiddenPhotos.isHidden(r)) {
                return true;
            }
        }
        return false;
    }

    /** Not synchronized as a whole: computing the keys may take a while the first time. */
    public PhotoRef findByKey(String key) {
        for (PhotoRef r : snapshot()) {
            if (r.key().equals(key)) {
                return r;
            }
        }
        return null;
    }

    /**
     * Photos no longer hidden: those whose turn already passed go back, at random, into the rest of
     * the current cycle (in a sorted order they keep their place).
     */
    public synchronized void bringBack(Set<String> keys, Set<String> ids) {
        if (!"random".equals(orderMode)) {
            return;
        }
        List<PhotoRef> back = new ArrayList<PhotoRef>();
        for (int i = pos - 1; i >= 0; i--) {
            PhotoRef r = order.get(i);
            if (ids.contains(r.id()) || (!keys.isEmpty() && keys.contains(r.key()))) {
                back.add(order.remove(i));
                pos--;
            }
        }
        for (PhotoRef r : back) {
            order.add(pos + rnd.nextInt(order.size() - pos + 1), r);
        }
        if (!back.isEmpty()) {
            save();
        }
    }

    // ---------- on this day ----------

    /** One photo in this many is an "on this day" one, when there are any. */
    private static final int MEMORY_EVERY = 5;
    /** The same "on this day" photo comes back only after this many photos. */
    private static final int MEMORY_GAP = 60;
    private List<PhotoRef> memories = new ArrayList<PhotoRef>();
    private final Set<String> memoryUrls = new HashSet<String>();
    /** url -> value of shownTotal when it was last shown. */
    private final Map<String, Integer> memoryShown = new LinkedHashMap<String, Integer>();
    private int shownTotal;
    private int sinceMemory;

    /** Photos taken on this day in other years; empty = feature off or none. */
    public synchronized void setMemories(List<PhotoRef> list) {
        memories = new ArrayList<PhotoRef>(list);
        Collections.shuffle(memories, rnd);
        memoryUrls.clear();
        for (PhotoRef r : memories) {
            memoryUrls.add(r.url);
        }
        memoryShown.keySet().retainAll(memoryUrls);
    }

    /**
     * The "on this day" photo whose turn it is, or null = take the next one in order. If it was still
     * ahead in the current cycle, it counts as shown, so it does not appear a second time soon after.
     */
    public synchronized PhotoRef nextMemory() {
        if (memories.isEmpty() || ++sinceMemory < MEMORY_EVERY) {
            return null;
        }
        PhotoRef best = null;
        int bestAt = 0;
        for (PhotoRef r : memories) {
            Integer at = memoryShown.get(r.url);
            if ((at != null && shownTotal - at < MEMORY_GAP) || HiddenPhotos.isHidden(r)) {
                continue;
            }
            int a = at == null ? Integer.MIN_VALUE : at;
            if (best == null || a < bestAt) {
                best = r;
                bestAt = a;
            }
        }
        if (best == null) {
            return null;
        }
        sinceMemory = 0;
        memoryShown.put(best.url, ++shownTotal);
        if ("random".equals(orderMode)) {
            for (int i = pos; i < order.size(); i++) {
                if (order.get(i).url.equals(best.url)) {
                    order.add(pos++, order.remove(i));
                    orderDirty = true;
                    saveProgress();
                    break;
                }
            }
        }
        return best;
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
        order = Spread.order(order, recent, dates, rnd);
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
                w.write("#spread\t1\n");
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
        // index.txt was written by a version that spreads photos of the same day.
        boolean savedSpread = false;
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
                        } else if (line.startsWith("#spread\t")) {
                            savedSpread = true;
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
            if ("random".equals(mode) && !savedSpread && pos < order.size()) {
                // first start after the update: the rest of the current cycle is spread too
                List<PhotoRef> rest = Spread.order(new ArrayList<PhotoRef>(order.subList(pos, order.size())),
                        new HashSet<String>(), dates, rnd);
                order = new ArrayList<PhotoRef>(order.subList(0, pos));
                order.addAll(rest);
                orderDirty = true;
                FileLog.i("Rest of the cycle reordered: photos of the same day kept apart");
            }
            FileLog.i("Resuming cycle: " + pos + "/" + order.size());
        } else {
            setOrder(mode);
        }
    }
}
