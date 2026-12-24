package app.lanframe;

import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import androidx.multidex.MultiDexApplication;

public class LanFrameApp extends MultiDexApplication {
    @Override
    public void onCreate() {
        super.onCreate();
        FileLog.init(this);
        FileLog.i("App start");
        Lang.init(this);
        HiddenPhotos.init(new java.io.File(getFilesDir(), "hidden"));
        Tls.init(this);
        ChargePlug.schedule(this);
        ControlServer.sync(this);
        PreferenceManager.getDefaultSharedPreferences(this).registerOnSharedPreferenceChangeListener(remotePrefs);
    }

    /** A field, not a local anonymous object: SharedPreferences keeps only weak references to listeners. */
    private final SharedPreferences.OnSharedPreferenceChangeListener remotePrefs =
            new SharedPreferences.OnSharedPreferenceChangeListener() {
                @Override
                public void onSharedPreferenceChanged(SharedPreferences p, String key) {
                    if (key != null && key.startsWith("remote_")) {
                        ControlServer.sync(LanFrameApp.this);
                    }
                }
            };

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        Lang.apply(this); // the system resets the locale on rotation / configuration changes
    }
}
