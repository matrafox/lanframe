package app.lanframe;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;

/** Tablet location: the last known one if recent, otherwise a new request (network/GPS) with a timeout. */
public final class LocationHelper {
    public interface Callback {
        /** Receives null if there is no location at all. Called on the UI thread. */
        void onLocation(Location loc);
    }

    private static final long FRESH_MS = 6 * 60 * 60 * 1000L;
    private static final long TIMEOUT_MS = 60 * 1000L;

    private LocationHelper() {
    }

    public static boolean hasPermission(Context c) {
        return c.checkCallingOrSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static void request(final Context ctx, final Callback cb) {
        if (!hasPermission(ctx)) {
            cb.onLocation(stored(ctx));
            return;
        }
        final LocationManager lm = (LocationManager) ctx.getSystemService(Context.LOCATION_SERVICE);
        Location best = null;
        for (String p : lm.getProviders(true)) {
            try {
                Location l = lm.getLastKnownLocation(p);
                if (l != null && (best == null || l.getTime() > best.getTime())) {
                    best = l;
                }
            } catch (SecurityException ignored) {
            }
        }
        if (best != null && System.currentTimeMillis() - best.getTime() < FRESH_MS) {
            store(ctx, best);
            cb.onLocation(best);
            return;
        }

        final Location fallback = best != null ? best : stored(ctx);
        final Handler h = new Handler(Looper.getMainLooper());
        final boolean[] done = {false};
        final LocationListener[] holder = new LocationListener[1];

        final Runnable timeout = new Runnable() {
            @Override
            public void run() {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                try {
                    lm.removeUpdates(holder[0]);
                } catch (SecurityException ignored) {
                }
                FileLog.i("Location: timeout, using the last known one");
                cb.onLocation(fallback);
            }
        };

        holder[0] = new LocationListener() {
            @Override
            public void onLocationChanged(Location l) {
                if (done[0]) {
                    return;
                }
                done[0] = true;
                h.removeCallbacks(timeout);
                try {
                    lm.removeUpdates(this);
                } catch (SecurityException ignored) {
                }
                FileLog.i("New location from " + l.getProvider());
                store(ctx, l);
                cb.onLocation(l);
            }

            @Override
            public void onStatusChanged(String provider, int status, Bundle extras) {
            }

            @Override
            public void onProviderEnabled(String provider) {
            }

            @Override
            public void onProviderDisabled(String provider) {
            }
        };

        boolean any = false;
        for (String p : new String[]{LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER}) {
            try {
                if (lm.isProviderEnabled(p)) {
                    lm.requestLocationUpdates(p, 0, 0, holder[0], Looper.getMainLooper());
                    any = true;
                }
            } catch (Exception e) {
                FileLog.e("Location provider unavailable: " + p, e);
            }
        }
        if (!any) {
            done[0] = true;
            FileLog.i("Location is disabled in the system");
            cb.onLocation(fallback);
            return;
        }
        h.postDelayed(timeout, TIMEOUT_MS);
    }

    private static void store(Context c, Location l) {
        PreferenceManager.getDefaultSharedPreferences(c).edit()
                .putString("loc_lat", String.valueOf(l.getLatitude()))
                .putString("loc_lon", String.valueOf(l.getLongitude()))
                .commit();
    }

    private static Location stored(Context c) {
        SharedPreferences p = PreferenceManager.getDefaultSharedPreferences(c);
        String lat = p.getString("loc_lat", null);
        String lon = p.getString("loc_lon", null);
        if (lat == null || lon == null) {
            return null;
        }
        Location l = new Location("stored");
        l.setLatitude(Double.parseDouble(lat));
        l.setLongitude(Double.parseDouble(lon));
        return l;
    }
}
