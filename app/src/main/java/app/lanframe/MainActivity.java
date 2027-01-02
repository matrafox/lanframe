package app.lanframe;

import android.app.Activity;
import android.content.Context;
import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Point;
import android.location.Location;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.Build;
import android.graphics.Bitmap;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** The frame screen: crossfade slideshow, clock, weather, night schedule. Long-press = settings. */
public class MainActivity extends Activity {
    private static final long REFRESH_OK_MS = 30 * 60 * 1000L;
    private static final long REFRESH_FAIL_MS = 2 * 60 * 1000L;
    private static final long RETRY_MS = 5000L;
    private static final long FADE_MS = 1000L;
    private static final long CACHE_BYTES = 500L * 1024 * 1024;
    private static final int MAX_ATTEMPTS = 5;
    private static final int HISTORY_MAX = 100;
    private static final float SWIPE_MIN_DP = 60f;
    private static final long OFFLINE_MS = 3 * 60 * 1000L;
    private static final long PRECACHE_START_DELAY_MS = 20 * 1000L;
    private static final long WEATHER_MS = 30 * 60 * 1000L;
    private static final long WEATHER_MAX_AGE_MS = 12 * 60 * 60 * 1000L;

    private final Handler ui = new Handler();
    private final ExecutorService listExec = Executors.newSingleThreadExecutor();
    private final ExecutorService loadExec = Executors.newSingleThreadExecutor();
    private final ExecutorService weatherExec = Executors.newSingleThreadExecutor();
    private final ExecutorService precacheExec = Executors.newSingleThreadExecutor();
    private final ExecutorService navExec = Executors.newSingleThreadExecutor();
    /** Per-connection offline mode: connection id -> until when it is skipped. */
    private final java.util.concurrent.ConcurrentHashMap<String, Long> downUntil =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private volatile boolean precacheRunning;
    private volatile boolean precacheCancel;
    /** A precache request arrived while one was running: do one more pass at the end. */
    private volatile boolean precacheAgain;

    private View root;
    private ImageView imageA;
    private ImageView imageB;
    private ImageView front;
    private View clockBox;
    private TextView status;
    private View nightOverlay;
    private TextView clockDate;
    private TextView photoDate;
    private TextView photoPlace;
    private LinearLayout photoInfo;
    /** Second date + place box, for the right photo when two portrait photos are shown. */
    private LinearLayout photoInfo2;
    private TextView photoDate2;
    private TextView photoPlace2;
    /** Second photo of a pair: the prepared one and the shown one. */
    private File pendingFile2;
    private File shownFile2;
    private PhotoDates dates;
    private TextView clockTime;
    private TextView wxPlace;
    private TextView wxTomLabel;
    private View weatherBox;
    private ImageView wxIcon;
    private ImageView wxIconTom;
    private TextView wxTemp;
    private TextView wxRange;
    private TextView wxTom;

    private Config cfg;
    private String sourceKey;
    private volatile Sources sources;
    private PhotoRepository repo;
    private volatile PhotoCache cache;
    private String cacheLocation;
    private WifiManager.WifiLock wifiLock;

    private Bitmap current;
    private Bitmap pending;
    private File pendingFile;
    private String pendingWhy = "";
    /** Blurred background of the pending photo, or null. */
    private Bitmap pendingBlur;
    private int pendingCycle = -1;
    private int pendingCycle2 = -1;
    /** Recently shown (cache) files, for swiping back. */
    private final List<Shown> history = new ArrayList<Shown>();

    /** One screen of the history: a photo, or two portrait photos side by side (file2). */
    private static final class Shown {
        final File file;
        final File file2;

        Shown(File file, File file2) {
            this.file = file;
            this.file2 = file2;
        }
    }

    private int histPos = -1;
    private boolean navLoading;
    /** Tap = pause: the current photo stays until the next tap (swipe still works). */
    private boolean paused;
    /** Language the screen was built with; if it changes in settings, the activity is recreated. */
    private String langCode;
    /** Screen turned off over the network (/screen/off); cleared by /screen/on or a tap. */
    private boolean remoteDark;

    /** Commands from the HTTP control server; run on the UI thread. */
    private final ControlServer.Target remoteTarget = new ControlServer.Target() {
        @Override
        public String command(String cmd) {
            if (destroyed) {
                return "{\"ok\":false,\"error\":\"closing\"}";
            }
            if ("next".equals(cmd) || "prev".equals(cmd)) {
                navigate("next".equals(cmd) ? 1 : -1);
            } else if ("toggle".equals(cmd) || ("pause".equals(cmd) && !paused) || ("resume".equals(cmd) && paused)) {
                if (!night) {
                    togglePause();
                }
            } else if ("screen/off".equals(cmd)) {
                FileLog.i("Screen off (network)");
                remoteDark = true;
                updateDark();
            } else if ("screen/on".equals(cmd)) {
                FileLog.i("Screen on (network)");
                remoteDark = false;
                if (NightScheduler.isNight(cfg)) {
                    startManualWake();
                }
                updateDark();
                ControlServer.wakeScreen(MainActivity.this);
            } else if (!"status".equals(cmd) && !"pause".equals(cmd) && !"resume".equals(cmd)) {
                return null;
            }
            File f = histPos >= 0 && histPos < history.size() ? history.get(histPos).file : null;
            return "{\"ok\":true,\"paused\":" + paused + ",\"screen\":\"" + (night ? "dark" : "on")
                    + "\",\"night_schedule\":" + nightSched + ",\"too_hot\":" + hot + ",\"remote_dark\":" + remoteDark
                    + ",\"interval_sec\":" + cfg.intervalSec
                    + ",\"photo\":" + (f == null ? "null" : ControlServer.json(f.getName())) + "}";
        }
    };

    // ---------- brightness from room light ----------
    private android.hardware.SensorManager sensors;
    private android.hardware.Sensor lightSensor;
    private float smoothLux = -1f;
    /** Last brightness set from the sensor (0..1); -1 = not set, the system brightness applies. */
    private float lastBright = -1f;
    private final android.hardware.SensorEventListener lightListener = new android.hardware.SensorEventListener() {
        @Override
        public void onSensorChanged(android.hardware.SensorEvent e) {
            float lux = e.values[0];
            smoothLux = smoothLux < 0 ? lux : smoothLux * 0.7f + lux * 0.3f;
            float target = brightnessFor(smoothLux);
            if (!night && (lastBright < 0 || Math.abs(target - lastBright) > 0.04f)) {
                lastBright = target;
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = target;
                getWindow().setAttributes(lp);
            }
        }

        @Override
        public void onAccuracyChanged(android.hardware.Sensor s, int a) {
        }
    };

    /** Log scale: below 2 lux 8% (dark room), above 400 lux 100% (daylight / bright light). */
    static float brightnessFor(float lux) {
        if (lux <= 2f) {
            return 0.08f;
        }
        if (lux >= 400f) {
            return 1f;
        }
        return 0.08f + 0.92f * (float) (Math.log10(lux / 2f) / Math.log10(200f));
    }

    private void startLightSensor() {
        if (sensors == null) {
            sensors = (android.hardware.SensorManager) getSystemService(Context.SENSOR_SERVICE);
            lightSensor = sensors == null ? null : sensors.getDefaultSensor(android.hardware.Sensor.TYPE_LIGHT);
        }
        if (cfg.autoBrightness && lightSensor != null) {
            sensors.registerListener(lightListener, lightSensor, android.hardware.SensorManager.SENSOR_DELAY_NORMAL);
        } else if (lastBright >= 0) {
            // option turned off: back to the system brightness
            lastBright = -1f;
            smoothLux = -1f;
            if (!night) {
                WindowManager.LayoutParams lp = getWindow().getAttributes();
                lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
                getWindow().setAttributes(lp);
            }
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        Lang.apply(this);
    }
    private ImageView pauseIcon;
    /** Direction of the last swipe (+1 next, -1 previous) until the photo shows; 0 = no swipe. */
    private int slideDir;
    private static final long SWIPE_FADE_MS = 400L;
    private static final float NUDGE_DP = 36f;
    /** If the photo requested by a swipe never arrives, move the current image back. */
    private final Runnable nudgeReset = new Runnable() {
        @Override
        public void run() {
            if (slideDir != 0 && !fading) {
                slideDir = 0;
                front.animate().translationX(0f).alpha(1f).setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator()).setDuration(200).start();
            }
        }
    };
    private boolean showNextWhenReady;
    /** Started after a tablet restart, not by a person: at night the screen stays off. */
    private boolean startedByBoot;
    private boolean preparing;
    private boolean fading;
    /** Dark screen (night, temperature or network); the slideshow is stopped. */
    private boolean night;
    private boolean nightSched;
    private boolean hot;
    /** Manual wake-up at night: until when (elapsedRealtime) photos are shown. */
    private long manualWakeUntil;
    private boolean destroyed;
    private long nextRefreshAt;
    private long nextWeatherAt;
    private int shownSinceSave;
    private long weatherOkAt;
    private int weatherFailures;
    private boolean weatherInFlight;
    private boolean netReceiverOn;
    private String weatherKey;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        Lang.apply(this);
        langCode = Lang.code(this);
        startedByBoot = savedInstanceState == null && getIntent().getBooleanExtra(BootReceiver.EXTRA_BOOT, false);
        setContentView(R.layout.activity_main);
        ControlServer.setTarget(remoteTarget);

