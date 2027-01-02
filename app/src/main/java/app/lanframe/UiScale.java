package app.lanframe;

import android.content.Context;
import android.content.res.Configuration;
import android.preference.PreferenceManager;
import android.view.ContextThemeWrapper;

/**
 * Size of the settings screens (text, icons, rows): setting "ui_scale". Works by giving those screens
 * a higher screen density than the real one, so everything grows together. The frame itself is not
 * affected, it has its own size settings.
 */
public final class UiScale {
    public static final String PREF_KEY = "ui_scale";
    private static final String DEFAULT = "1.25";

    private UiScale() {
    }

    /** Call from attachBaseContext(), before the resources are used for the first time. */
    public static void apply(ContextThemeWrapper screen, Context base) {
        float s = 1f;
        try {
            s = Float.parseFloat(PreferenceManager.getDefaultSharedPreferences(base).getString(PREF_KEY, DEFAULT));
        } catch (Exception ignored) {
        }
        if (s == 1f || s < 0.5f || s > 3f) {
            return;
        }
        Configuration o = new Configuration();
        o.fontScale = base.getResources().getConfiguration().fontScale;
        o.densityDpi = Math.round(base.getResources().getDisplayMetrics().densityDpi * s);
        screen.applyOverrideConfiguration(o);
    }

    /** Context for a dialog shown over the frame, at the same size as the settings. */
    public static Context dialogContext(Context c) {
        ContextThemeWrapper w = new ContextThemeWrapper(c, R.style.FrameTheme);
        apply(w, c);
        return w;
    }
}
