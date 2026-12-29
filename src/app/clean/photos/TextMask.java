package app.clean.photos;

import android.graphics.Bitmap;

/** "Letters only" frames: finds the caption's letters inside a frame of a bitmap (see MaskMath). */
final class TextMask {
    /** drawn stretched over the frame: "use the whole frame" */
    static final Bitmap FULL;

    static {
        FULL = Bitmap.createBitmap(1, 1, Bitmap.Config.ALPHA_8);
        FULL.eraseColor(0xFF000000);
    }

    private TextMask() {}

    static float clamp01(float v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }

    /** ALPHA_8 mask of the frame's area at src's resolution, or FULL. */
    static Bitmap fit(Bitmap src, Stroke s) {
        int W = src.getWidth(), H = src.getHeight();
        int l = (int) Math.floor(clamp01(Math.min(s.p[0], s.p[2])) * W);
        int r = (int) Math.ceil(clamp01(Math.max(s.p[0], s.p[2])) * W);
        int t = (int) Math.floor(clamp01(Math.min(s.p[1], s.p[3])) * H);
        int b = (int) Math.ceil(clamp01(Math.max(s.p[1], s.p[3])) * H);
        int w = r - l, h = b - t;
        if (w < 8 || h < 8) return FULL;
        int k = MaskMath.window(w, h), d = MaskMath.dilation(W, H);
        int L0 = Math.max(0, l - k), T0 = Math.max(0, t - k), R0 = Math.min(W, r + k), B0 = Math.min(H, b + k);
        int ww = R0 - L0, hh = B0 - T0;
        int[] px = new int[ww * hh];
        src.getPixels(px, 0, ww, L0, T0, ww, hh);
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            px[i] = (77 * ((p >> 16) & 255) + 150 * ((p >> 8) & 255) + 29 * (p & 255)) >> 8;
        }
        int[] a = MaskMath.letters(px, ww, hh, l - L0, t - T0, w, h, k, d);
        if (a == null) return FULL;
        if (s.inner != null) {
            // a detector frame: the letters must match the text the detector saw, else use its box
            double[] g = MaskMath.agreement(a, w, h, (int) (s.inner[0] * W) - l, (int) (s.inner[1] * H) - t,
                    (int) Math.ceil(s.inner[2] * W) - l, (int) Math.ceil(s.inner[3] * H) - t);
            if (!MaskMath.agrees(g)) return FULL;
        }
        for (int i = 0; i < a.length; i++) a[i] = (a[i] << 24) | 0xFFFFFF;
        Bitmap argb = Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888);
        Bitmap out = argb.extractAlpha();
        argb.recycle();
        return out;
    }
}
