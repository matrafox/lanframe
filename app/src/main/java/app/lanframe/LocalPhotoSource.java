package app.lanframe;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** Photos from the tablet's local folders (gallery / DCIM, SD card). */
public final class LocalPhotoSource {
    private static final int MAX_DEPTH = 20;

    private LocalPhotoSource() {
    }

    public static List<PhotoRef> list(Config cfg) {
        List<PhotoRef> out = new ArrayList<PhotoRef>();
        for (String path : cfg.localFolders) {
            int before = out.size();
            File dir = new File(path);
            if (!dir.canRead()) {
                FileLog.i("Local folder not accessible: " + path);
                continue;
            }
            walk(dir, out, 0, cfg.recursive);
            FileLog.i(path + ": " + (out.size() - before) + " photos (local)");
        }
        return out;
    }

    private static void walk(File dir, List<PhotoRef> out, int depth, boolean recursive) {
        File[] fs = dir.listFiles();
        if (fs == null) {
            return;
        }
        for (File f : fs) {
            String n = f.getName();
            if (n.startsWith(".")) {
                continue;
            }
            if (f.isDirectory()) {
                if (recursive && depth < MAX_DEPTH) {
                    walk(f, out, depth + 1, recursive);
                }
            } else if (PhotoRef.isImage(n)) {
                out.add(PhotoRef.local(f));
            }
        }
    }
}
