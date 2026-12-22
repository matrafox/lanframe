package app.lanframe;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.preference.PreferenceManager;

import java.util.Locale;

/**
 * App language: auto (system language), en or ro. Texts live in res/values (English)
 * and res/values-ro (Romanian). Applied to the application context and to every activity.
 */
public final class Lang {
    private static Context app;
    private static final Locale RO = new Locale("ro", "RO");

    private Lang() {
    }

    /** Called at app start. */
    public static void init(Context c) {
        app = c.getApplicationContext();
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(app);
        if (!p.contains("language")) {
            p.edit().putString("language", "auto").commit();
        }
        apply(app);
    }

    /** "ro" or "en", from the setting and the system language. */
    public static String code(Context c) {
        String l = PreferenceManager.getDefaultSharedPreferences(c).getString("language", "auto");
        if ("ro".equals(l) || "en".equals(l)) {
            return l;
        }
        return "ro".equals(systemLocale().getLanguage()) ? "ro" : "en";
    }

    public static Locale locale(Context c) {
        if ("ro".equals(code(c))) {
            return RO;
        }
        Locale sys = systemLocale();
        return "en".equals(sys.getLanguage()) ? sys : Locale.ENGLISH;
    }

    /** For classes without a context (date formatting). */
    public static Locale current() {
        return app == null ? Locale.getDefault() : locale(app);
    }

    /** The device (system) locale, independent of the app language. */
    @SuppressWarnings("deprecation")
    public static Locale systemLocale() {
        return Resources.getSystem().getConfiguration().locale;
    }

    @SuppressWarnings("deprecation")
    public static void apply(Context c) {
        Locale l = locale(c);
        Resources r = c.getResources();
        Configuration conf = new Configuration(r.getConfiguration());
        if (l.equals(conf.locale)) {
            return;
        }
        conf.setLocale(l);
        r.updateConfiguration(conf, r.getDisplayMetrics());
    }

    /** String resource; formatted only when there are arguments (a literal "%" would break formatting). */
    public static String s(int id, Object... args) {
        if (app == null) {
            return "";
        }
        return args.length == 0 ? app.getString(id) : app.getString(id, args);
    }

    /** Plural: "1 photo", "3 photos". */
    public static String q(int id, int n) {
        return app == null ? String.valueOf(n) : app.getResources().getQuantityString(id, n, n);
    }
}
