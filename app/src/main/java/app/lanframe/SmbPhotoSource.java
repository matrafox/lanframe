package app.lanframe;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Properties;

import jcifs.CIFSContext;
import jcifs.CIFSException;
import jcifs.config.PropertyConfiguration;
import jcifs.context.BaseContext;
import jcifs.smb.NtlmPasswordAuthenticator;
import jcifs.smb.SmbFile;

/** Reads photos from a Windows share (SMB2/3) with jcifs-ng. */
public class SmbPhotoSource implements RemoteSource {
    private static final int MAX_DEPTH = 20;

    public final SmbConn conn;
    private final boolean recursive;
    private CIFSContext ctx;

    public SmbPhotoSource(SmbConn conn, boolean recursive) {
        this.conn = conn;
        this.recursive = recursive;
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
        return conn.matchLength(url);
    }

    private synchronized CIFSContext ctx() throws CIFSException {
        if (ctx == null) {
            Properties p = new Properties();
            p.setProperty("jcifs.smb.client.minVersion", "SMB202");
            // sign only when the server requires it (Win11 24H2 does); signing is expensive on old CPUs
            p.setProperty("jcifs.smb.client.signingPreferred", "false");
            // reads in chunks of at most 64 KB instead of large multi-credit responses
            p.setProperty("jcifs.smb.client.useLargeReadWrite", "false");
            p.setProperty("jcifs.smb.client.connTimeout", "10000");
            p.setProperty("jcifs.smb.client.responseTimeout", "60000");
            p.setProperty("jcifs.smb.client.soTimeout", "90000");
            p.setProperty("jcifs.resolveOrder", "DNS,BCAST");
            CIFSContext base = new BaseContext(new PropertyConfiguration(p));
            ctx = base.withCredentials(new NtlmPasswordAuthenticator(conn.domain, conn.user, conn.pass));
        }
        return ctx;
    }

    /** After network errors, force a new connection on the next call. */
    public synchronized void reset() {
        ctx = null;
    }

    /** Per-folder errors from the last listing (empty if all worked). */
    public final List<String> lastErrors = new ArrayList<String>();

    /** Lists all folders. Fails only if no folder answers. */
    @Override
    public List<PhotoRef> list() throws IOException {
        List<PhotoRef> out = new ArrayList<PhotoRef>();
        lastErrors.clear();
        IOException lastEx = null;
        int ok = 0;
        for (String url : conn.smbUrls()) {
            int before = out.size();
            try {
                SmbFile root = new SmbFile(url, ctx());
                try {
                    walk(root, out, 0);
                } finally {
                    root.close();
                }
                ok++;
                FileLog.i(url + ": " + (out.size() - before) + " photos");
            } catch (IOException e) {
                FileLog.e("Listing failed: " + url, e);
                lastErrors.add(url + ": " + e.getMessage());
                lastEx = e;
                reset();
            }
        }
        if (ok == 0 && lastEx != null) {
            throw lastEx;
        }
        return out;
    }

    /** Content of one level for the folder picker. */
    public static final class DirListing {
        public final List<String> dirs = new ArrayList<String>();
        public int images;
    }

    /**
     * rel = "" -> the server's shares (without hidden ones ending in $);
     * rel = "Share/Sub" -> its subfolders and the number of photos in that folder.
     */
    public DirListing listDir(String rel) throws IOException {
        String url = "smb://" + conn.host + "/" + (rel.isEmpty() ? "" : rel + "/");
        DirListing out = new DirListing();
        try {
            SmbFile d = new SmbFile(url, ctx());
            try {
                for (SmbFile f : d.listFiles()) {
                    try {
                        String n = f.getName();
                        if (n.endsWith("/")) {
                            n = n.substring(0, n.length() - 1);
                            if (n.startsWith(".") || (rel.isEmpty() && n.endsWith("$"))) {
                                continue;
                            }
                            out.dirs.add(n);
                        } else if (PhotoRef.isImage(n)) {
                            out.images++;
                        }
                    } finally {
                        f.close();
                    }
                }
            } finally {
                d.close();
            }
        } catch (IOException e) {
            reset();
            throw e;
        }
        Collections.sort(out.dirs, String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private void walk(SmbFile dir, List<PhotoRef> out, int depth) throws IOException {
        SmbFile[] files = dir.listFiles();
        for (SmbFile f : files) {
            try {
                String name = f.getName();
                if (name.startsWith(".") || name.startsWith("$")) {
                    continue;
                }
                if (name.endsWith("/")) {
                    if (recursive && depth < MAX_DEPTH) {
                        walk(f, out, depth + 1);
                    }
                } else if (PhotoRef.isImage(name)) {
                    out.add(new PhotoRef(f.getPath(), f.length(), f.lastModified()));
                }
            } finally {
                f.close();
            }
        }
    }

    @Override
    public void download(PhotoRef ref, File dest) throws IOException {
        try {
            downloadOnce(ref, dest);
        } catch (IOException first) {
            FileLog.i("Retrying download: " + ref.url + " (" + first + ")");
            downloadOnce(ref, dest);
        }
    }

    /** Only the beginning of the file (EXIF sits in the first tens of KB of a JPEG). */
    public void downloadHead(PhotoRef ref, File dest, int maxBytes) throws IOException {
        try {
            SmbFile f = new SmbFile(ref.url, ctx());
            try {
                InputStream in = f.getInputStream();
                try {
                    OutputStream os = new FileOutputStream(dest);
                    try {
                        byte[] buf = new byte[16 * 1024];
                        int total = 0;
                        int n;
                        while (total < maxBytes && (n = in.read(buf, 0, Math.min(buf.length, maxBytes - total))) > 0) {
                            os.write(buf, 0, n);
                            total += n;
                        }
                    } finally {
                        os.close();
                    }
                } finally {
                    in.close();
                }
            } finally {
                f.close();
            }
        } catch (IOException e) {
            dest.delete();
            reset();
            throw e;
        }
    }

    private void downloadOnce(PhotoRef ref, File dest) throws IOException {
        long t0 = System.currentTimeMillis();
        try {
            SmbFile f = new SmbFile(ref.url, ctx());
            try {
                InputStream in = f.getInputStream();
                try {
                    OutputStream os = new FileOutputStream(dest);
                    try {
                        byte[] buf = new byte[64 * 1024];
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
            } finally {
                f.close();
            }
            long ms = System.currentTimeMillis() - t0;
            FileLog.i("Downloaded " + (dest.length() / 1024) + " KB in " + ms + " ms: " + ref.url);
        } catch (IOException e) {
            dest.delete();
            reset();
            throw e;
        }
    }
}
