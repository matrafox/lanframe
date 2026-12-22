package app.lanframe;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import java.io.File;

/** Decodes a photo at screen size, rotated per EXIF. Memory-friendly. */
public final class BitmapLoader {
    private BitmapLoader() {
    }

    /** synchronized: precache and display never decode at the same time (small heap on old tablets). */
    public static synchronized Bitmap load(File f, int screenW, int screenH, boolean fill) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            FileLog.i("Cannot decode: " + f.getName());
            return null;
        }

        int rotation = readRotation(f);
        boolean swap = rotation == 90 || rotation == 270;
        int srcW = swap ? bounds.outHeight : bounds.outWidth;
        int srcH = swap ? bounds.outWidth : bounds.outHeight;

        // how much the photo can be subsampled without going below what the screen needs
        float ratioW = srcW / (float) screenW;
        float ratioH = srcH / (float) screenH;
        float inv = fill ? Math.min(ratioW, ratioH) : Math.max(ratioW, ratioH);
        int sample = 1;
        while (sample * 2 <= inv) {
            sample *= 2;
        }

        Bitmap src = decode(f, sample, Bitmap.Config.ARGB_8888);
        if (src == null) {
            src = decode(f, sample * 2, Bitmap.Config.RGB_565);
        }
        if (src == null) {
            return null;
        }

        int dw = swap ? src.getHeight() : src.getWidth();
        int dh = swap ? src.getWidth() : src.getHeight();
        float sx = screenW / (float) dw;
        float sy = screenH / (float) dh;
        float scale = fill ? Math.max(sx, sy) : Math.min(sx, sy);

        // downscale in filtered halving steps: cleaner than one big step (no jaggies)
        try {
            while (scale < 0.5f) {
                Bitmap half = Bitmap.createScaledBitmap(src, Math.max(1, src.getWidth() / 2),
                        Math.max(1, src.getHeight() / 2), true);
                if (half != src) {
                    src.recycle();
                }
                src = half;
                scale *= 2f;
            }
        } catch (OutOfMemoryError e) {
            FileLog.e("OOM while downscaling in steps: " + f.getName(), e);
        }

        Matrix m = new Matrix();
        boolean transform = false;
        if (rotation != 0) {
            m.postRotate(rotation);
            transform = true;
        }
        if (scale < 0.95f) {
            m.postScale(scale, scale);
            transform = true;
        }
        if (!transform) {
            return src;
        }
        try {
            Bitmap out = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (out != src) {
                src.recycle();
            }
            return out;
        } catch (OutOfMemoryError e) {
            FileLog.e("OOM while scaling: " + f.getName(), e);
            return src;
        }
    }

    private static Bitmap decode(File f, int sample, Bitmap.Config config) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = config;
        o.inPreferQualityOverSpeed = true;
        o.inDither = false;
        try {
            return BitmapFactory.decodeFile(f.getPath(), o);
        } catch (OutOfMemoryError e) {
            FileLog.e("OOM while decoding (sample " + sample + "): " + f.getName(), e);
            return null;
        }
    }

    private static int readRotation(File f) {
        try {
            ExifInterface exif = new ExifInterface(f.getPath());
            int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            switch (o) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    return 90;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    return 180;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    return 270;
                default:
                    return 0;
            }
        } catch (Exception e) {
            return 0;
        }
    }
}
