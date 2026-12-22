package app.lanframe;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Environment;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** Simple browser for folders on the tablet (internal storage, SD card). */
public final class FolderPickerDialog {
    public interface Listener {
        void onFolderPicked(String path);
    }

    private FolderPickerDialog() {
    }

    public static void show(Context ctx, Listener l) {
        File ext = Environment.getExternalStorageDirectory();
        open(ctx, ext != null && ext.canRead() ? ext : new File("/storage"), l);
    }

    private static void open(final Context ctx, final File dir, final Listener l) {
        final List<File> subs = new ArrayList<File>();
        int images = 0;
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.getName().startsWith(".")) {
                    continue;
                }
                if (f.isDirectory()) {
                    subs.add(f);
                } else if (PhotoRef.isImage(f.getName())) {
                    images++;
                }
            }
        }
        Collections.sort(subs, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return a.getName().compareToIgnoreCase(b.getName());
            }
        });

        final File parent = dir.getParentFile();
        final List<String> labels = new ArrayList<String>();
        if (parent != null) {
            labels.add(Lang.s(R.string.up_level));
        }
        for (File f : subs) {
            labels.add("\uD83D\uDCC1  " + f.getName());
        }

        new AlertDialog.Builder(ctx)
                .setTitle(dir.getPath() + (images > 0 ? "  (" + Lang.q(R.plurals.photos, images) + ")" : ""))
                .setItems(labels.toArray(new String[labels.size()]), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        int i = which;
                        if (parent != null) {
                            if (i == 0) {
                                open(ctx, parent, l);
                                return;
                            }
                            i--;
                        }
                        open(ctx, subs.get(i), l);
                    }
                })
                .setPositiveButton(Lang.s(R.string.pick_this_folder), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        l.onFolderPicked(dir.getPath());
                    }
                })
                .setNegativeButton(Lang.s(R.string.cancel), null)
                .show();
    }
}
