package app.lanframe;

import java.io.File;
import java.security.MessageDigest;

/** A photo: either from a network source (url) or a local file (localFile). */
public class PhotoRef {
    public final String url;
    public final long size;
    public final long mtime;
    public final File localFile;

    public PhotoRef(String url, long size, long mtime) {
        this.url = url;
        this.size = size;
        this.mtime = mtime;
        this.localFile = null;
    }

    private PhotoRef(File f, long size, long mtime) {
        this.url = f.getPath();
        this.size = size;
        this.mtime = mtime;
        this.localFile = f;
    }

    public static PhotoRef local(File f) {
        return new PhotoRef(f, f.length(), f.lastModified());
    }

    /**
     * From the index: "smb://...", "immich://..." = network photo, otherwise a local path.
     * "immich:/x" (a url that went through java.io.File, which collapses "//") is repaired.
     */
    public static PhotoRef fromIndex(String url, long size, long mtime) {
        if (url.startsWith("immich:/") && !url.startsWith("immich://")) {
            url = "immich://" + url.substring("immich:/".length());
        }
        if (url.contains("://")) {
            return new PhotoRef(url, size, mtime);
        }
        return new PhotoRef(new File(url), size, mtime);
    }

    public boolean isLocal() {
        return localFile != null;
    }

    /** Same photo in another place: file name + size; without a known size (0) only the url. */
    public String id() {
        return size > 0 ? url.substring(url.lastIndexOf('/') + 1).toLowerCase() + "|" + size : url;
    }

    /** Computed once: comparing the whole index is slow on old tablets otherwise. */
    private String key;

    /** Stable cache key; changes when the source file changes. */
    public String key() {
        String k = key;
        if (k == null) {
            k = computeKey();
            key = k;
        }
        return k;
    }

    private String computeKey() {
        String s = url + "|" + size + "|" + mtime;
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    public static boolean isImage(String name) {
        String n = name.toLowerCase();
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp");
    }
}
