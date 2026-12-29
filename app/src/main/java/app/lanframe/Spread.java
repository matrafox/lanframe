package app.lanframe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Random order that keeps photos taken on the same day away from each other, so similar photos
 * (same people, same place) do not come up within minutes. The photos of each day are spread evenly
 * over the cycle; everything else about the order stays random.
 */
final class Spread {
    private static final float QUARTER = 0.25f;

    private Spread() {
    }

    private static final class Slot {
        final PhotoRef ref;
        final float at;

        Slot(PhotoRef ref, float at) {
            this.ref = ref;
            this.at = at;
        }
    }

    /**
     * recent = urls that must not appear in the first quarter (seen at the end of the previous cycle).
     * Photos without a known date are placed at random.
     */
    static List<PhotoRef> order(List<PhotoRef> list, Set<String> recent, PhotoDates dates, Random rnd) {
        Map<String, List<PhotoRef>> days = new LinkedHashMap<String, List<PhotoRef>>();
        for (PhotoRef r : list) {
            String d = dates == null ? null : dates.get(r.key());
            String k = d == null || PhotoDates.UNKNOWN.equals(d) ? r.url : d;
            List<PhotoRef> day = days.get(k);
            if (day == null) {
                day = new ArrayList<PhotoRef>();
                days.put(k, day);
            }
            day.add(r);
        }
        List<Slot> slots = new ArrayList<Slot>(list.size());
        for (List<PhotoRef> day : days.values()) {
            Collections.shuffle(day, rnd);
            int m = day.size();
            float start = rnd.nextFloat();
            float[] at = new float[m];
            for (int i = 0; i < m; i++) {
                // evenly spaced, with a little randomness so there is no fixed rhythm
                float jitter = m > 1 ? (rnd.nextFloat() - 0.5f) * 0.4f : 0f;
                at[i] = Math.max(0f, Math.min(1f, (i + start + jitter) / m));
            }
            // recent photos leave the slots of the first quarter to the other photos of that day
            int from = m - 1;
            for (int i = 0; i < m && at[i] < QUARTER; i++) {
                if (!recent.contains(day.get(i).url)) {
                    continue;
                }
                while (from > i && at[from] >= QUARTER && recent.contains(day.get(from).url)) {
                    from--;
                }
                if (from > i && at[from] >= QUARTER) {
                    Collections.swap(day, i, from--);
                }
            }
            for (int i = 0; i < m; i++) {
                slots.add(new Slot(day.get(i), at[i]));
            }
        }
        Collections.sort(slots, new Comparator<Slot>() {
            @Override
            public int compare(Slot a, Slot b) {
                return Float.compare(a.at, b.at);
            }
        });
        List<PhotoRef> out = new ArrayList<PhotoRef>(slots.size());
        for (Slot s : slots) {
            out.add(s.ref);
        }
        fixEarly(out, recent, rnd);
        return out;
    }

    /** Recent photos that still landed in the first quarter: exchanged with a random later photo. */
    private static void fixEarly(List<PhotoRef> out, Set<String> recent, Random rnd) {
        int k = out.size() / 4;
        List<Integer> free = new ArrayList<Integer>();
        for (int j = k; j < out.size(); j++) {
            if (!recent.contains(out.get(j).url)) {
                free.add(j);
            }
        }
        Collections.shuffle(free, rnd);
        int f = 0;
        for (int i = 0; i < k && f < free.size(); i++) {
            if (recent.contains(out.get(i).url)) {
                Collections.swap(out, i, free.get(f++));
            }
        }
    }
}
