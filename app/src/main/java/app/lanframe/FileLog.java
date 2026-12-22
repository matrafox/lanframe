package app.lanframe;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Simple file log (filesDir/lanframe.log), rotated at 512 KB. */
public final class FileLog {
    private static final String TAG = "lanframe";
    private static final long MAX_BYTES = 512 * 1024;
    private static File file;

    private FileLog() {
    }

    public static void init(Context c) {
        file = new File(c.getFilesDir(), "lanframe.log");
    }

    public static synchronized void i(String msg) {
        Log.i(TAG, msg);
        write("I", msg, null);
    }

    public static synchronized void e(String msg, Throwable t) {
        Log.e(TAG, msg, t);
        write("E", msg, t);
    }

    private static void write(String level, String msg, Throwable t) {
        if (file == null) {
            return;
        }
        try {
            if (file.length() > MAX_BYTES) {
                File old = new File(file.getPath() + ".1");
                old.delete();
                file.renameTo(old);
            }
            FileWriter w = new FileWriter(file, true);
            try {
                String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
                w.write(ts + " " + level + " " + msg + (t != null ? " | " + t : "") + "\n");
            } finally {
                w.close();
            }
        } catch (IOException ignored) {
        }
    }
}
