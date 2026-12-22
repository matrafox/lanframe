package app.lanframe;

import java.util.ArrayList;
import java.util.List;

/** All valid network sources (SMB shares, Immich servers); picks a photo's source by its url. */
public class Sources {
    private final List<RemoteSource> list = new ArrayList<RemoteSource>();

    public Sources(Config cfg, PhotoDates dates) {
        for (SmbConn c : cfg.conns) {
            if (c.isValid()) {
                list.add(new SmbPhotoSource(c, cfg.recursive));
            }
        }
        for (ImmichConn c : cfg.immichConns) {
            if (c.isValid()) {
                ImmichSource s = new ImmichSource(c);
                s.setDates(dates);
                list.add(s);
            }
        }
    }

    public List<RemoteSource> all() {
        return list;
    }

    public boolean isEmpty() {
        return list.isEmpty();
    }

    /** The best-matching source for the url; null if none. */
    public RemoteSource forUrl(String url) {
        RemoteSource best = null;
        int bestLen = -1;
        for (RemoteSource s : list) {
            int m = s.matchLength(url);
            if (m > bestLen) {
                bestLen = m;
                best = s;
            }
        }
        return best;
    }
}