        root = findViewById(R.id.root);
        imageA = (ImageView) findViewById(R.id.imageA);
        imageB = (ImageView) findViewById(R.id.imageB);
        clockBox = findViewById(R.id.clockBox);
        status = (TextView) findViewById(R.id.status);
        nightOverlay = findViewById(R.id.nightOverlay);
        front = imageA;
        clockDate = (TextView) findViewById(R.id.clockDate);
        photoDate = (TextView) findViewById(R.id.photoDate);
        photoPlace = (TextView) findViewById(R.id.photoPlace);
        photoInfo = (LinearLayout) findViewById(R.id.photoInfo);
        photoInfo2 = new LinearLayout(this);
        photoInfo2.setOrientation(LinearLayout.VERTICAL);
        photoInfo2.setAlpha(0.85f);
        photoInfo2.setVisibility(View.GONE);
        photoDate2 = infoText();
        photoPlace2 = infoText();
        photoInfo2.addView(photoDate2);
        photoInfo2.addView(photoPlace2);
        ((FrameLayout) root).addView(photoInfo2, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        clockTime = (TextView) findViewById(R.id.clockTime);
        wxPlace = (TextView) findViewById(R.id.wxPlace);
        wxTomLabel = (TextView) findViewById(R.id.wxTomLabel);
        weatherBox = findViewById(R.id.weatherBox);
        wxIcon = (ImageView) findViewById(R.id.wxIcon);
        wxIconTom = (ImageView) findViewById(R.id.wxIconTom);
        wxTemp = (TextView) findViewById(R.id.wxTemp);
        wxRange = (TextView) findViewById(R.id.wxRange);
        wxTom = (TextView) findViewById(R.id.wxTom);
        pauseIcon = (ImageView) findViewById(R.id.pauseIcon);

        if (Build.VERSION.SDK_INT >= 23) {
            List<String> perms = new ArrayList<String>();
            for (String perm : new String[]{Manifest.permission.ACCESS_COARSE_LOCATION,
                    Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}) {
                if (checkSelfPermission(perm) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    perms.add(perm);
                }
            }
            if (!perms.isEmpty()) {
                requestPermissions(perms.toArray(new String[perms.size()]), 1);
            }
        }

        final float swipeMinPx = SWIPE_MIN_DP * getResources().getDisplayMetrics().density;
        final GestureDetector gestures = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                if (night && (nightSched || remoteDark)) {
                    remoteDark = false;
                    manualWake();
                    return true;
                }
                if (!night) {
                    togglePause();
                    return true;
                }
                return false;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                showPhotoMenu();
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (e1 == null || e2 == null) {
                    return false;
                }
                float dx = e2.getX() - e1.getX();
                float dy = e2.getY() - e1.getY();
                if (Math.abs(dx) < swipeMinPx || Math.abs(dx) < Math.abs(dy) * 1.5f) {
                    return false;
                }
                // left = next, right = previous (like galleries)
                navigate(dx < 0 ? 1 : -1);
                return true;
            }
        });
        root.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                return gestures.onTouchEvent(e);
            }
        });

        cfg = Config.load(this);
        cacheLocation = cfg.cacheLocation;
        cache = new PhotoCache(PhotoCache.resolveDir(this, cacheLocation), CACHE_BYTES);
        cache.setTargetSide(PhotoCache.sideFor(cfg.cacheRes, screenSide()));
        dates = new PhotoDates(new File(getFilesDir(), "photo_dates.txt"));
        cache.setDates(dates);
        FileLog.i("Cache in " + cache.getDir() + ", side " + cache.getTargetSide() + " px");
        purgeOtherSidesAsync();
        repo = new PhotoRepository(new File(getFilesDir(), "index.txt"));
        repo.setDates(dates);
        repo.load(cfg.order);

        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL, "lanframe");
        wifiLock.setReferenceCounted(false);
        android.preference.PreferenceManager.getDefaultSharedPreferences(this)
                .registerOnSharedPreferenceChangeListener(prefsListener);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!Lang.code(this).equals(langCode)) {
            recreate(); // language changed in settings
            return;
        }
        cfg = Config.load(this);
        startLightSensor();
        if (!cfg.cacheLocation.equals(cacheLocation)) {
            moveCache(cfg.cacheLocation);
        }
        cache.setMaxBytes(cfg.cacheMb * 1024L * 1024L);
        int side = PhotoCache.sideFor(cfg.cacheRes, screenSide());
        if (side != cache.getTargetSide()) {
            FileLog.i("New cache resolution: " + cache.getTargetSide() + " -> " + side + " px, converting again");
            cache.setTargetSide(side);
            purgeOtherSidesAsync();
        }
        setRequestedOrientation(cfg.screenOrientation());
        hideSystemUi();
        wifiLock.acquire();

        ImageView.ScaleType st = cfg.fill ? ImageView.ScaleType.CENTER_CROP : ImageView.ScaleType.FIT_CENTER;
        imageA.setScaleType(st);
        imageB.setScaleType(st);
        clockBox.setVisibility(cfg.showClock || cfg.showWeather ? View.VISIBLE : View.GONE);
        clockTime.setVisibility(cfg.showClock ? View.VISIBLE : View.GONE);
        clockDate.setVisibility(cfg.showClock ? View.VISIBLE : View.GONE);
        applyWidgetLayout();
        if (!cfg.showPhotoDate && !cfg.showPhotoPlace && !cfg.onThisDay) {
            photoInfo.setVisibility(View.GONE);
        }
        if (!cfg.blurBackground || cfg.fill) {
            imageA.setBackground(null);
            imageB.setBackground(null);
        }

        applySources();
        if (!cfg.order.equals(repo.getOrderMode())) {
            repo.setOrder(cfg.order);
        }
        bringBackRestored();
        refreshMemories();

        if (!cfg.isSourceConfigured() && cache.listCached().isEmpty()) {
            showStatus(getString(R.string.status_not_configured));
        } else if (current == null) {
            showStatus(getString(R.string.status_loading));
        }

        updateDate();
        // returning to the frame at night = a user action (power button, leaving settings)
        // (but not when the tablet restarted by itself, e.g. after a power cut)
        if (NightScheduler.isNight(cfg) && !startedByBoot) {
            startManualWake();
        }
        startedByBoot = false;
        updateDark();
        if (!night) {
            ui.removeCallbacks(tick);
            ui.post(tick);
        }
        ui.postDelayed(nightCheck, 60 * 1000L);
        scheduleRefresh(Math.max(0, nextRefreshAt - SystemClock.elapsedRealtime()));

        String wk = cfg.showWeather + "|" + cfg.weatherCity;
        if (!wk.equals(weatherKey)) {
            weatherKey = wk;
            nextWeatherAt = 0;
        }
        showWeather(cfg.showWeather ? WeatherData.loadCached(this) : null);
        ui.postDelayed(weatherUpdate, Math.max(0, nextWeatherAt - SystemClock.elapsedRealtime()));
        registerReceiver(netReceiver, new IntentFilter(ConnectivityManager.CONNECTIVITY_ACTION));
        netReceiverOn = true;
        ui.postDelayed(precacheStarter, PRECACHE_START_DELAY_MS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        nextWeatherAt = 0;
        ui.removeCallbacks(weatherUpdate);
        ui.post(weatherUpdate);
    }

    @Override
    protected void onPause() {
        if (sensors != null) {
            sensors.unregisterListener(lightListener);
        }
        super.onPause();
        listExec.execute(new Runnable() {
            @Override
            public void run() {
                repo.save();
            }
        });
        if (netReceiverOn) {
            unregisterReceiver(netReceiver);
            netReceiverOn = false;
        }
        closePhotoMenu();
        hideUndo();
        // precache keeps running while settings are open; it stops only in onDestroy
        ui.removeCallbacksAndMessages(null);
        if (wifiLock.isHeld()) {
            wifiLock.release();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        destroyed = true;
        ControlServer.clearTarget(remoteTarget);
        android.preference.PreferenceManager.getDefaultSharedPreferences(this)
                .unregisterOnSharedPreferenceChangeListener(prefsListener);
        listExec.shutdownNow();
        loadExec.shutdownNow();
        weatherExec.shutdownNow();
        precacheExec.shutdownNow();
        navExec.shutdownNow();
        imageA.setImageDrawable(null);
        imageB.setImageDrawable(null);
        recycle(current);
        recycle(pending);
        current = null;
        pending = null;
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemUi();
        }
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    /**
     * Sources (connections, folders) changed: new connections and an immediate re-index.
     * The cycle is not reset: setAll() adds new photos and drops the ones that disappeared.
     */
    private boolean applySources() {
        String key = cfg.sourceKey();
        if (key.equals(sourceKey)) {
            return false;
        }
        sourceKey = key;
        sources = new Sources(cfg, dates);
        nextRefreshAt = 0;
        downUntil.clear();
        return true;
    }

    /** Source settings apply immediately, even while the settings screen is still open. */
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener prefsListener =
            new android.content.SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(android.content.SharedPreferences sp, String key) {
                    if ("show_photo_date".equals(key) || "show_photo_place".equals(key) || "on_this_day".equals(key)) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed) {
                                    return;
                                }
                                cfg = Config.load(MainActivity.this);
                                if (needsDates()) {
                                    // fill in dates for photos already in the cache
                                    ui.removeCallbacks(precacheStarter);
                                    ui.postDelayed(precacheStarter, 500);
                                }
                            }
                        });
                    }
                    if (SmbConn.PREF_KEY.equals(key) || ImmichConn.PREF_KEY.equals(key) || "local_folders".equals(key)
                            || "recursive".equals(key)) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (destroyed) {
                                    return;
                                }
                                cfg = Config.load(MainActivity.this);
                                if (applySources()) {
                                    FileLog.i("Sources changed: re-indexing now");
                                    scheduleRefresh(500);
                                }
                            }
                        });
                    }
                }
            };

    // ---------- indexing ----------

    private void scheduleRefresh(long delayMs) {
        ui.removeCallbacks(refresh);
        ui.postDelayed(refresh, delayMs);
    }

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (!cfg.isSourceConfigured()) {
                return;
            }
            final Sources srcs = sources;
            final String mode = cfg.order;
            final Config cfgNow = cfg;
            final boolean smbOn = cfg.hasRemote();
            final boolean localOn = cfg.hasLocal();
            listExec.execute(new Runnable() {
                @Override
                public void run() {
                    long delay = REFRESH_OK_MS;
                    List<PhotoRef> list = new ArrayList<PhotoRef>();
                    if (localOn) {
                        list.addAll(LocalPhotoSource.list(cfgNow));
                    }
                    if (smbOn) {
                        List<PhotoRef> previous = repo.snapshot();
                        for (RemoteSource src : srcs.all()) {
                            try {
                                list.addAll(src.list());
                                markShareUp(src);
                            } catch (Exception e) {
                                FileLog.e("Listing failed: " + src.label(), e);
                                markShareDown(src);
                                delay = REFRESH_FAIL_MS;
                                // keep this connection's photos known from last time
                                for (PhotoRef r : previous) {
                                    if (!r.isLocal() && srcs.forUrl(r.url) == src) {
                                        list.add(r);
                                    }
                                }
                            }
                        }
                    }
                    repo.setAll(list, mode);
                    repo.save();
                    FileLog.i("Index updated: " + list.size() + " photos");
                    final long d = delay;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            nextRefreshAt = SystemClock.elapsedRealtime() + d;
                            if (destroyed) {
                                return;
                            }
                            scheduleRefresh(d);
                            refreshMemories();
                            ui.removeCallbacks(precacheStarter);
                            ui.post(precacheStarter);
                            if (current == null && pending == null && !preparing) {
                                ui.removeCallbacks(tick);
                                ui.post(tick);
                            }
                        }
                    });
                }
            });
        }
    };

    // ---------- slideshow ----------

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (night || fading || paused) {
                return;
            }
            if (histPos < history.size() - 1) {
                // the user went back in history: advance through history up to the end
                loadHistory(histPos + 1);
                ui.postDelayed(tick, cfg.intervalSec * 1000L);
            } else if (pending != null) {
                Bitmap b = pending;
                File f = pendingFile;
                pending = null;
                pendingFile = null;
                shownFile2 = pendingFile2;
                pendingFile2 = null;
                show(b, f, true, pendingBlur);
                ui.postDelayed(tick, cfg.intervalSec * 1000L);
                if (++shownSinceSave >= 20) {
                    shownSinceSave = 0;
                    listExec.execute(new Runnable() {
                        @Override
                        public void run() {
                            repo.save();
                        }
                    });
                }
            } else {
                if (!preparing) {
                    prepareNext();
                }
                ui.postDelayed(tick, RETRY_MS);
            }
        }
    };

    /** Copy of the recent photos for the loader thread (lastShown is changed only on the UI thread). */
    private volatile java.util.Set<String> recentSnapshot = new java.util.HashSet<String>();

    private void prepareNext() {
        preparing = true;
        recentSnapshot = recentNames(Math.max(10, Math.min(200, repo.size() / 2)));
        final int side = displaySide();
        final boolean fill = cfg.fill;
        final Sources src = sources;
        final int sw = root.getWidth();
        final int sh = root.getHeight();
        final boolean dual = cfg.dualPortrait && sw > sh && sh > 0;
        loadExec.execute(new Runnable() {
            @Override
            public void run() {
                final Loaded l = dual ? loadDual(src, side, fill, sw, sh) : takeCarryOrLoad(src, side, fill);
                addBlur(l, fill, sw, sh);
                final Bitmap b = l != null ? l.bitmap : null;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        preparing = false;
                        if (destroyed) {
                            recycle(b);
                            return;
                        }
                        if (b == null) {
                            if (current == null || history.isEmpty()) {
                                // nothing left to show (also after hiding the last photo)
                                clearPhoto();
                                boolean allHidden = repo.size() > 0 && !repo.hasVisible();
                                showStatus(allHidden ? getString(R.string.status_all_hidden) : getString(cfg.isSourceConfigured()
                                        ? R.string.status_no_photos : R.string.status_not_configured));
                            }
                            return;
                        }
                        recycle(pending);
                        pending = b;
                        pendingFile = l.file;
                        pendingWhy = l.why;
                        pendingBlur = l.blur;
                        pendingFile2 = l.file2;
                        pendingCycle = l.cycle;
                        pendingCycle2 = l.cycle2;
                        if ((current == null || showNextWhenReady) && !night) {
                            showNextWhenReady = false;
                            ui.removeCallbacks(tick);
                            ui.post(tick);
                        }
                    }
                });
            }
        });
    }

    /**
     * Runs on a background thread. Takes the next photo in order; downloads it if not cached.
     * When a source is unavailable, its uncached photos are skipped right away (no timeouts).
     */
    private Loaded loadOne(Sources srcs, int side, boolean fill) {
        int tries = 0;
        int scanned = 0;
        int limit = Math.max(MAX_ATTEMPTS, Math.min(repo.size(), 300));
        PhotoRef memory = cfg.onThisDay ? repo.nextMemory() : null;
        while (scanned < limit && tries < MAX_ATTEMPTS) {
            boolean isMemory = memory != null;
            PhotoRef ref = isMemory ? memory : repo.next();
            memory = null;
            if (ref == null) {
                break;
            }
            scanned++;
            File f = cache.get(ref);
            if (f == null) {
                RemoteSource src = ref.isLocal() || srcs == null ? null : srcs.forUrl(ref.url);
                if (!ref.isLocal() && (src == null || shareDown(src))) {
                    continue;
                }
                tries++;
                try {
                    f = cache.put(ref, src);
                    if (src != null) {
                        markShareUp(src);
                    }
                } catch (Exception e) {
                    FileLog.e("Load failed: " + ref.url, e);
                    if (src != null) {
                        markShareDown(src);
                    }
                    continue;
                }
                if (f == null) {
                    continue;
                }
            }
            Bitmap b = BitmapLoader.load(f, side, side, fill);
            if (b != null) {
                Loaded l = new Loaded(b, f).why(isMemory ? "on this day" : "cycle " + repo.position());
                l.cycle = isMemory ? -1 : repo.cycle();
                return l;
            }
            tries++;
        }
        // empty index or nothing downloadable right now (source off, errors): a cached photo,
        // avoiding the recently shown ones
        java.util.Set<String> recent = recentSnapshot;
        File f = cache.randomCachedExcept(repo.random(), recent);
        if (f == null) {
            return null;
        }
        FileLog.i("No new photo available (scanned " + scanned + ", attempts " + tries
                + "), using one from the cache");
        Bitmap b = BitmapLoader.load(f, side, side, fill);
        return b != null ? new Loaded(b, f).why("cache fallback") : null;
    }

    /**
     * Photos taken from the order but not shown yet (landscape ones skipped while looking for a
     * portrait partner). Only the file is kept, not the bitmap, to save memory; loadExec thread only.
     */
    private final java.util.ArrayDeque<Loaded> carry = new java.util.ArrayDeque<Loaded>();
    /** How many photos ahead to look for a portrait partner. */
    private static final int DUAL_LOOKAHEAD = 8;

    private Loaded takeCarryOrLoad(Sources src, int side, boolean fill) {
        while (!carry.isEmpty()) {
            Loaded c = carry.poll();
            if (HiddenPhotos.isHiddenKey(PhotoDates.keyOfCacheFile(c.file))) {
                continue;
            }
            Bitmap b = c.file.exists() ? BitmapLoader.load(c.file, side, side, fill) : null;
            if (b != null) {
                Loaded l = new Loaded(b, c.file).why(c.why + " (postponed)");
                l.cycle = c.cycle;
                return l;
            }
        }
        return loadOne(src, side, fill);
    }

    /** Puts a photo aside for later, without its bitmap. */
    private void postpone(Loaded l) {
        recycle(l.bitmap);
        Loaded c = new Loaded(null, l.file).why(l.why);
        c.cycle = l.cycle;
        carry.add(c);
    }

    private static boolean portrait(Bitmap b) {
        return b.getHeight() > b.getWidth() * 1.05f;
    }

    /**
     * Landscape screen: a portrait photo is paired with the next portrait photo in order (looking
     * up to DUAL_LOOKAHEAD photos ahead). Skipped landscape photos are not lost: they are shown
     * right after the pair, in their order.
     */
    private Loaded loadDual(Sources src, int side, boolean fill, int sw, int sh) {
        Loaded a = takeCarryOrLoad(src, side, fill);
        if (a == null || !portrait(a.bitmap)) {
            return a;
        }
        Loaded b = null;
        for (int i = 0; i < DUAL_LOOKAHEAD; i++) {
            Loaded c = loadOne(src, side, fill);
            if (c == null) {
                break;
            }
            if (c.file.equals(a.file)) {
                recycle(c.bitmap);
                break; // only one photo available (e.g. cache fallback)
            }
            if (portrait(c.bitmap)) {
                b = c;
                break;
            }
            postpone(c);
        }
        if (b == null) {
            return a;
        }
        try {
            Bitmap out = sideBySide(a.bitmap, b.bitmap, fill, sw, sh);
            recycle(a.bitmap);
            recycle(b.bitmap);
            Loaded pair = new Loaded(out, a.file).why(a.why + " + pair " + b.file.getName());
            pair.file2 = b.file;
            pair.cycle = a.cycle;
            pair.cycle2 = b.cycle;
            return pair;
        } catch (OutOfMemoryError e) {
            FileLog.i("Not enough memory for two photos side by side, showing one");
            postpone(b);
            return a;
        }
    }

    /** Two portrait photos on one landscape screen; the originals are not recycled. */
    private Bitmap sideBySide(Bitmap a, Bitmap b, boolean fill, int sw, int sh) {
        Bitmap out = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(out);
        c.drawColor(0xFF000000);
        int gap = Math.max(2, Math.round(6 * getResources().getDisplayMetrics().density));
        int half = (sw - gap) / 2;
        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        if (cfg.blurBackground && !fill) {
            drawBlur(c, a, new android.graphics.Rect(0, 0, half, sh), p);
            drawBlur(c, b, new android.graphics.Rect(sw - half, 0, sw, sh), p);
        }
        drawInto(c, a, new android.graphics.Rect(0, 0, half, sh), fill, p);
        drawInto(c, b, new android.graphics.Rect(sw - half, 0, sw, sh), fill, p);
        return out;
    }

    private static void drawBlur(android.graphics.Canvas c, Bitmap photo, android.graphics.Rect box,
                                 android.graphics.Paint p) {
        Bitmap blur = Blur.of(photo, box.width(), box.height());
        if (blur != null) {
            c.drawBitmap(blur, null, box, p);
            blur.recycle();
        }
    }

    /** Blurred background for a single photo (two photos have it drawn in already). Background thread. */
    private void addBlur(Loaded l, boolean fill, int sw, int sh) {
        if (!cfg.blurBackground || fill || l == null || l.bitmap == null || l.file2 != null || sw <= 0 || sh <= 0) {
            return;
        }
        float photo = l.bitmap.getWidth() / (float) l.bitmap.getHeight();
        float screen = sw / (float) sh;
        if (Math.abs(photo / screen - 1f) > 0.01f) { // otherwise there are no bars
            l.blur = Blur.of(l.bitmap, sw, sh);
        }
    }

    /**
     * A screen from the history, as it was shown: the pair again if the screen is still landscape and
     * both files are still there, otherwise the one that is left. bitmap == null: nothing is left.
     */
    private Loaded reload(Shown h, int side, boolean fill, int sw, int sh) {
        Bitmap a = h.file.exists() ? BitmapLoader.load(h.file, side, side, fill) : null;
        if (h.file2 == null || (a != null && (sw <= sh || sh <= 0))) {
            return new Loaded(a, h.file);
        }
        Bitmap b = h.file2.exists() ? BitmapLoader.load(h.file2, side, side, fill) : null;
        if (a == null) {
            return new Loaded(b, h.file2);
        }
        if (b == null) {
            return new Loaded(a, h.file);
        }
        try {
            Loaded pair = new Loaded(sideBySide(a, b, fill, sw, sh), h.file);
            pair.file2 = h.file2;
            recycle(a);
            recycle(b);
            return pair;
        } catch (OutOfMemoryError e) {
            recycle(b);
            return new Loaded(a, h.file);
        }
    }

    /** Fit (whole photo, centered) or fill (fills the area, crops the edges). */
    private static void drawInto(android.graphics.Canvas c, Bitmap b, android.graphics.Rect box, boolean fill,
                                 android.graphics.Paint p) {
        float s = fill ? Math.max(box.width() / (float) b.getWidth(), box.height() / (float) b.getHeight())
                : Math.min(box.width() / (float) b.getWidth(), box.height() / (float) b.getHeight());
        float w = b.getWidth() * s;
        float h = b.getHeight() * s;
        float l = box.left + (box.width() - w) / 2f;
        float t = box.top + (box.height() - h) / 2f;
        c.save();
        c.clipRect(box);
        c.drawBitmap(b, null, new android.graphics.RectF(l, t, l + w, t + h), p);
        c.restore();
    }

    private static final class Loaded {
        final Bitmap bitmap;
        final File file;
        /** Where the photo comes from, for the log: "cycle 12/450" or "cache fallback". */
        String why = "";
        /** Second photo, when two portrait photos are side by side. */
        File file2;
        /** Small blurred background (see Blur), or null. */
        Bitmap blur;
        /** Cycle the photo was taken from (for repeat detection). */
        int cycle = -1;
        int cycle2 = -1;

        Loaded(Bitmap bitmap, File file) {
            this.bitmap = bitmap;
            this.file = file;
        }

        Loaded why(String w) {
            why = w;
            return this;
        }
    }

    // ---------- repeat detection ----------

    /** File -> cycle in which it was last shown (current session only). */
    private final java.util.LinkedHashMap<String, Integer> lastShown = new java.util.LinkedHashMap<String, Integer>() {
        @Override
        protected boolean removeEldestEntry(java.util.Map.Entry<String, Integer> e) {
            return size() > 5000;
        }
    };

    /**
     * Logs every new photo. "REPEAT" only if it was already shown in the same cycle (a real bug).
     * Coming back in a later cycle is normal; photos are counted, not screens (a pair = 2 photos).
     */
    private void noteShown(File f, String why, int cycle) {
        if (f == null) {
            return;
        }
        String k = f.getName();
        Integer prev = lastShown.remove(k);
        lastShown.put(k, cycle);
        if (cycle >= 0 && prev != null && prev == cycle) {
            FileLog.i("REPEAT in the same cycle: " + k + " - " + why);
        } else {
            FileLog.i("Showing " + k + " - " + why);
        }
    }

    /** Recently shown files, so the cache fallback does not pick them again. */
    private java.util.Set<String> recentNames(int n) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        List<String> keys = new ArrayList<String>(lastShown.keySet());
        for (int i = keys.size() - 1; i >= 0 && out.size() < n; i--) {
            out.add(keys.get(i));
        }
        return out;
    }

    /** Square target on the long side: the same photo works in portrait and landscape. */
    private int displaySide() {
        return screenSide();
    }

    // ---------- swipe: next / previous ----------

    /** dir = +1 next, -1 previous. Restarts the interval. */
    private void navigate(int dir) {
        if (night || fading || navLoading) {
            return;
        }
        boolean hasTarget = dir > 0 || histPos > 0;
        if (!hasTarget) {
            bounce(dir); // start of history: nothing further back
            return;
        }
        // immediate swipe feedback: the current photo moves a little with the finger
        slideDir = dir;
        front.animate().translationX(-dir * NUDGE_DP * getResources().getDisplayMetrics().density)
                .alpha(0.85f).setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator()).setDuration(120).start();
        ui.removeCallbacks(nudgeReset);
        ui.postDelayed(nudgeReset, 5000);
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, cfg.intervalSec * 1000L);
        if (dir > 0 && histPos >= history.size() - 1) {
            // at the end of history: a new photo
            if (pending != null) {
                Bitmap b = pending;
                File f = pendingFile;
                pending = null;
                pendingFile = null;
                shownFile2 = pendingFile2;
                pendingFile2 = null;
                show(b, f, true, pendingBlur);
            } else {
                showNextWhenReady = true;
                if (!preparing) {
                    prepareNext();
                }
            }
            return;
        }
        int target = histPos + dir;
        if (target >= 0 && target < history.size()) {
            loadHistory(target);
        }
    }

    // ---------- hide a photo ----------

    private static final long MENU_MS = 20 * 1000L;
    private static final long UNDO_MS = 8 * 1000L;
    private android.app.AlertDialog photoMenu;
    private LinearLayout undoBar;
    private Runnable undoAction;

    private final Runnable menuCloser = new Runnable() {
        @Override
        public void run() {
            closePhotoMenu();
        }
    };

    private final Runnable undoCloser = new Runnable() {
        @Override
        public void run() {
            hideUndo();
        }
    };

    private void openSettings() {
        startActivity(new Intent(this, SettingsActivity.class));
    }

    /** Long press: hide the photo (for two portrait photos: the left or the right one) or open the settings. */
    private void showPhotoMenu() {
        final Shown h = histPos >= 0 && histPos < history.size() ? history.get(histPos) : null;
        if (night || current == null || h == null) {
            openSettings();
            return;
        }
        // shownFile2, not h.file2: in portrait only the first photo of a pair is on screen
        final boolean pair = shownFile2 != null;
        String[] items = pair
                ? new String[]{Lang.s(R.string.menu_hide_left), Lang.s(R.string.menu_hide_right), Lang.s(R.string.menu_settings)}
                : new String[]{Lang.s(R.string.menu_hide), Lang.s(R.string.menu_settings)};
        closePhotoMenu();
        photoMenu = new android.app.AlertDialog.Builder(UiScale.dialogContext(this))
                .setItems(items, new android.content.DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(android.content.DialogInterface d, int which) {
                        if (which == 0) {
                            hidePhoto(h, h.file);
                        } else if (pair && which == 1) {
                            hidePhoto(h, h.file2);
                        } else {
                            openSettings();
                        }
                    }
                }).create();
        photoMenu.show();
        ui.removeCallbacks(menuCloser);
        ui.postDelayed(menuCloser, MENU_MS);
    }

    private void closePhotoMenu() {
        if (photoMenu != null) {
            photoMenu.dismiss();
            photoMenu = null;
        }
    }

    /** Hides one photo of a screen; the other photo of a pair stays, alone. */
    private void hidePhoto(final Shown h, final File target) {
        String key = PhotoDates.keyOfCacheFile(target);
        if (key == null) {
            return;
        }
        final HiddenPhotos.Entry entry = HiddenPhotos.hide(key, target, dates.get(key), dates.place(key), repo);
        if (target.equals(pendingFile) || target.equals(pendingFile2)) {
            recycle(pending);
            pending = null;
            pendingFile = null;
            pendingFile2 = null;
        }
        final int at = history.indexOf(h);
        boolean onScreen = at >= 0 && at == histPos;
        Shown left = null;
        for (int i = history.size() - 1; i >= 0; i--) {
            Shown s = history.get(i);
            if (!target.equals(s.file) && !target.equals(s.file2)) {
                continue;
            }
            File other = target.equals(s.file) ? s.file2 : s.file;
            if (other != null && !other.equals(target)) {
                Shown alone = new Shown(other, null);
                history.set(i, alone);
                if (s == h) {
                    left = alone;
                }
            } else {
                history.remove(i);
                if (i <= histPos) {
                    histPos--;
                }
            }
        }
        if (onScreen) {
            leaveHidden(left);
        }
        final Shown alone = left;
        showUndo(new Runnable() {
            @Override
            public void run() {
                HiddenPhotos.undo(entry);
                int i = alone == null ? -1 : history.indexOf(alone);
                if (i >= 0) {
                    history.set(i, h);
                } else {
                    i = Math.max(0, Math.min(at, history.size()));
                    history.add(i, h);
                    if (i <= histPos) {
                        histPos++;
                    }
                }
                showFromHistory(h);
            }
        });
    }

    /** After hiding: the remaining photo of the pair, or the next photo. */
    private void leaveHidden(final Shown left) {
        if (left != null) {
            showFromHistory(left);
        } else if (fading || navLoading) {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    leaveHidden(null);
                }
            }, 150);
        } else {
            navigate(1);
        }
    }

    /** Shows a screen from the history as soon as the current change is over. */
    private void showFromHistory(final Shown s) {
        if (night) {
            return;
        }
        if (fading || navLoading) {
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    showFromHistory(s);
                }
            }, 150);
            return;
        }
        int i = history.indexOf(s);
        if (i < 0) {
            return;
        }
        showNextWhenReady = false;
        ui.removeCallbacks(tick);
        ui.postDelayed(tick, cfg.intervalSec * 1000L);
        loadHistory(i);
    }

    /** "Photo hidden - Undo", at the bottom, for a few seconds. */
    private void showUndo(Runnable action) {
        undoAction = action;
        if (undoBar == null) {
            float d = getResources().getDisplayMetrics().density;
            int pad = Math.round(16 * d);
            undoBar = new LinearLayout(this);
            android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xE6222222);
            bg.setCornerRadius(8 * d);
            undoBar.setBackground(bg);
            undoBar.setClickable(true); // a tap next to "Undo" must not pause the slideshow
            TextView t = new TextView(this);
            t.setText(Lang.s(R.string.photo_hidden));
            t.setTextColor(0xFFFFFFFF);
            t.setTextSize(18);
            t.setPadding(pad, pad, pad, pad);
            undoBar.addView(t);
            TextView u = new TextView(this);
            u.setText(Lang.s(R.string.undo));
            u.setTextColor(getResources().getColor(R.color.accent));
            u.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            u.setTextSize(18);
            u.setPadding(pad, pad, pad, pad);
            u.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    Runnable r = undoAction;
                    hideUndo();
                    if (r != null) {
                        r.run();
                    }
                }
            });
            undoBar.addView(u);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            lp.bottomMargin = Math.round(48 * d);
            ((FrameLayout) root).addView(undoBar, lp);
        }
        undoBar.setVisibility(View.VISIBLE);
        ui.removeCallbacks(undoCloser);
        ui.postDelayed(undoCloser, UNDO_MS);
    }

    private void hideUndo() {
        undoAction = null;
        if (undoBar != null) {
            undoBar.setVisibility(View.GONE);
        }
    }

    /** Photos shown again from the "Hidden photos" list go back into the current cycle. */
    private void bringBackRestored() {
        List<HiddenPhotos.Entry> back = HiddenPhotos.takeRestored();
        if (back.isEmpty()) {
            return;
        }
        java.util.Set<String> all = new java.util.HashSet<String>();
        // keys only for photos without a known identity
        final java.util.Set<String> keys = new java.util.HashSet<String>();
        final java.util.Set<String> ids = new java.util.HashSet<String>();
        for (HiddenPhotos.Entry e : back) {
            all.add(e.key);
            if (e.id.length() > 0) {
                ids.add(e.id);
            } else {
                keys.add(e.key);
            }
        }
        // seen again in the same cycle on purpose: not a repeat
        for (String name : new ArrayList<String>(lastShown.keySet())) {
            if (all.contains(PhotoDates.keyOfCacheFile(new File(name)))) {
                lastShown.remove(name);
            }
        }
        listExec.execute(new Runnable() {
            @Override
            public void run() {
                repo.bringBack(keys, ids);
            }
        });
    }

    /** Black screen instead of a photo that must not be shown any more. */
    private void clearPhoto() {
        front.setImageDrawable(null);
        front.setBackground(null);
        recycle(current);
        current = null;
        shownFile2 = null;
        photoInfo.setVisibility(View.GONE);
        photoInfo2.setVisibility(View.GONE);
    }

    // ---------- on this day ----------

    /** The day for which the "on this day" photos were last looked up. */
    private String memoryDay;

    private void refreshMemories() {
        if (destroyed) {
            return;
        }
        final boolean on = cfg.onThisDay;
        final String day = PhotoDates.today();
        memoryDay = day;
        listExec.execute(new Runnable() {
            @Override
            public void run() {
                List<PhotoRef> out = new ArrayList<PhotoRef>();
                java.util.Set<String> keys = on ? dates.keysOnThisDay(day) : new java.util.HashSet<String>();
                if (!keys.isEmpty()) {
                    for (PhotoRef r : repo.snapshot()) {
                        if (keys.contains(r.key())) {
                            out.add(r);
                        }
                    }
                }
                repo.setMemories(out);
                if (on) {
                    FileLog.i("On this day: " + out.size() + " photos");
                }
            }
        });
    }

    private void togglePause() {
        paused = !paused;
        FileLog.i(paused ? "Paused" : "Slideshow resumed");
        ui.removeCallbacks(tick);
        if (!paused) {
            ui.postDelayed(tick, cfg.intervalSec * 1000L);
        }
        flashIcon(paused ? R.drawable.ic_overlay_pause : R.drawable.ic_overlay_play);
    }

    /** The icon appears in the center (fade + slight zoom), stays briefly and fades out. */
    private void flashIcon(int res) {
        final ImageView v = pauseIcon;
        v.animate().cancel();
        v.setImageResource(res);
        v.setVisibility(View.VISIBLE);
        v.setAlpha(0f);
        v.setScaleX(0.8f);
        v.setScaleY(0.8f);
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180)
                .setInterpolator(new android.view.animation.DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        v.animate().alpha(0f).scaleX(1.1f).scaleY(1.1f).setStartDelay(600).setDuration(450)
                                .setInterpolator(new android.view.animation.AccelerateInterpolator())
                                .withEndAction(new Runnable() {
                                    @Override
                                    public void run() {
                                        v.setVisibility(View.GONE);
                                        v.animate().setStartDelay(0);
                                    }
                                }).start();
                    }
                }).start();
    }

    /** "End reached" effect: the photo moves a little and springs back. */
    private void bounce(int dir) {
        final float d = -dir * NUDGE_DP * getResources().getDisplayMetrics().density;
        front.animate().translationX(d).setDuration(120).withEndAction(new Runnable() {
            @Override
            public void run() {
                front.animate().translationX(0f).setDuration(220)
                        .setInterpolator(new android.view.animation.OvershootInterpolator(2f)).start();
            }
        }).setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    private void loadHistory(final int target) {
        navLoading = true;
        final Shown h = history.get(target);
        final int side = displaySide();
        final boolean fill = cfg.fill;
        final int sw = root.getWidth();
        final int sh = root.getHeight();
        navExec.execute(new Runnable() {
            @Override
            public void run() {
                final Loaded l = reload(h, side, fill, sw, sh);
                addBlur(l, fill, sw, sh);
                final Bitmap b = l.bitmap;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        navLoading = false;
                        if (destroyed) {
                            recycle(b);
                            return;
                        }
                        if (b == null) {
                            ui.post(nudgeReset);
                            // the file left the cache in the meantime
                            int idx = history.indexOf(h);
                            if (idx >= 0) {
                                history.remove(idx);
                                if (idx <= histPos) {
                                    histPos--;
                                }
                            }
                            return;
                        }
                        if (target < history.size() && history.get(target) == h) {
                            histPos = target;
                        } else if (history.lastIndexOf(h) >= 0) {
                            histPos = history.lastIndexOf(h);
                        }
                        shownFile2 = l.file2;
                        show(b, l.file, false, l.blur);
                    }
                });
            }
        });
    }

    // ---------- offline sources + precache ----------

    private boolean shareDown(RemoteSource src) {
        Long until = downUntil.get(src.id());
        return until != null && SystemClock.elapsedRealtime() < until;
    }

    private boolean anyShareDown() {
        for (Long until : downUntil.values()) {
            if (SystemClock.elapsedRealtime() < until) {
                return true;
            }
        }
        return false;
    }

    private void markShareDown(RemoteSource src) {
        if (!shareDown(src)) {
            FileLog.i(src.label() + " unavailable: using only the cache for it for 3 minutes");
        }
        downUntil.put(src.id(), SystemClock.elapsedRealtime() + OFFLINE_MS);
    }

    private void markShareUp(RemoteSource src) {
        downUntil.remove(src.id());
    }

    private boolean onWifi() {
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkInfo ni = cm.getActiveNetworkInfo();
        return ni != null && ni.isConnected()
                && (ni.getType() == ConnectivityManager.TYPE_WIFI || ni.getType() == ConnectivityManager.TYPE_ETHERNET);
    }

    private int screenSide() {
        Point p = new Point();
        getWindowManager().getDefaultDisplay().getRealSize(p);
        return Math.max(p.x, p.y);
    }

    private void purgeOtherSidesAsync() {
        final PhotoCache c = cache;
        listExec.execute(new Runnable() {
            @Override
            public void run() {
                c.purgeOtherSides();
            }
        });
    }

    /** Cache location change (internal / SD card): converted photos are moved, not downloaded again. */
    private void moveCache(String newLocation) {
        final File from = cache.getDir();
        final File to = PhotoCache.resolveDir(this, newLocation);
        cacheLocation = newLocation;
        if (from.equals(to)) {
            return;
        }
        precacheCancel = true;
        final PhotoCache fresh = new PhotoCache(to, cfg.cacheMb * 1024L * 1024L);
        fresh.setTargetSide(cache.getTargetSide());
        fresh.setDates(dates);
        cache = fresh;
        FileLog.i("Cache moved: " + from + " -> " + to);
        listExec.execute(new Runnable() {
            @Override
            public void run() {
                int n = PhotoCache.moveAll(from, to);
                FileLog.i("Cache: " + n + " photos moved");
            }
        });
    }

    private final Runnable precacheStarter = new Runnable() {
        @Override
        public void run() {
            startPrecache();
        }
    };

    /**
     * Cached photos without a saved date: read it from the original
     * (local files directly; from a share only the first 128 KB, where the EXIF is).
     */
    /** Place name for a photo with GPS (one lookup per ~1 km area; the result is saved). */
    private void resolvePlace(String key) throws InterruptedException {
        double[] ll = dates.gps(key);
        if (ll == null || dates.place(key).length() > 0) {
            return;
        }
        String ck = PhotoDates.coordKey(ll[0], ll[1]);
        String name = dates.cachedPlace(ck);
        if (name == null) {
            name = PlaceResolver.resolve(getApplicationContext(), ll[0], ll[1]);
            if (PlaceResolver.lastWasNetwork) {
                Thread.sleep(1100);
            }
            if (name == null) {
                return;
            }
            dates.cachePlace(ck, name);
            FileLog.i("Place " + ck + " = " + (name.isEmpty() ? "(unknown)" : name));
        }
        dates.setPlace(key, name);
    }

    private void backfillDate(PhotoRef r, Sources srcs, String mode) {
        if (r.isLocal()) {
            dates.put(r.key(), PhotoDates.extract(r.localFile, r.localFile.getName()));
            return;
        }
        RemoteSource rs = srcs != null ? srcs.forUrl(r.url) : null;
        if (!(rs instanceof SmbPhotoSource)) {
            // Immich: date and place already come from the API when listing
            return;
        }
        SmbPhotoSource src = (SmbPhotoSource) rs;
        if (shareDown(src) || ("wifi".equals(mode) && !onWifi())) {
            return;
        }
        File head = new File(getCacheDir(), "exif_head_" + System.nanoTime() + ".jpg");
        try {
            src.downloadHead(r, head, 128 * 1024);
            dates.put(r.key(), PhotoDates.extract(head, PhotoDates.nameOf(r.url)));
        } catch (Exception e) {
            FileLog.e("Cannot read the photo date: " + r.url, e);
            markShareDown(src);
        } finally {
            head.delete();
        }
    }

    private boolean needsDates() {
        return cfg.showPhotoDate || cfg.showPhotoPlace || cfg.onThisDay;
    }

    /** Downloads and downscales, in the background, every photo not yet cached, one by one. */
    private void startPrecache() {
        final String mode = cfg.precache;
        if (precacheRunning) {
            precacheAgain = true;
            return;
        }
        if (("off".equals(mode) && !needsDates()) || !cfg.isSourceConfigured()
                || repo.size() == 0) {
            return;
        }
        precacheAgain = false;
        final Sources srcs = sources;
        final int side = screenSide();
        precacheCancel = false;
        precacheRunning = true;
        precacheExec.execute(new Runnable() {
            @Override
            public void run() {
                List<PhotoRef> all = repo.snapshot();
                int inCache = 0;
                int added = 0;
                int skipped = 0;
                final boolean needPlace = cfg.showPhotoPlace;
                final boolean needDates = needsDates();
                int datesFilled = 0;
                String stop = "complete";
                try {
                    for (PhotoRef r : all) {
                        if (precacheCancel) {
                            stop = "app not in foreground";
                            break;
                        }
                        if (HiddenPhotos.isHidden(r)) {
                            continue;
                        }
                        if (cache.has(r)) {
                            inCache++;
                            if (needDates && dates.needsBackfill(r.key(), needPlace)) {
                                backfillDate(r, srcs, mode);
                                if (!dates.needsBackfill(r.key(), needPlace)) {
                                    datesFilled++;
                                }
                            }
                            if (needPlace) {
                                resolvePlace(r.key());
                            }
                            continue;
                        }
                        if ("off".equals(mode)) {
                            // pre-download is off: this pass only filled in dates
                            continue;
                        }
                        if (cache.isNearlyFull()) {
                            stop = "cache full (raise the limit in settings)";
                            break;
                        }
                        boolean remote = !r.isLocal();
                        RemoteSource src = remote && srcs != null ? srcs.forUrl(r.url) : null;
                        if (remote && (src == null || shareDown(src) || ("wifi".equals(mode) && !onWifi()))) {
                            // network photos wait; local ones continue
                            skipped++;
                            continue;
                        }
                        try {
                            if (cache.put(r, src) != null) {
                                added++;
                                inCache++;
                                if (needPlace) {
                                    resolvePlace(r.key());
                                }
                            }
                            if (src != null) {
                                markShareUp(src);
                            }
                        } catch (Exception e) {
                            FileLog.e("Precache failed: " + r.url, e);
                            if (src != null) {
                                markShareDown(src);
                            }
                            continue;
                        }
                        if (added % 10 == 0) {
                            FileLog.i("Precache: " + inCache + "/" + all.size());
                        }
                        Thread.sleep(300);
                    }
                } catch (InterruptedException e) {
                    stop = "interrupted";
                } finally {
                    precacheRunning = false;
                }
                FileLog.i("Precache stopped (" + stop + "): " + added + " new, " + inCache + "/" + all.size()
                        + " cached" + (skipped > 0 ? ", " + skipped + " network photos postponed" : "")
                        + (needDates ? ", dates filled: " + datesFilled : ""));
                if (cfg.onThisDay && added + datesFilled > 0) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            refreshMemories();
                        }
                    });
                }
                // the list changed while running (e.g. a folder was added): one more pass
                if (precacheAgain || ("complete".equals(stop) && repo.size() != all.size())) {
                    ui.postDelayed(precacheStarter, 2000);
                }
            }
        });
    }

    private void show(final Bitmap b, File file, boolean isNew, Bitmap blur) {
        if (isNew) {
            noteShown(file, pendingWhy, pendingCycle);
            if (shownFile2 != null) {
                noteShown(shownFile2, "pair", pendingCycle2);
            }
        }
        hideStatus();
        updatePhotoInfo(file, shownFile2);
        if (isNew && file != null) {
            history.add(new Shown(file, shownFile2));
            while (history.size() > HISTORY_MAX) {
                history.remove(0);
            }
            histPos = history.size() - 1;
        }
        final ImageView back = front == imageA ? imageB : imageA;
        final ImageView old = front;
        final Bitmap oldBmp = current;

        back.setImageBitmap(b);
        back.setBackground(blur == null ? null : new android.graphics.drawable.BitmapDrawable(getResources(), blur));
        current = b;
        front = back;
        fading = true;
        final int dir = slideDir;
        slideDir = 0;
        ui.removeCallbacks(nudgeReset);
        // on swipe: short crossfade (the move at the start of the gesture is the feedback);
        // no sideways slide, so old tablets do not stutter
        long ms = dir != 0 ? SWIPE_FADE_MS : FADE_MS;
        back.setAlpha(0f);
        back.setTranslationX(0f);
        if (blur != null) {
            back.animate().withLayer(); // photo + background fade as one picture, drawn once
        }
        if (old.getBackground() != null) {
            old.animate().withLayer();
        }
        back.animate().alpha(1f).setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                .setDuration(ms).start();
        old.animate().alpha(0f).setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator())
                .setDuration(ms);
        old.animate().withEndAction(new Runnable() {
            @Override
            public void run() {
                old.setAlpha(0f);
                old.setTranslationX(0f);
                old.setImageDrawable(null);
                old.setBackground(null);
                recycle(oldBmp);
                fading = false;
                if (!destroyed && !night && pending == null && !preparing) {
                    prepareNext();
                }
            }
        }).start();
    }

    private static void recycle(Bitmap b) {
        if (b != null && !b.isRecycled()) {
            b.recycle();
        }
    }

    private void showStatus(String s) {
        status.setText(s);
        status.setVisibility(View.VISIBLE);
    }

    private void hideStatus() {
        status.setVisibility(View.GONE);
    }

    /** Photo date and place, small, in the corner opposite the widget. Hidden when unknown. */
    private TextView infoText() {
        TextView t = new TextView(this);
        t.setTextColor(0xFFFFFFFF);
        t.setShadowLayer(6, 2, 2, 0xCC000000);
        t.setVisibility(View.GONE);
        return t;
    }

    /** Photo date and place (and those of the second photo, for two portrait photos). */
    private void updatePhotoInfo(File f, File f2) {
        fillInfo(f, photoInfo, photoDate, photoPlace);
        fillInfo(f2, photoInfo2, photoDate2, photoPlace2);
        layoutInfos(f2 != null);
    }

    private void fillInfo(File f, LinearLayout box, TextView date, TextView place) {
        String key = f == null ? null : PhotoDates.keyOfCacheFile(f);
        String d = cfg.showPhotoDate && key != null ? dates.get(key) : null;
        String text = d != null && !PhotoDates.UNKNOWN.equals(d) ? PhotoDates.format(d) : "";
        int years = cfg.onThisDay && key != null ? PhotoDates.yearsAgo(dates.get(key), PhotoDates.today()) : 0;
        if (years > 0) {
            text = (text.isEmpty() ? "" : text + " \u00B7 ") + Lang.q(R.plurals.years_ago, years);
        }
        boolean showDate = !text.isEmpty();
        date.setText(text);
        date.setVisibility(showDate ? View.VISIBLE : View.GONE);

        String p = cfg.showPhotoPlace && key != null ? dates.place(key) : null;
        boolean showPlace = p != null && p.length() > 0;
        place.setText(showPlace ? p : "");
        place.setVisibility(showPlace ? View.VISIBLE : View.GONE);
        box.setVisibility(showDate || showPlace ? View.VISIBLE : View.GONE);
    }

    /**
     * Position of the date boxes. One photo: bottom (or the chosen edge), opposite the clock.
     * Two photos: each in its photo's corner, on the chosen edge (auto = opposite the clock). If a
     * box would land on the clock, it joins the clock column: below it (bottom) or above it (top),
     * and the clock moves a little to make room.
     */
    private void layoutInfos(boolean dual) {
        boolean wTop = cfg.widgetPos.startsWith("t");
        boolean wLeft = cfg.widgetPos.endsWith("l");
        boolean edgeTop;
        if ("top".equals(cfg.photoInfoPos)) {
            edgeTop = true;
        } else if ("bottom".equals(cfg.photoInfoPos)) {
            edgeTop = false;
        } else {
            edgeTop = dual && !wTop;
        }
        if (dual) {
            placeInfo(photoInfo, edgeTop, true, wTop, wLeft);
            placeInfo(photoInfo2, edgeTop, false, wTop, wLeft);
        } else {
            placeInfo(photoInfo, edgeTop, !wLeft, wTop, wLeft);
            photoInfo2.setVisibility(View.GONE);
        }
    }

    private void placeInfo(LinearLayout box, boolean top, boolean left, boolean wTop, boolean wLeft) {
        int m = Math.round(16 * getResources().getDisplayMetrics().density);
        int side = left ? Gravity.LEFT : Gravity.RIGHT;
        box.setGravity(side);
        ViewGroup parent = (ViewGroup) box.getParent();
        LinearLayout clock = (LinearLayout) clockBox;
        if (top == wTop && left == wLeft && clock.getVisibility() == View.VISIBLE) {
            // same corner as the clock: into the clock column
            if (parent != clock) {
                parent.removeView(box);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.gravity = side;
                if (top) {
                    lp.bottomMargin = m / 2;
                    clock.addView(box, 0, lp);
                } else {
                    lp.topMargin = m / 2;
                    clock.addView(box, lp);
                }
            } else {
                // already there; move only if the edge changed (top = first, bottom = last)
                int idx = clock.indexOfChild(box);
                int want = top ? 0 : clock.getChildCount() - 1;
                if (idx != want) {
                    ViewGroup.LayoutParams lp = box.getLayoutParams();
                    clock.removeView(box);
                    clock.addView(box, top ? 0 : clock.getChildCount(), lp);
                }
            }
            return;
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = (top ? Gravity.TOP : Gravity.BOTTOM) | side;
        lp.setMargins(m, m, m, m);
        if (parent != root) {
            parent.removeView(box);
            ((FrameLayout) root).addView(box, lp);
        } else {
            box.setLayoutParams(lp);
        }
    }

    /** Position (corner) and size of the clock + weather widget, from settings. */
    private void applyWidgetLayout() {
        boolean top = cfg.widgetPos.startsWith("t");
        boolean left = cfg.widgetPos.endsWith("l");
        int h = left ? Gravity.LEFT : Gravity.RIGHT;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) clockBox.getLayoutParams();
        lp.gravity = (top ? Gravity.TOP : Gravity.BOTTOM) | h;
        clockBox.setLayoutParams(lp);
        ((LinearLayout) clockBox).setGravity(h);
        ((LinearLayout) weatherBox).setGravity(h);

        layoutInfos(shownFile2 != null);

        float s = cfg.widgetScale;
        photoDate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20 * cfg.photoDateScale);
        photoPlace.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17 * cfg.photoDateScale);
        photoDate2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20 * cfg.photoDateScale);
        photoPlace2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17 * cfg.photoDateScale);
        clockTime.setTextSize(TypedValue.COMPLEX_UNIT_SP, 56 * s);
        clockDate.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22 * s);
        wxPlace.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15 * s);
        wxTemp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30 * s);
        wxRange.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16 * s);
        wxTomLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16 * s);
        wxTom.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16 * s);
        setSizeDp(wxIcon, 40 * s);
        setSizeDp(wxIconTom, 24 * s);
    }

    private void setSizeDp(View v, float dp) {
        int px = Math.round(dp * getResources().getDisplayMetrics().density);
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        lp.width = px;
        lp.height = px;
        v.setLayoutParams(lp);
    }

    /** Date in the app language, e.g. "Saturday, 19 December". */
    private void updateDate() {
        String d = new SimpleDateFormat("EEEE, d MMMM", Lang.locale(this)).format(new Date());
        if (d.length() > 0) {
            d = d.substring(0, 1).toUpperCase(Lang.locale(this)) + d.substring(1);
        }
        clockDate.setText(d);
    }

    // ---------- weather ----------

    /** Network reconnect (e.g. after the screen turns on): weather and sources resume right away. */
    private final BroadcastReceiver netReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(android.content.Context context, Intent intent) {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            NetworkInfo ni = cm.getActiveNetworkInfo();
            if (ni == null || !ni.isConnected()) {
                return;
            }
            boolean weatherStale = weatherOkAt == 0 || SystemClock.elapsedRealtime() - weatherOkAt > WEATHER_MS;
            if (cfg.showWeather && weatherStale && !weatherInFlight) {
                FileLog.i("Network connected: updating the weather");
                scheduleWeather(3000);
            }
            if (cfg.hasRemote() && anyShareDown()) {
                FileLog.i("Network connected: retrying the sources");
                downUntil.clear();
                scheduleRefresh(3000);
            }
        }
    };

    private void scheduleWeather(long delayMs) {
        ui.removeCallbacks(weatherUpdate);
        nextWeatherAt = SystemClock.elapsedRealtime() + delayMs;
        ui.postDelayed(weatherUpdate, delayMs);
    }

    /** After a failure: 1, 2, 4, 8, 16 minutes, then every 30. */
    private void weatherFailed(String why) {
        weatherInFlight = false;
        weatherFailures++;
        long delay = Math.min(WEATHER_MS, 60 * 1000L << Math.min(weatherFailures - 1, 5));
        FileLog.i("Weather: " + why + ", retrying in " + (delay / 60000) + " min");
        scheduleWeather(delay);
    }

    private final Runnable weatherUpdate = new Runnable() {
        @Override
        public void run() {
            if (!cfg.showWeather || weatherInFlight) {
                return;
            }
            weatherInFlight = true;
            final String city = cfg.weatherCity;
            if (city.length() > 0) {
                fetchWeather(Double.NaN, Double.NaN, city);
            } else {
                LocationHelper.request(MainActivity.this, new LocationHelper.Callback() {
                    @Override
                    public void onLocation(Location loc) {
                        if (loc == null) {
                            weatherFailed("no location (set a city in settings)");
                            return;
                        }
                        fetchWeather(loc.getLatitude(), loc.getLongitude(), null);
                    }
                });
            }
        }
    };

    private void fetchWeather(final double lat, final double lon, final String city) {
        weatherExec.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    double la = lat;
                    double lo = lon;
                    if (city != null) {
                        double[] c = WeatherClient.geocode(getApplicationContext(), city);
                        la = c[0];
                        lo = c[1];
                    }
                    final WeatherData d = WeatherClient.fetch(la, lo);
                    d.place = city != null ? WeatherClient.cityName(getApplicationContext(), city)
                            : WeatherClient.placeName(getApplicationContext(), la, lo);
                    d.save(getApplicationContext());
                    FileLog.i("Weather updated: " + d.currentTemperature(false) + " code " + d.codeNow);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            weatherInFlight = false;
                            weatherFailures = 0;
                            weatherOkAt = SystemClock.elapsedRealtime();
                            if (destroyed) {
                                return;
                            }
                            scheduleWeather(WEATHER_MS);
                            if (cfg.showWeather) {
                                showWeather(d);
                            }
                        }
                    });
                } catch (final Exception e) {
                    FileLog.e("Weather update failed", e);
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (!destroyed) {
                                weatherFailed("error " + e.getClass().getSimpleName());
                            }
                        }
                    });
                }
            }
        });
    }

    private void showWeather(WeatherData d) {
        if (d == null || System.currentTimeMillis() - d.fetchedAt > WEATHER_MAX_AGE_MS) {
            weatherBox.setVisibility(View.GONE);
            return;
        }
        boolean place = cfg.showPlace && d.place != null && d.place.length() > 0;
        wxPlace.setText(place ? d.place : "");
        wxPlace.setVisibility(place ? View.VISIBLE : View.GONE);
        wxIcon.setImageResource(WeatherClient.icon(d.codeNow, d.isDay));
        boolean fahrenheit = cfg.weatherFahrenheit;
        wxTemp.setText(d.currentTemperature(fahrenheit));
        wxRange.setText(WeatherData.range(d.maxToday, d.minToday, fahrenheit));
        wxIconTom.setImageResource(WeatherClient.icon(d.codeTomorrow, true));
        wxTom.setText(WeatherData.range(d.maxTomorrow, d.minTomorrow, fahrenheit));
        weatherBox.setVisibility(View.VISIBLE);
    }

    // ---------- night schedule ----------

    private final Runnable nightCheck = new Runnable() {
        @Override
        public void run() {
            updateDate();
            if (cfg.onThisDay && !PhotoDates.today().equals(memoryDay)) {
                refreshMemories();
            }
            updateDark();
            ui.postDelayed(this, 60 * 1000L);
        }
    };

    /** Dark = night schedule OR temperature above the limit (with hysteresis) OR network screen-off. */
    private void updateDark() {
        boolean manual = SystemClock.elapsedRealtime() < manualWakeUntil;
        if (!manual && manualWakeUntil != 0 && NightScheduler.isNight(cfg)) {
            manualWakeUntil = 0;
            FileLog.i("Manual wake-up over, back to night mode");
        }
        nightSched = NightScheduler.isNight(cfg) && !manual;
        boolean was = hot;
        hot = cfg.thermalEnabled && ThermalMonitor.over(this, cfg, hot ? ThermalMonitor.HYSTERESIS : 0f);
        if (hot != was) {
            FileLog.i((hot ? "Too hot, screen off: " : "Temperature OK: ") + ThermalMonitor.describe(this));
        }
        applyNight(nightSched || hot || remoteDark);
    }

    private void startManualWake() {
        manualWakeUntil = SystemClock.elapsedRealtime() + cfg.nightManualMin * 60 * 1000L;
        FileLog.i("Manual wake-up at night: " + cfg.nightManualMin + " min");
    }

    /** Tap on the black screen at night: show photos for a few minutes. */
    private void manualWake() {
        startManualWake();
        updateDark();
    }

    private void applyNight(boolean n) {
        if (n == night) {
            return;
        }
        night = n;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        if (n) {
            FileLog.i("Entering night mode");
            ui.removeCallbacks(tick);
            paused = false; // in the morning the slideshow starts normally
            nightOverlay.setVisibility(View.VISIBLE);
            closePhotoMenu();
            hideUndo();
            lp.screenBrightness = 0.01f;
            getWindow().setAttributes(lp);
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            if (nightSched) {
                NightScheduler.scheduleWake(this, cfg);
            }
            if (hot) {
                ThermalMonitor.scheduleCheck(this);
            }
        } else {
            FileLog.i("Day mode");
            nightOverlay.setVisibility(View.GONE);
            lp.screenBrightness = cfg.autoBrightness && lastBright >= 0 ? lastBright
                    : WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
            getWindow().setAttributes(lp);
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            NightScheduler.cancelWake(this);
            ThermalMonitor.cancelCheck(this);
            ui.removeCallbacks(tick);
            ui.post(tick);
        }
    }
}
