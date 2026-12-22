package app.lanframe;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.ProgressDialog;
import android.content.DialogInterface;
import android.os.Handler;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * Share folder picker: lists the server's shares, lets you browse into them and tick
 * shares / subfolders. Result: a list of "Share" / "Share/Sub".
 */
public final class SmbFolderPicker {
    public interface Listener {
        void onDone(List<String> folders);
    }

    private final Activity act;
    private final SmbConn conn;
    private final SmbPhotoSource src;
    private final LinkedHashSet<String> selected;
    private final Listener listener;
    private final Handler ui = new Handler();

    private SmbFolderPicker(Activity act, SmbConn conn, Listener l) {
        this.act = act;
        this.conn = conn;
        this.src = new SmbPhotoSource(conn, true);
        this.selected = new LinkedHashSet<String>(conn.folders);
        this.listener = l;
    }

    public static void show(Activity act, SmbConn conn, Listener l) {
        new SmbFolderPicker(act, conn, l).open("");
    }

    private void open(final String rel) {
        final ProgressDialog pd = ProgressDialog.show(act, null,
                Lang.s(R.string.reading_x, rel.isEmpty() ? Lang.s(R.string.server_x, conn.host) : rel), true, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final SmbPhotoSource.DirListing d = src.listDir(rel);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            pd.dismiss();
                            if (!act.isFinishing()) {
                                showLevel(rel, d);
                            }
                        }
                    });
                } catch (final Exception e) {
                    FileLog.e("Folder picker: " + rel, e);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            pd.dismiss();
                            if (!act.isFinishing()) {
                                showError(rel, e);
                            }
                        }
                    });
                }
            }
        }).start();
    }

    private void showError(final String rel, Exception e) {
        String m = String.valueOf(e.getMessage());
        String hint;
        if (m.contains("Logon failure") || m.contains("LOGON_FAILURE")) {
            hint = Lang.s(R.string.smb_bad_login);
        } else if (m.contains("Access is denied") || m.contains("ACCESS_DENIED")) {
            hint = Lang.s(R.string.smb_denied);
        } else if (m.contains("connect") || m.contains("timed out") || m.contains("Timeout")) {
            hint = Lang.s(R.string.smb_no_answer);
        } else {
            hint = Lang.s(R.string.smb_cant_read);
        }
        new AlertDialog.Builder(act)
                .setTitle(Lang.s(R.string.error))
                .setMessage(hint + "\n\n" + m)
                .setPositiveButton(Lang.s(R.string.retry), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        open(rel);
                    }
                })
                .setNegativeButton(Lang.s(R.string.close), null)
                .show();
    }

    private void showLevel(final String rel, final SmbPhotoSource.DirListing d) {
        final List<String> paths = new ArrayList<String>();
        for (String name : d.dirs) {
            paths.add(rel.isEmpty() ? name : rel + "/" + name);
        }
        final AlertDialog[] dialog = new AlertDialog[1];
        final float density = act.getResources().getDisplayMetrics().density;

        ListView list = new ListView(act);
        list.setAdapter(new BaseAdapter() {
            @Override
            public int getCount() {
                return paths.size();
            }

            @Override
            public Object getItem(int i) {
                return paths.get(i);
            }

            @Override
            public long getItemId(int i) {
                return i;
            }

            @Override
            public View getView(int i, View convert, ViewGroup parent) {
                final String path = paths.get(i);
                LinearLayout row = new LinearLayout(act);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int pad = (int) (12 * density);
                row.setPadding(pad, pad / 2, pad, pad / 2);

                CheckBox cb = new CheckBox(act);
                cb.setFocusable(false);
                cb.setChecked(selected.contains(path));
                cb.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
                    @Override
                    public void onCheckedChanged(CompoundButton b, boolean checked) {
                        if (checked) {
                            selected.add(path);
                        } else {
                            selected.remove(path);
                        }
                        updateTitle(dialog[0], rel, d);
                    }
                });
                row.addView(cb);

                TextView name = new TextView(act);
                name.setText("\uD83D\uDCC1  " + path.substring(path.lastIndexOf('/') + 1));
                name.setTextSize(18);
                name.setPadding(pad, 0, 0, 0);
                row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView arrow = new TextView(act);
                arrow.setText("\u203A");
                arrow.setTextSize(24);
                row.addView(arrow);
                return row;
            }
        });
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int i, long id) {
                dialog[0].dismiss();
                open(paths.get(i));
            }
        });

        View content = list;
        if (paths.isEmpty()) {
            TextView empty = new TextView(act);
            empty.setText(Lang.s(rel.isEmpty() ? R.string.smb_no_shares : R.string.smb_no_subfolders));
            empty.setPadding((int) (20 * density), (int) (20 * density), (int) (20 * density), (int) (20 * density));
            content = empty;
        }

        AlertDialog.Builder b = new AlertDialog.Builder(act)
                .setView(content)
                .setPositiveButton(Lang.s(R.string.save), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface di, int w) {
                        listener.onDone(new ArrayList<String>(selected));
                    }
                })
                .setNegativeButton(Lang.s(R.string.cancel), null);
        if (!rel.isEmpty()) {
            b.setNeutralButton(Lang.s(R.string.back_arrow), new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface di, int w) {
                    int i = rel.lastIndexOf('/');
                    open(i > 0 ? rel.substring(0, i) : "");
                }
            });
        }
        b.setTitle(" ");
        dialog[0] = b.create();
        updateTitle(dialog[0], rel, d);
        dialog[0].show();
    }

    private void updateTitle(AlertDialog dlg, String rel, SmbPhotoSource.DirListing d) {
        if (dlg == null) {
            return;
        }
        String where = rel.isEmpty() ? "\\\\" + conn.host : "\\\\" + conn.host + "\\" + rel.replace('/', '\\');
        String photos = d.images > 0 ? " (" + Lang.q(R.plurals.photos, d.images) + ")" : "";
        dlg.setTitle(where + photos + Lang.s(R.string.checked_n, selected.size()));
    }
}
