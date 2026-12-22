package app.lanframe;

import java.io.File;
import java.io.IOException;
import java.util.List;

/** A network photo source (SMB share, Immich server). */
public interface RemoteSource {
    /** Connection id (for the per-connection offline mode). */
    String id();

    /** Name shown in settings and in the log. */
    String label();

    List<PhotoRef> list() throws IOException;

    /** Downloads the photo (or its preview version) into dest. */
    void download(PhotoRef ref, File dest) throws IOException;

    /** How well the url matches this source; -1 = not at all. */
    int matchLength(String url);
}
