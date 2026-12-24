package app.lanframe;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;

/**
 * Blurred, darkened copy of a photo, used instead of black bars. It is tiny (about 96 px) and is
 * stretched by the GPU when drawn, so it costs almost nothing on old tablets.
 */
public final class Blur {
    private static final int LONG_SIDE = 96;
    private static final int RADIUS = 5;

    private Blur() {
    }

    /** Background for an area of w x h px; null when there is not enough memory. */
    public static Bitmap of(Bitmap src, int w, int h) {
        try {
            float k = LONG_SIDE / (float) Math.max(w, h);
            int bw = Math.max(8, Math.round(w * k));
            int bh = Math.max(8, Math.round(h * k));
            // center crop of the photo, with the proportions of the area
            float s = Math.max(bw / (float) src.getWidth(), bh / (float) src.getHeight());
            int cw = Math.max(1, Math.min(src.getWidth(), Math.round(bw / s)));
            int ch = Math.max(1, Math.min(src.getHeight(), Math.round(bh / s)));
            int l = (src.getWidth() - cw) / 2;
            int t = (src.getHeight() - ch) / 2;
            Bitmap out = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            new Canvas(out).drawBitmap(src, new Rect(l, t, l + cw, t + ch), new Rect(0, 0, bw, bh),
                    new Paint(Paint.FILTER_BITMAP_FLAG));
            int[] px = new int[bw * bh];
            out.getPixels(px, 0, bw, 0, 0, bw, bh);
            process(px, bw, bh);
            out.setPixels(px, 0, bw, 0, 0, bw, bh);
            return out;
        } catch (OutOfMemoryError e) {
            return null;
        }
    }

    /** Three box blurs (close to a Gaussian), then darkened to half. */
    static void process(int[] px, int w, int h) {
        int[] tmp = new int[px.length];
        for (int i = 0; i < 3; i++) {
            boxPass(px, tmp, w, h);
            boxPass(tmp, px, h, w);
        }
        for (int i = 0; i < px.length; i++) {
            px[i] = 0xFF000000 | ((px[i] >> 1) & 0x7F7F7F);
        }
    }

    /** Blurs the rows and writes the result transposed; two passes = rows and columns. */
    private static void boxPass(int[] in, int[] out, int w, int h) {
        int n = 2 * RADIUS + 1;
        for (int y = 0; y < h; y++) {
            int r = 0;
            int g = 0;
            int b = 0;
            for (int i = -RADIUS; i <= RADIUS; i++) {
                int p = in[y * w + Math.max(0, Math.min(w - 1, i))];
                r += (p >> 16) & 0xFF;
                g += (p >> 8) & 0xFF;
                b += p & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                out[x * h + y] = 0xFF000000 | ((r + n / 2) / n << 16) | ((g + n / 2) / n << 8) | ((b + n / 2) / n);
                int add = in[y * w + Math.min(w - 1, x + RADIUS + 1)];
                int sub = in[y * w + Math.max(0, x - RADIUS)];
                r += ((add >> 16) & 0xFF) - ((sub >> 16) & 0xFF);
                g += ((add >> 8) & 0xFF) - ((sub >> 8) & 0xFF);
                b += (add & 0xFF) - (sub & 0xFF);
            }
        }
    }
}
