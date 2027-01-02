package app.lanframe;

import android.Manifest;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.preference.CheckBoxPreference;
import android.preference.EditTextPreference;
import android.preference.ListPreference;
import android.preference.Preference;
import android.preference.PreferenceActivity;
import android.preference.PreferenceGroup;
import android.preference.PreferenceManager;
import android.preference.PreferenceScreen;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Settings in sections (framework PreferenceActivity, works on API 19 without AndroidX). */
@SuppressWarnings("deprecation")
public class SettingsActivity extends PreferenceActivity
        implements SharedPreferences.OnSharedPreferenceChangeListener {

    private SharedPreferences sp;
    private final android.os.Handler ui = new android.os.Handler();
    /** Cache info and temperature refresh while the settings are open. */
    private final Runnable liveRefresh = new Runnable() {
        @Override
        public void run() {
            setSummary("cache_info", cacheInfo());
            updateScreenSummaries();
            ui.postDelayed(this, 3000);
        }
    };

    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(base);
        UiScale.apply(this, base);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // same orientation as the frame (otherwise settings follow the system rotation lock)
        setRequestedOrientation(Config.load(this).screenOrientation());
        Lang.apply(this);
        setTitle(R.string.settings_title);
        addPreferencesFromResource(R.xml.prefs);
        sp = PreferenceManager.getDefaultSharedPreferences(this);
        setupPlug();
        android.hardware.SensorManager sm = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        if (sm == null || sm.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT) == null) {
            Preference ab = findPreference("auto_brightness");
            ab.setEnabled(false);
            ab.setSummary(Lang.s(R.string.no_light_sensor));
        }
        findPreference("remote_info").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference preference) {
                if (ControlServer.isRunning()) {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("LanFrame", remoteUrl()));
                    android.widget.Toast.makeText(SettingsActivity.this, Lang.s(R.string.copied), android.widget.Toast.LENGTH_SHORT).show();
                }
                return true;
            }
        });
        findPreference("plug_test").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference preference) {
                testPlug();
                return true;
            }
        });

        findPreference("hidden_photos").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference preference) {
                startActivity(new android.content.Intent(SettingsActivity.this, HiddenActivity.class));
                return true;
            }
        });
        findPreference("immich_conns").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference preference) {
                showImmich();
                return true;
            }
        });
        findPreference("smb_conns").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference preference) {
                showConnections();
                return true;
            }
        });
        findPreference("local_folders").setOnPreferenceClickListener(new Preference.OnPreferenceClickListener() {
            @Override
            public boolean onPreferenceClick(Preference preference) {
                if (Build.VERSION.SDK_INT >= 23
                        && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, 2);
                    return true;
                }
                showLocalFolders();
                return true;
            }
        });
        String version = "?";
        try {
            version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        findPreference("about").setSummary("LanFrame " + version + " \u00B7 app.lanframe");
        setupCacheLocation();
        setupCacheRes();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        Lang.apply(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        sp.registerOnSharedPreferenceChangeListener(this);
        refreshAll();
        ui.postDelayed(liveRefresh, 3000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        sp.unregisterOnSharedPreferenceChangeListener(this);
        ui.removeCallbacks(liveRefresh);
    }

    /** /mnt/extsd/Android/data/<package>/files -> /mnt/extsd */
    private static String sdRoot(File d) {
        String p = d.getPath();
        int i = p.indexOf("/Android/data/");
        return i > 0 ? p.substring(0, i) : p;
    }

    /** Resolution options show the real pixels for this tablet's screen. */
    private void setupCacheRes() {
        android.graphics.Point p = new android.graphics.Point();
        getWindowManager().getDefaultDisplay().getRealSize(p);
        int screen = Math.max(p.x, p.y);
        ListPreference lp = (ListPreference) findPreference("cache_res");
        lp.setEntries(new String[]{
                Lang.s(R.string.res_auto, PhotoCache.sideFor("auto", screen)),
                Lang.s(R.string.res_15, PhotoCache.sideFor("1.5", screen)),
                "Full HD (" + PhotoCache.sideFor("1920", screen) + " px)",
                "2K (" + PhotoCache.sideFor("2560", screen) + " px)"});
        lp.setEntryValues(new String[]{"auto", "1.5", "1920", "2560"});
    }

    /** Location options are built on open, with the free space of each. */
    private void setupCacheLocation() {
        ListPreference lp = (ListPreference) findPreference("cache_location");
        File internal = getFilesDir();
        File primary = PhotoCache.primaryDir(this);
        File sd = PhotoCache.sdCacheDir(this);
        List<String> entries = new ArrayList<String>();
        List<String> values = new ArrayList<String>();
        entries.add(Lang.s(R.string.loc_internal, internal.getUsableSpace() / (1024 * 1024)));
        values.add("internal");
        entries.add(primary != null
                ? Lang.s(R.string.loc_primary, primary.getUsableSpace() / (1024 * 1024))
                : Lang.s(R.string.loc_primary_na));
        values.add("primary");
        entries.add(sd != null
                ? Lang.s(R.string.loc_sd, sdRoot(sd), sd.getUsableSpace() / (1024 * 1024))
                : Lang.s(R.string.loc_sd_na));
        values.add("sd");
        lp.setEntries(entries.toArray(new String[entries.size()]));
        lp.setEntryValues(values.toArray(new String[values.size()]));
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences s, String key) {
        if ("remote_enabled".equals(key) && s.getBoolean("remote_enabled", false)
                && s.getString("remote_key", "").trim().isEmpty()) {
            // generate the key here so it also shows up in the edit field right away
            ((EditTextPreference) findPreference("remote_key")).setText(ControlServer.newKey());
        }
        if (key != null && key.startsWith("remote_")) {
            ControlServer.sync(this);
        }
        if ("language".equals(key)) {
            Lang.apply(getApplicationContext());
            recreate();
            return;
        }
        if (UiScale.PREF_KEY.equals(key)) {
            // not recreate(): on Android 4.4 the window keeps the layout of the old density and the
            // settings end up in a smaller frame; a freshly opened screen is fine
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing()) {
                        return;
                    }
                    finish();
                    overridePendingTransition(0, 0);
                    startActivity(new android.content.Intent(SettingsActivity.this, SettingsActivity.class));
                    overridePendingTransition(0, 0);
                }
            });
            return;
        }
        if ("orientation".equals(key)) {
            setRequestedOrientation(Config.load(this).screenOrientation());
        }
        if (key != null && key.startsWith("plug_") && !key.equals("plug_last") && !key.equals("plug_sent_at")) {
            if (("plug_low".equals(key) || "plug_high".equals(key)) && ChargePlug.low(s) >= ChargePlug.high(s)) {
                // the low threshold must be below the high one: adjust the other one
                if ("plug_low".equals(key)) {
                    ((ListPreference) findPreference("plug_high")).setValue(String.valueOf(Math.min(100, ChargePlug.low(s) + 20)));
                } else {
                    ((ListPreference) findPreference("plug_low")).setValue(String.valueOf(Math.max(20, ChargePlug.high(s) - 20)));
                }
                android.widget.Toast.makeText(this, Lang.s(R.string.plug_threshold_fixed),
                        android.widget.Toast.LENGTH_LONG).show();
            }
            ChargePlug.schedule(this);
            final android.content.Context app = getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    ChargePlug.check(app, false);
                }
            }).start();
        }
        refreshAll();
    }

    private void refreshAll() {
        updateSummaries(getPreferenceScreen());
        updateScreenSummaries();
    }

    // ---------- summaries ----------

    private void updateSummaries(PreferenceGroup group) {
        for (int i = 0; i < group.getPreferenceCount(); i++) {
            Preference p = group.getPreference(i);
            String key = p.getKey();
            if (p instanceof PreferenceGroup) {
                updateSummaries((PreferenceGroup) p);
            } else if (p instanceof ListPreference) {
                p.setSummary(safe(p, ((ListPreference) p).getEntry()));
            } else if (p instanceof TimePreference) {
                p.setSummary(((TimePreference) p).getTime());
            } else if (p instanceof EditTextPreference) {
                String v = ((EditTextPreference) p).getText();
                boolean empty = v == null || v.trim().isEmpty();
                if ("folders".equals(key)) {
                    p.setSummary(empty ? Lang.s(R.string.none_paren) : v.trim().replaceAll("\\s*[\\r\\n]+\\s*", ", "));
                } else if ("weather_city".equals(key) && empty) {
                    p.setSummary(locationSummary());
                } else if ("remote_name".equals(key)) {
                    p.setSummary(ControlServer.frameName(sp));
                } else if (key != null && key.startsWith("plug_") && empty) {
                    p.setSummary(Lang.s(R.string.not_set_examples));
                } else if ("pass".equals(key)) {
                    p.setSummary(empty ? Lang.s(R.string.not_set) : "********");
                } else {
                    p.setSummary(empty ? Lang.s(R.string.empty_paren) : v);
                }
            } else if ("immich_conns".equals(key)) {
                List<ImmichConn> ic = ImmichConn.loadAll(sp);
                if (ic.isEmpty()) {
                    p.setSummary(Lang.s(R.string.immich_none));
                } else {
                    List<String> l = new ArrayList<String>();
                    for (ImmichConn c : ic) {
                        l.add(c.label() + " (" + Lang.q(R.plurals.albums, c.albumIds.size()) + ")");
                    }
                    p.setSummary(join(l, ", "));
                }
            } else if ("smb_conns".equals(key)) {
                List<SmbConn> conns = SmbConn.loadAll(sp);
                if (conns.isEmpty()) {
                    p.setSummary(Lang.s(R.string.smb_none));
                } else {
                    List<String> l = new ArrayList<String>();
                    for (SmbConn c : conns) {
                        l.add(c.label() + " (" + Lang.q(R.plurals.folders, c.folders.size()) + ")");
                    }
                    p.setSummary(join(l, ", "));
                }
            } else if ("local_folders".equals(key)) {
                List<String> l = localFolders();
                p.setSummary(l.isEmpty() ? Lang.s(R.string.local_none) : join(l, ", "));
            } else if ("cache_info".equals(key)) {
                p.setSummary(cacheInfo());
            }
        }
    }

    private void updateScreenSummaries() {
        Config c = Config.load(this);
        List<String> parts = new ArrayList<String>();
        if (!c.conns.isEmpty()) {
            parts.add("Share: " + Lang.q(R.plurals.connections, c.conns.size()));
        }
        if (!c.immichConns.isEmpty()) {
            parts.add("Immich: " + c.immichConns.size());
        }
        if (c.hasLocal()) {
            parts.add("Local: " + Lang.q(R.plurals.folders, c.localFolders.size()));
        }
        setSummary("screen_sources", parts.isEmpty() ? Lang.s(R.string.not_configured) : join(parts, " \u00B7 "));
        int hidden = HiddenPhotos.size();
        setSummary("hidden_photos", hidden == 0 ? Lang.s(R.string.hidden_none) : Lang.q(R.plurals.photos, hidden));
        setSummary("screen_display", entry("interval") + " \u00B7 " + entry("scale") + " \u00B7 " + entry("order"));
        setSummary("screen_weather", !c.showWeather ? Lang.s(R.string.off_f)
                : (c.weatherCity.isEmpty() ? Lang.s(R.string.weather_here) : Lang.s(R.string.weather_city, c.weatherCity)));
        setSummary("screen_night", !c.nightEnabled ? Lang.s(R.string.off_m) : String.format(Locale.US, "%02d:%02d \u2013 %02d:%02d",
                c.nightStartMin / 60, c.nightStartMin % 60, c.nightEndMin / 60, c.nightEndMin % 60));
        setSummary("screen_cache", entry("precache") + " \u00B7 " + cacheInfo());
        setSummary("cache_res", entry("cache_res")
                + "\n" + Lang.s(R.string.cache_res_help));
        int[] bat = ChargePlug.battery(this);
        String batS = bat == null ? "?" : bat[0] + "% \u00B7 " + Lang.s(bat[1] == 1 ? R.string.charging : R.string.not_charging);
        setSummary("plug_now", batS);
        setSummary("screen_plug", sp.getBoolean("plug_enabled", false)
                ? Lang.s(R.string.plug_on_summary, ChargePlug.low(sp), ChargePlug.high(sp), batS) : Lang.s(R.string.off_f));
        boolean remoteOn = sp.getBoolean("remote_enabled", false);
        setSummary("remote_info", !remoteOn ? "" : ControlServer.isRunning()
                ? Lang.s(R.string.remote_info_on, ControlServer.ipAddress(this), ControlServer.port(sp),
                sp.getString("remote_key", ""), ControlServer.frameName(sp))
                : Lang.s(R.string.remote_info_err, ControlServer.port(sp)));
        setSummary("screen_remote", !remoteOn ? Lang.s(R.string.off_m)
                : Lang.s(R.string.remote_on, ControlServer.ipAddress(this), ControlServer.port(sp)));
        String temps = ThermalMonitor.describe(this);
        setSummary("thermal_now", temps);
        setSummary("screen_thermal", c.thermalEnabled
                ? Lang.s(R.string.thermal_on_summary, c.thermalBattery, c.thermalCpu, temps) : Lang.s(R.string.off_f));
    }

    private void setSummary(String key, CharSequence s) {
        Preference p = findPreference(key);
        if (p != null) {
            p.setSummary(safe(p, s));
        }
    }

    /**
     * On API 19 ListPreference passes the summary through String.format: a "%" (e.g. "Large (125%)")
     * crashes (UnknownFormatConversionException). Double it.
     */
    private static CharSequence safe(Preference p, CharSequence s) {
        if (s != null && p instanceof ListPreference) {
            return s.toString().replace("%", "%%");
        }
        return s;
    }

    private CharSequence entry(String key) {
        Preference p = findPreference(key);
        if (p instanceof ListPreference && ((ListPreference) p).getEntry() != null) {
            return ((ListPreference) p).getEntry();
        }
        return "";
    }

    private String cacheInfo() {
        File dir = PhotoCache.resolveDir(this, Config.load(this).cacheLocation);
        File[] fs = dir.listFiles();
        int count = 0;
        long bytes = 0;
        if (fs != null) {
            for (File f : fs) {
                bytes += f.length();
                if (f.getName().endsWith(".img")) {
                    count++;
                }
            }
        }
        long free = dir.getUsableSpace() / (1024 * 1024);
        return Lang.s(R.string.cache_info, count, bytes / (1024 * 1024), free);
    }

    private String locationSummary() {
        String lat = sp.getString("loc_lat", null);
        String lon = sp.getString("loc_lon", null);
        if (lat == null || lon == null) {
            return Lang.s(R.string.loc_unknown);
        }
        try {
            return Lang.s(R.string.loc_known, String.format(Locale.US, "%.3f", Double.parseDouble(lat)),
                    String.format(Locale.US, "%.3f", Double.parseDouble(lon)));
        } catch (NumberFormatException e) {
            return Lang.s(R.string.loc_plain);
        }
    }

    private static String join(List<?> l, String sep) {
        StringBuilder sb = new StringBuilder();
        for (Object o : l) {
            if (sb.length() > 0) {
                sb.append(sep);
            }
            sb.append(o);
        }
        return sb.toString();
    }

    // ---------- local folders ----------

    private List<String> localFolders() {
        return new ArrayList<String>(Config.load(this).localFolders);
    }

    private void saveLocalFolders(List<String> l) {
        sp.edit().putString("local_folders", join(l, "\n")).commit();
    }

    private void showLocalFolders() {
        final List<String> list = localFolders();
        String[] items = new String[list.size() + 1];
        for (int i = 0; i < list.size(); i++) {
            items[i] = "\uD83D\uDCC1  " + list.get(i);
        }
        items[list.size()] = Lang.s(R.string.add_folder);
        new AlertDialog.Builder(this)
                .setTitle(Lang.s(R.string.local_title))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == list.size()) {
                            FolderPickerDialog.show(SettingsActivity.this, new FolderPickerDialog.Listener() {
                                @Override
                                public void onFolderPicked(String path) {
                                    if (!list.contains(path)) {
                                        list.add(path);
                                        saveLocalFolders(list);
                                    }
                                    showLocalFolders();
                                }
                            });
                        } else {
                            confirmRemove(list, which);
                        }
                    }
                })
                .setNegativeButton(Lang.s(R.string.close), null)
                .show();
    }

    private void confirmRemove(final List<String> list, final int index) {
        new AlertDialog.Builder(this)
                .setMessage(Lang.s(R.string.remove_folder_q, list.get(index)))
                .setPositiveButton(Lang.s(R.string.remove), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        list.remove(index);
                        saveLocalFolders(list);
                        showLocalFolders();
                    }
                })
                .setNegativeButton(Lang.s(R.string.cancel), null)
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 2 && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            showLocalFolders();
        }
    }

    // ---------- SMB connections ----------

    private void showConnections() {
        final List<SmbConn> conns = SmbConn.loadAll(sp);
        String[] items = new String[conns.size() + 1];
        for (int i = 0; i < conns.size(); i++) {
            SmbConn c = conns.get(i);
            items[i] = "\uD83D\uDDA5  " + c.label() + "  \u00B7  " + (c.user.isEmpty() ? "" : c.user + "@") + c.host
                    + "  \u00B7  " + Lang.q(R.plurals.folders, c.folders.size());
        }
        items[conns.size()] = Lang.s(R.string.add_conn);
        new AlertDialog.Builder(this)
                .setTitle(Lang.s(R.string.conns_title))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == conns.size()) {
                            editConnection(conns, SmbConn.create(), true);
                        } else {
                            connectionActions(conns, conns.get(which));
                        }
                    }
                })
                .setNegativeButton(Lang.s(R.string.close), null)
                .show();
    }

    private void connectionActions(final List<SmbConn> conns, final SmbConn c) {
        new AlertDialog.Builder(this)
                .setTitle(c.label())
                .setItems(new String[]{Lang.s(R.string.conn_pick), Lang.s(R.string.conn_edit), Lang.s(R.string.test), Lang.s(R.string.conn_delete)},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                if (which == 0) {
                                    pickFolders(conns, c);
                                } else if (which == 1) {
                                    editConnection(conns, c, false);
                                } else if (which == 2) {
                                    testConnection(c);
                                } else {
                                    confirmDelete(conns, c);
                                }
                            }
                        })
                .setNegativeButton(Lang.s(R.string.back), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        showConnections();
                    }
                })
                .show();
    }

    private void saveConnections(List<SmbConn> conns) {
        SmbConn.saveAll(sp, conns);
        refreshAll();
    }

    private EditText field(LinearLayout box, String label, String value, int inputType) {
        TextView t = new TextView(this);
        t.setText(label);
        box.addView(t);
        EditText e = new EditText(this);
        e.setText(value);
        e.setInputType(inputType);
        e.setSingleLine((inputType & android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0);
        box.addView(e);
        return e;
    }

    private void editConnection(final List<SmbConn> conns, final SmbConn c, final boolean isNew) {
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        String defName = c.name.isEmpty() && isNew ? Lang.s(R.string.conn_default, conns.size() + 1) : c.name;
        final EditText name = field(box, Lang.s(R.string.f_conn_name), defName,
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        final EditText host = field(box, Lang.s(R.string.f_host), c.host,
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        final EditText user = field(box, Lang.s(R.string.f_user), c.user, android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        final EditText pass = field(box, Lang.s(R.string.f_pass), c.pass, android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        final EditText domain = field(box, Lang.s(R.string.f_domain), c.domain, android.text.InputType.TYPE_CLASS_TEXT);
        final EditText folders = field(box, Lang.s(R.string.f_folders),
                join(c.folders, "\n"), android.text.InputType.TYPE_CLASS_TEXT
                        | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);

        new AlertDialog.Builder(this)
                .setTitle(isNew ? Lang.s(R.string.conn_new) : Lang.s(R.string.edit_x, c.label()))
                .setView(sv)
                .setPositiveButton(isNew ? Lang.s(R.string.save_pick_folders) : Lang.s(R.string.save), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.name = name.getText().toString().trim();
                        c.host = Config.clean(host.getText().toString());
                        c.user = user.getText().toString().trim();
                        c.pass = pass.getText().toString();
                        c.domain = domain.getText().toString().trim();
                        c.setFoldersFromText(folders.getText().toString());
                        if (c.host.isEmpty()) {
                            showConnections();
                            return;
                        }
                        if (isNew) {
                            conns.add(c);
                        }
                        saveConnections(conns);
                        if (isNew && c.folders.isEmpty()) {
                            pickFolders(conns, c);
                        } else {
                            showConnections();
                        }
                    }
                })
                .setNegativeButton(Lang.s(R.string.cancel), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        showConnections();
                    }
                })
                .show();
    }

    private void pickFolders(final List<SmbConn> conns, final SmbConn c) {
        SmbFolderPicker.show(this, c, new SmbFolderPicker.Listener() {
            @Override
            public void onDone(List<String> folders) {
                c.folders = new ArrayList<String>(folders);
                saveConnections(conns);
                showConnections();
            }
        });
    }

    private void confirmDelete(final List<SmbConn> conns, final SmbConn c) {
        new AlertDialog.Builder(this)
                .setMessage(Lang.s(R.string.conn_delete_q, c.label()))
                .setPositiveButton(Lang.s(R.string.delete), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        conns.remove(c);
                        saveConnections(conns);
                        showConnections();
                    }
                })
                .setNegativeButton(Lang.s(R.string.cancel), null)
                .show();
    }

    private void testConnection(final SmbConn c) {
        final android.app.ProgressDialog pd = android.app.ProgressDialog.show(this, null,
                Lang.s(R.string.testing_x, c.label()), true, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                if (c.folders.isEmpty()) {
                    msg = Lang.s(R.string.conn_no_folders);
                } else {
                    try {
                        SmbPhotoSource src = new SmbPhotoSource(c, Config.load(SettingsActivity.this).recursive);
                        List<PhotoRef> list = src.list();
                        msg = Lang.s(R.string.ok_photos_found, list.size());
                        for (String err : src.lastErrors) {
                            msg += "\n\n" + Lang.s(R.string.error) + " " + err;
                        }
                    } catch (Exception e) {
                        FileLog.e("Connection test failed: " + c.label(), e);
                        msg = Lang.s(R.string.error_x, e.getMessage());
                    }
                }
                final String m = msg;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        pd.dismiss();
                        new AlertDialog.Builder(SettingsActivity.this)
                                .setTitle(c.label())
                                .setMessage(m)
                                .setPositiveButton("OK", null)
                                .show();
                    }
                });
            }
        }).start();
    }

    // ---------- Immich ----------

    private void saveImmich(List<ImmichConn> conns) {
        ImmichConn.saveAll(sp, conns);
        refreshAll();
    }

    private void showImmich() {
        final List<ImmichConn> conns = ImmichConn.loadAll(sp);
        String[] items = new String[conns.size() + 1];
        for (int i = 0; i < conns.size(); i++) {
            ImmichConn c = conns.get(i);
            items[i] = "\uD83D\uDDBC  " + c.label() + "  \u00B7  " + Lang.q(R.plurals.albums, c.albumIds.size());
        }
        items[conns.size()] = Lang.s(R.string.add_immich);
        new AlertDialog.Builder(this)
                .setTitle(Lang.s(R.string.pref_immich_conns))
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        if (which == conns.size()) {
                            editImmich(conns, ImmichConn.create(), true);
                        } else {
                            immichActions(conns, conns.get(which));
                        }
                    }
                })
                .setNegativeButton(Lang.s(R.string.close), null)
                .show();
    }

    private void immichActions(final List<ImmichConn> conns, final ImmichConn c) {
        new AlertDialog.Builder(this)
                .setTitle(c.label())
                .setItems(new String[]{Lang.s(R.string.immich_pick), Lang.s(R.string.immich_edit), Lang.s(R.string.test),
                                certLabel(c), Lang.s(R.string.immich_delete)},
                        new DialogInterface.OnClickListener() {
                            @Override
                            public void onClick(DialogInterface d, int which) {
                                if (which == 0) {
                                    pickImmichAlbums(conns, c);
                                } else if (which == 1) {
                                    editImmich(conns, c, false);
                                } else if (which == 2) {
                                    testImmich(conns, c);
                                } else if (which == 3) {
                                    showCertificate(conns, c, null);
                                } else {
                                    conns.remove(c);
                                    saveImmich(conns);
                                    showImmich();
                                }
                            }
                        })
                .setNegativeButton(Lang.s(R.string.back), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        showImmich();
                    }
                })
                .show();
    }

    private void editImmich(final List<ImmichConn> conns, final ImmichConn c, final boolean isNew) {
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        String defName = c.name.isEmpty() && isNew ? "Immich" + (conns.isEmpty() ? "" : " " + (conns.size() + 1)) : c.name;
        final EditText name = field(box, Lang.s(R.string.f_name), defName, android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        final EditText url = field(box, Lang.s(R.string.f_immich_url), c.url.isEmpty() ? "http://" : c.url,
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        final EditText key = field(box, Lang.s(R.string.f_immich_key), c.apiKey,
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle(isNew ? Lang.s(R.string.immich_new) : Lang.s(R.string.edit_x, c.label()))
                .setView(sv)
                .setPositiveButton(isNew ? Lang.s(R.string.save_pick_albums) : Lang.s(R.string.save), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.name = name.getText().toString().trim();
                        String newUrl = ImmichConn.normalizeUrl(url.getText().toString());
                        if (!newUrl.equals(c.url)) {
                            c.certPin = ""; // another server: its certificate must be confirmed again
                        }
                        c.url = newUrl;
                        c.apiKey = key.getText().toString().trim();
                        if (c.url.isEmpty() || c.apiKey.isEmpty()) {
                            showImmich();
                            return;
                        }
                        if (isNew) {
                            conns.add(c);
                        }
                        saveImmich(conns);
                        if (isNew) {
                            pickImmichAlbums(conns, c);
                        } else {
                            showImmich();
                        }
                    }
                })
                .setNegativeButton(Lang.s(R.string.cancel), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        showImmich();
                    }
                })
                .show();
    }

    private void pickImmichAlbums(final List<ImmichConn> conns, final ImmichConn c) {
        final android.app.ProgressDialog pd = android.app.ProgressDialog.show(this, null,
                Lang.s(R.string.reading_albums, c.label()), true, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                List<String[]> albums = null;
                String err = null;
                boolean cert = false;
                try {
                    albums = new ImmichSource(c).listAlbums();
                } catch (Exception e) {
                    FileLog.e("Immich albums", e);
                    err = e.getMessage();
                    cert = c.isHttps() && Tls.isCertificateProblem(e);
                }
                final boolean certProblem = cert;
                final List<String[]> res = albums;
                final String error = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        pd.dismiss();
                        if (certProblem) {
                            showCertificate(conns, c, new Runnable() {
                                @Override
                                public void run() {
                                    pickImmichAlbums(conns, c);
                                }
                            });
                            return;
                        }
                        if (res == null) {
                            new AlertDialog.Builder(SettingsActivity.this)
                                    .setTitle(Lang.s(R.string.immich_error))
                                    .setMessage(Lang.s(R.string.immich_check, error))
                                    .setPositiveButton("OK", null)
                                    .show();
                            return;
                        }
                        showAlbumChoice(conns, c, res);
                    }
                });
            }
        }).start();
    }

    private void showAlbumChoice(final List<ImmichConn> conns, final ImmichConn c, final List<String[]> albums) {
        if (albums.isEmpty()) {
            new AlertDialog.Builder(this).setMessage(Lang.s(R.string.immich_no_albums))
                    .setPositiveButton("OK", null).show();
            return;
        }
        String[] items = new String[albums.size()];
        final boolean[] checked = new boolean[albums.size()];
        for (int i = 0; i < albums.size(); i++) {
            String[] a = albums.get(i);
            items[i] = a[1] + "  (" + Lang.q(R.plurals.photos, Integer.parseInt(a[2])) + ")";
            checked[i] = c.albumIds.contains(a[0]);
        }
        new AlertDialog.Builder(this)
                .setTitle(Lang.s(R.string.albums_of, c.label()))
                .setMultiChoiceItems(items, checked, new DialogInterface.OnMultiChoiceClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which, boolean isChecked) {
                        checked[which] = isChecked;
                    }
                })
                .setPositiveButton(Lang.s(R.string.save), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        c.albumIds.clear();
                        c.albumNames.clear();
                        for (int i = 0; i < albums.size(); i++) {
                            if (checked[i]) {
                                c.albumIds.add(albums.get(i)[0]);
                                c.albumNames.add(albums.get(i)[1]);
                            }
                        }
                        saveImmich(conns);
                        showImmich();
                    }
                })
                .setNegativeButton(Lang.s(R.string.cancel), null)
                .show();
    }

    private void testImmich(final List<ImmichConn> conns, final ImmichConn c) {
        final android.app.ProgressDialog pd = android.app.ProgressDialog.show(this, null,
                Lang.s(R.string.testing_x, c.label()), true, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                boolean cert = false;
                try {
                    if (c.albumIds.isEmpty()) {
                        msg = Lang.s(R.string.immich_works, new ImmichSource(c).listAlbums().size());
                    } else {
                        msg = Lang.s(R.string.ok_photos_albums, new ImmichSource(c).list().size());
                    }
                } catch (Exception e) {
                    FileLog.e("Test Immich: " + c.label(), e);
                    msg = Lang.s(R.string.error_x, e.getMessage());
                    cert = c.isHttps() && Tls.isCertificateProblem(e);
                }
                final String m = msg;
                final boolean certProblem = cert;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        pd.dismiss();
                        if (certProblem) {
                            showCertificate(conns, c, new Runnable() {
                                @Override
                                public void run() {
                                    testImmich(conns, c);
                                }
                            });
                            return;
                        }
                        new AlertDialog.Builder(SettingsActivity.this).setTitle(c.label()).setMessage(m)
                                .setPositiveButton("OK", null).show();
                    }
                });
            }
        }).start();
    }

    // ---------- HTTPS certificate of an Immich server ----------

    private String certLabel(ImmichConn c) {
        return Lang.s(!c.isHttps() ? R.string.cert_menu_http
                : c.certPin.isEmpty() ? R.string.cert_menu_normal : R.string.cert_menu_pinned);
    }

    /**
     * Reads the server's certificate and lets the user trust it by its fingerprint.
     * retry != null: called because a connection was refused; runs again after "Trust".
     */
    private void showCertificate(final List<ImmichConn> conns, final ImmichConn c, final Runnable retry) {
        if (!c.isHttps()) {
            new AlertDialog.Builder(this).setTitle(c.label()).setMessage(Lang.s(R.string.cert_http))
                    .setPositiveButton("OK", null).show();
            return;
        }
        final android.app.ProgressDialog pd = android.app.ProgressDialog.show(this, null,
                Lang.s(R.string.cert_reading, c.label()), true, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                java.security.cert.X509Certificate cert = null;
                String pin = "";
                String err = null;
                try {
                    java.net.URL u = new java.net.URL(c.url);
                    cert = Tls.probe(u.getHost(), u.getPort() < 0 ? 443 : u.getPort());
                    pin = Tls.fingerprint(cert);
                } catch (Exception e) {
                    FileLog.e("Certificate of " + c.label(), e);
                    err = String.valueOf(e.getMessage());
                }
                final java.security.cert.X509Certificate x = cert;
                final String seen = pin;
                final String error = err;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        pd.dismiss();
                        if (error != null) {
                            certificateError(conns, c, error);
                        } else {
                            confirmCertificate(conns, c, x, seen, retry);
                        }
                    }
                });
            }
        }).start();
    }

    private void certificateError(final List<ImmichConn> conns, final ImmichConn c, String error) {
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(c.label())
                .setMessage(Lang.s(R.string.error_x, error)).setPositiveButton("OK", null);
        if (!c.certPin.isEmpty()) {
            b.setNeutralButton(Lang.s(R.string.cert_forget), forgetCertificate(conns, c));
        }
        b.show();
    }

    private void confirmCertificate(final List<ImmichConn> conns, final ImmichConn c,
                                    java.security.cert.X509Certificate x, final String seen, final Runnable retry) {
        boolean pinned = seen.equals(c.certPin);
        String intro = pinned ? Lang.s(R.string.cert_is_trusted)
                : !c.certPin.isEmpty() ? Lang.s(R.string.cert_changed, Tls.pretty(c.certPin))
                : Lang.s(retry != null ? R.string.cert_unknown : R.string.cert_optional);
        java.text.DateFormat df = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, Lang.locale(this));
        String msg = intro + "\n\n" + Lang.s(R.string.cert_details, x.getSubjectDN().getName(),
                x.getIssuerDN().getName(), df.format(x.getNotAfter()), Tls.pretty(seen));
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(Lang.s(R.string.cert_title, c.label()))
                .setMessage(msg);
        if (pinned) {
            b.setPositiveButton("OK", null);
        } else {
            b.setPositiveButton(Lang.s(R.string.cert_trust), new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface d, int which) {
                    c.certPin = seen;
                    FileLog.i("Certificate trusted for " + c.label() + ": " + Tls.pretty(seen));
                    saveImmich(conns);
                    if (retry != null) {
                        retry.run();
                    }
                }
            });
            b.setNegativeButton(Lang.s(R.string.cancel), null);
        }
        if (!c.certPin.isEmpty()) {
            b.setNeutralButton(Lang.s(R.string.cert_forget), forgetCertificate(conns, c));
        }
        b.show();
    }

    private DialogInterface.OnClickListener forgetCertificate(final List<ImmichConn> conns, final ImmichConn c) {
        return new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface d, int which) {
                c.certPin = "";
                saveImmich(conns);
            }
        };
    }

    // ---------- charging plug ----------

    private void setupPlug() {
        ListPreference lo = (ListPreference) findPreference("plug_low");
        ListPreference hi = (ListPreference) findPreference("plug_high");
        List<String> e = new ArrayList<String>();
        List<String> v = new ArrayList<String>();
        for (int x = 20; x <= 60; x += 5) {
            e.add(x == 40 ? Lang.s(R.string.recommended_pct, x) : x + "%");
            v.add(String.valueOf(x));
        }
        lo.setEntries(e.toArray(new String[e.size()]));
        lo.setEntryValues(v.toArray(new String[v.size()]));
        e.clear();
        v.clear();
        for (int x = 60; x <= 100; x += 5) {
            e.add(x == 80 ? Lang.s(R.string.recommended_pct, x) : x == 100 ? Lang.s(R.string.full_pct, x) : x + "%");
            v.add(String.valueOf(x));
        }
        hi.setEntries(e.toArray(new String[e.size()]));
        hi.setEntryValues(v.toArray(new String[v.size()]));
    }

    private void testPlug() {
        new AlertDialog.Builder(this).setTitle(Lang.s(R.string.pref_plug_test))
                .setMessage(Lang.s(R.string.plug_test_msg))
                .setPositiveButton(Lang.s(R.string.plug_start), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        sendPlug("plug_on_url", Lang.s(R.string.plug_starting));
                    }
                })
                .setNeutralButton(Lang.s(R.string.plug_stop), new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int w) {
                        sendPlug("plug_off_url", Lang.s(R.string.plug_stopping));
                    }
                })
                .setNegativeButton(Lang.s(R.string.close), null).show();
    }

    private void sendPlug(String key, final String what) {
        final String url = sp.getString(key, "").trim();
        if (url.isEmpty()) {
            new AlertDialog.Builder(this).setMessage(Lang.s(R.string.plug_fill_url))
                    .setPositiveButton("OK", null).show();
            return;
        }
        final android.app.ProgressDialog pd = android.app.ProgressDialog.show(this, null, what + " ...", true, false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                String msg;
                try {
                    msg = Lang.s(R.string.plug_ok, what, ChargePlug.get(url));
                    Thread.sleep(4000); // let the tablet notice the change
                    int[] b = ChargePlug.battery(SettingsActivity.this);
                    if (b != null) {
                        msg += "\n" + Lang.s(R.string.plug_battery, b[0], Lang.s(b[1] == 1 ? R.string.charging : R.string.not_charging));
                    }
                } catch (Exception e) {
                    FileLog.e("Plug test " + what, e);
                    msg = Lang.s(R.string.plug_error, what, e.getMessage());
                }
                final String m = msg;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        pd.dismiss();
                        new AlertDialog.Builder(SettingsActivity.this).setTitle(Lang.s(R.string.plug_title)).setMessage(m)
                                .setPositiveButton("OK", null).show();
                    }
                });
            }
        }).start();
    }

    private String remoteUrl() {
        return "http://" + ControlServer.ipAddress(this) + ":" + ControlServer.port(sp) + "/?key=" + sp.getString("remote_key", "");
    }
}
