package app.lanframe;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.util.LruCache;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Thumbnails of the hidden photos; tap = large view, tick = choose several to show again. */
public class HiddenActivity extends Activity {
    private static final int MENU_ALL = 1;
    private static final int TILE_DP = 160;

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };
    private final Set<HiddenPhotos.Entry> ticked = new LinkedHashSet<HiddenPhotos.Entry>();
    private List<HiddenPhotos.Entry> items = new ArrayList<HiddenPhotos.Entry>();
    private Adapter adapter;
    private GridView grid;
    private TextView empty;
    private Button show;
    private Dialog open;
    private float density;
    private int tilePx;

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(base);
        UiScale.apply(this, base);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setRequestedOrientation(Config.load(this).screenOrientation());
        Lang.apply(this);
        setTitle(R.string.hidden_title);
        density = getResources().getDisplayMetrics().density;
        tilePx = dp(TILE_DP);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        empty = new TextView(this);
        empty.setText(Lang.s(R.string.hidden_empty));
        empty.setTextSize(18);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(32), dp(32), dp(32), dp(32));
        box.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        grid = new GridView(this);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(tilePx);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setHorizontalSpacing(dp(6));
        grid.setVerticalSpacing(dp(6));
        grid.setPadding(dp(6), dp(6), dp(6), dp(6));
        grid.setClipToPadding(false);
        adapter = new Adapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> parent, View view, int position, long id) {
                showLarge(items.get(position));
            }
        });
        box.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        show = new Button(this);
        show.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                restore(new ArrayList<HiddenPhotos.Entry>(ticked));
            }
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(12), dp(4), dp(12), dp(8));
        box.addView(show, lp);
        setContentView(box);
        reload();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (open != null) {
            open.dismiss();
        }
        loader.shutdownNow();
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private void reload() {
        items = HiddenPhotos.all();
        ticked.retainAll(items);
        adapter.notifyDataSetChanged();
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        grid.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        updateButton();
        invalidateOptionsMenu();
    }

    private void updateButton() {
        show.setVisibility(ticked.isEmpty() ? View.GONE : View.VISIBLE);
        show.setText(Lang.s(R.string.hidden_show_n, Lang.q(R.plurals.photos, ticked.size())));
    }

    private void restore(List<HiddenPhotos.Entry> list) {
        HiddenPhotos.restore(list);
        reload();
        android.widget.Toast.makeText(this, Lang.s(R.string.hidden_restored, Lang.q(R.plurals.photos, list.size())),
                android.widget.Toast.LENGTH_SHORT).show();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (!items.isEmpty()) {
            menu.add(0, MENU_ALL, 0, Lang.s(R.string.hidden_show_all)).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        }
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() != MENU_ALL) {
            return super.onOptionsItemSelected(item);
        }
        open = new AlertDialog.Builder(this)
                .setTitle(Lang.s(R.string.hidden_show_all))
                .setMessage(Lang.s(R.string.hidden_show_all_ask, Lang.q(R.plurals.photos, items.size())))
                .setNegativeButton(Lang.s(R.string.cancel), null)
                .setPositiveButton(Lang.s(R.string.hidden_show_again), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        restore(items);
                    }
                }).show();
        return true;
    }

    /** Date, place and folder of the photo, whatever is known. */
    private static String details(HiddenPhotos.Entry e) {
        List<String> l = new ArrayList<String>();
        if (dateOf(e).length() > 0) {
            l.add(dateOf(e));
        }
        if (e.place.length() > 0) {
            l.add(e.place);
        }
        String url = e.url;
        int end = url.lastIndexOf('/');
        if (end > 0 && !url.startsWith("immich:")) {
            String folder = url.substring(0, end);
            l.add(folder.substring(folder.lastIndexOf('/') + 1));
        }
        StringBuilder sb = new StringBuilder();
        for (String s : l) {
            sb.append(sb.length() > 0 ? " \u00B7 " : "").append(s);
        }
        return sb.toString();
    }

    private static String dateOf(HiddenPhotos.Entry e) {
        return e.date.length() < 10 || PhotoDates.UNKNOWN.equals(e.date) ? "" : PhotoDates.format(e.date);
    }

    private void showLarge(final HiddenPhotos.Entry e) {
        final Dialog d = new Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap b = BitmapFactory.decodeFile(HiddenPhotos.thumb(e).getPath());
        if (b != null) {
            img.setImageBitmap(b);
        }
        box.addView(img, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        TextView t = new TextView(this);
        t.setText(details(e));
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(16);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(12), dp(8), dp(12), dp(4));
        box.addView(t);
        LinearLayout buttons = new LinearLayout(this);
        Button close = new Button(this);
        close.setText(Lang.s(R.string.hidden_close));
        close.setTextColor(0xFFFFFFFF);
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
            }
        });
        Button again = new Button(this);
        again.setText(Lang.s(R.string.hidden_show_again));
        again.setTextColor(0xFFFFFFFF);
        again.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                d.dismiss();
                List<HiddenPhotos.Entry> one = new ArrayList<HiddenPhotos.Entry>();
                one.add(e);
                restore(one);
            }
        });
        buttons.addView(close, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        buttons.addView(again, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(buttons);
        d.setContentView(box);
        open = d;
        d.show();
    }

    private static final class Tile {
        ImageView image;
        CheckBox tick;
        TextView date;
        volatile String key;
    }

    private final class Adapter extends BaseAdapter {
        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int i) {
            return items.get(i);
        }

        @Override
        public long getItemId(int i) {
            return i;
        }

        @Override
        public View getView(int i, View v, ViewGroup parent) {
            final Tile t;
            if (v == null) {
                t = new Tile();
                FrameLayout f = new FrameLayout(HiddenActivity.this);
                f.setLayoutParams(new AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, tilePx));
                t.image = new ImageView(HiddenActivity.this);
                t.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                t.image.setBackgroundColor(0xFF333333);
                f.addView(t.image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT));
                t.date = new TextView(HiddenActivity.this);
                t.date.setTextColor(0xFFFFFFFF);
                t.date.setTextSize(13);
                t.date.setBackgroundColor(0x99000000);
                t.date.setPadding(dp(8), dp(3), dp(8), dp(3));
                f.addView(t.date, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
                t.tick = new CheckBox(HiddenActivity.this);
                // not focusable, otherwise the grid does not get the taps on the photo
                t.tick.setFocusable(false);
                t.tick.setBackgroundColor(0x99000000);
                f.addView(t.tick, new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP | Gravity.RIGHT));
                f.setTag(t);
                v = f;
            } else {
                t = (Tile) v.getTag();
            }
            final HiddenPhotos.Entry e = items.get(i);
            t.key = e.key;
            String d = dateOf(e);
            t.date.setText(d);
            t.date.setVisibility(d.isEmpty() ? View.GONE : View.VISIBLE);
            t.tick.setChecked(ticked.contains(e));
            t.tick.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View view) {
                    if (((CheckBox) view).isChecked()) {
                        ticked.add(e);
                    } else {
                        ticked.remove(e);
                    }
                    updateButton();
                }
            });
            Bitmap b = thumbs.get(e.key);
            t.image.setImageBitmap(b);
            if (b == null) {
                load(t, e);
            }
            return v;
        }
    }

    private void load(final Tile t, final HiddenPhotos.Entry e) {
        final File f = HiddenPhotos.thumb(e);
        loader.execute(new Runnable() {
            @Override
            public void run() {
                if (!e.key.equals(t.key)) {
                    return; // scrolled away in the meantime
                }
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inSampleSize = 2;
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                final Bitmap b = BitmapFactory.decodeFile(f.getPath(), o);
                if (b == null) {
                    return;
                }
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        thumbs.put(e.key, b);
                        if (e.key.equals(t.key)) {
                            t.image.setImageBitmap(b);
                        }
                    }
                });
            }
        });
    }
}
