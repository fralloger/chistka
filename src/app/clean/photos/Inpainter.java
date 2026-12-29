package app.clean.photos;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;
import android.graphics.BlurMaskFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;

import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/**
 * LaMa (big-lama, ONNX, fixed 512x512) run on the phone's CPU.
 * The marked areas are cut out with some context around them, like IOPaint's "crop" strategy:
 * small marks are processed at full resolution, long ones (a caption across the photo) are
 * split into several square tiles, and only the marked pixels are pasted back with a soft edge.
 */
final class Inpainter {
    interface Progress {
        void on(int done, int total);
    }

    static final int S = 512;
    private static final int SS = S * S;
    private static Inpainter instance;

    private final OrtEnvironment env;
    private final OrtSession session;
    private String inImage = "image", inMask = "mask";

    static synchronized Inpainter get(Context c) throws Exception {
        if (instance == null) instance = new Inpainter(c.getApplicationContext());
        return instance;
    }

    private Inpainter(Context c) throws Exception {
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions so = new OrtSession.SessionOptions();
        so.setIntraOpNumThreads(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors())));
        so.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        // the model is stored uncompressed in the APK: map it instead of copying 200 MB
        try (AssetFileDescriptor fd = c.getAssets().openFd("lama.onnx");
             FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
            ByteBuffer buf = in.getChannel().map(FileChannel.MapMode.READ_ONLY, fd.getStartOffset(), fd.getLength());
            session = env.createSession(buf, so);
        }
        for (String n : session.getInputNames()) {
            if (n.toLowerCase().contains("mask")) inMask = n;
            else inImage = n;
        }
    }

    /** Paints over the marked areas of {@code full} in place. Returns false if nothing is marked. */
    boolean inpaint(Bitmap full, List<Stroke> strokes, Progress p) throws OrtException {
        int W = full.getWidth(), H = full.getHeight();
        // "letters only" frames: find the letters on the full-size photo before anything changes
        Map<Stroke, Bitmap> fits = new HashMap<>();
        for (Stroke s : strokes) if (s.type == Stroke.RECT && s.refine && s.n >= 4) fits.put(s, TextMask.fit(full, s));
        try {
            return inpaint(full, strokes, fits, p);
        } finally {
            for (Bitmap b : fits.values()) if (b != TextMask.FULL) b.recycle();
        }
    }

    private boolean inpaint(Bitmap full, List<Stroke> strokes, Map<Stroke, Bitmap> fits, Progress p) throws OrtException {
        int W = full.getWidth(), H = full.getHeight();
        List<Rect> boxes = boxes(strokes, W, H, fits);
        if (boxes.isEmpty()) return false;
        List<Rect[]> tiles = new ArrayList<>();
        for (Rect b : boxes) tiles.addAll(plan(b, W, H));
        // areas already filled count as known pixels for the next tiles, so neighbours continue
        // each other instead of meeting at a visible seam
        List<Rect> done = new ArrayList<>();
        for (int i = 0; i < tiles.size(); i++) {
            if (p != null) p.on(i + 1, tiles.size());
            Rect[] t = tiles.get(i);
            if (t[1].isEmpty()) continue;
            runTile(full, strokes, fits, t[0], t[1], done);
            done.add(t[1]);
        }
        return true;
    }

    static int margin(int W, int H) {
        return Math.max(64, Math.round(0.03f * Math.max(W, H)));
    }

    /** Bounding boxes of the marked areas (full-size pixels), merged when their contexts overlap. */
    static List<Rect> boxes(List<Stroke> strokes, int W, int H, Map<Stroke, Bitmap> fits) {
        float a = Math.min(1f, 1024f / Math.max(W, H));
        int aw = Math.max(1, Math.round(W * a)), ah = Math.max(1, Math.round(H * a));
        Bitmap bm = Bitmap.createBitmap(aw, ah, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        c.drawColor(Color.BLACK);
        c.scale(aw / (float) W, ah / (float) H);
        Stroke.drawAll(c, strokes, W, H, paint(Color.WHITE), paint(Color.BLACK), 0, fits);
        int[] px = new int[aw * ah];
        bm.getPixels(px, 0, aw, 0, 0, aw, ah);
        bm.recycle();

        boolean[] on = new boolean[px.length];
        for (int i = 0; i < px.length; i++) on[i] = (px[i] & 0xFF) > 0;
        boolean[] seen = new boolean[px.length];
        int[] stack = new int[px.length];
        float sx = aw / (float) W, sy = ah / (float) H;
        int pad = (int) Math.ceil(2 / Math.min(sx, sy)) + 2;
        List<Rect> out = new ArrayList<>();
        for (int start = 0; start < px.length; start++) {
            if (!on[start] || seen[start]) continue;
            int x0 = aw, y0 = ah, x1 = -1, y1 = -1, sp = 0;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp], x = i % aw, y = i / aw;
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
                if (x > 0 && on[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[sp++] = i - 1; }
                if (x < aw - 1 && on[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[sp++] = i + 1; }
                if (y > 0 && on[i - aw] && !seen[i - aw]) { seen[i - aw] = true; stack[sp++] = i - aw; }
                if (y < ah - 1 && on[i + aw] && !seen[i + aw]) { seen[i + aw] = true; stack[sp++] = i + aw; }
            }
            out.add(new Rect(
                    Math.max(0, (int) Math.floor(x0 / sx) - pad), Math.max(0, (int) Math.floor(y0 / sy) - pad),
                    Math.min(W, (int) Math.ceil((x1 + 1) / sx) + pad), Math.min(H, (int) Math.ceil((y1 + 1) / sy) + pad)));
        }
        // merge boxes whose surroundings overlap, so one tile sees both
        int m = margin(W, H);
        boolean merged = true;
        while (merged) {
            merged = false;
            for (int i = 0; i < out.size() && !merged; i++) {
                for (int j = i + 1; j < out.size(); j++) {
                    Rect A = out.get(i), B = out.get(j);
                    if (A.left - m < B.right + m && B.left - m < A.right + m
                            && A.top - m < B.bottom + m && B.top - m < A.bottom + m) {
                        A.union(B);
                        out.remove(j);
                        merged = true;
                        break;
                    }
                }
            }
        }
        return out;
    }

    /** Splits a box into tiles: {crop fed to the model, area to paste back}. */
    static List<Rect[]> plan(Rect b, int W, int H) {
        int m = margin(W, H);
        boolean horiz = b.width() >= b.height();
        int L = horiz ? b.width() : b.height(), sh = horiz ? b.height() : b.width();
        int dimL = horiz ? W : H, dimS = horiz ? H : W;
        int b0 = horiz ? b.left : b.top, b1 = horiz ? b.right : b.bottom;
        int s0 = horiz ? b.top : b.left, s1 = horiz ? b.bottom : b.right;

        int t = Math.max(S, sh + 2 * m);
        int n = 1;
        if (L + 2 * m > t) {
            n = (int) Math.ceil(L / (double) (t - 2 * m));
            if (n > 6) {          // keep very long captions to 6 tiles, at some cost in sharpness
                n = 6;
                t = (int) Math.ceil(L / 6.0) + 2 * m;
            }
        }
        if (L + 2 * m <= 1.5f * t) n = 1;     // a short word: one slightly scaled tile beats two
        if (n == 1) t = Math.max(t, L + 2 * m);
        int e = Math.max(6, Math.round(4f * t / S));   // paste a little beyond the box: soft edge

        int[] sr = range((s0 + s1) / 2, t, dimS);
        int qs = Math.max(sr[0], s0 - e), qe = Math.min(sr[1], s1 + e);
        List<Rect[]> out = new ArrayList<>();
        double c = L / (double) n;
        for (int i = 0; i < n; i++) {
            int cs = (int) Math.round(b0 + i * c), ce = (int) Math.round(b0 + (i + 1) * c);
            int[] lr = range((cs + ce) / 2, t, dimL);
            int ps = i == 0 ? Math.max(lr[0], b0 - e) : cs;
            int pe = i == n - 1 ? Math.min(lr[1], b1 + e) : ce;
            Rect crop = horiz ? new Rect(lr[0], sr[0], lr[1], sr[1]) : new Rect(sr[0], lr[0], sr[1], lr[1]);
            Rect paste = horiz ? new Rect(ps, qs, pe, qe) : new Rect(qs, ps, qe, pe);
            out.add(new Rect[]{crop, paste});
        }
        return out;
    }

    private static int[] range(int center, int len, int dim) {
        if (len >= dim) return new int[]{0, dim};
        int s = Math.max(0, Math.min(center - len / 2, dim - len));
        return new int[]{s, s + len};
    }

    private void runTile(Bitmap full, List<Stroke> strokes, Map<Stroke, Bitmap> fits, Rect crop, Rect paste,
                         List<Rect> done) throws OrtException {
        int W = full.getWidth(), H = full.getHeight();
        float kx = S / (float) crop.width(), ky = S / (float) crop.height();
        Paint filter = new Paint(Paint.FILTER_BITMAP_FLAG);

        Bitmap in = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
        new Canvas(in).drawBitmap(full, crop, new Rect(0, 0, S, S), filter);
        Bitmap mk = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
        Canvas cm = new Canvas(mk);
        cm.drawColor(Color.BLACK);
        cm.scale(kx, ky);
        cm.translate(-crop.left, -crop.top);
        Stroke.drawAll(cm, strokes, W, H, paint(Color.WHITE), paint(Color.BLACK), 0, fits);
        Paint known = paint(Color.BLACK);
        known.setStyle(Paint.Style.FILL);
        for (Rect d : done) cm.drawRect(d, known);

        int[] ip = new int[SS], mp = new int[SS];
        in.getPixels(ip, 0, S, 0, 0, S, S);
        mk.getPixels(mp, 0, S, 0, 0, S, S);
        in.recycle();
        mk.recycle();
        boolean[] m = new boolean[SS];
        for (int i = 0; i < SS; i++) m[i] = (mp[i] & 0xFF) > 8;
        m = dilate(m, 2);

        float[] img = new float[3 * SS], msk = new float[SS];
        for (int i = 0; i < SS; i++) {
            int p = ip[i];
            if (m[i]) {
                msk[i] = 1f;
            } else {
                img[i] = ((p >> 16) & 255) / 255f;
                img[i + SS] = ((p >> 8) & 255) / 255f;
                img[i + 2 * SS] = (p & 255) / 255f;
            }
        }
        float[] o = new float[3 * SS];
        Map<String, OnnxTensor> inputs = new HashMap<>();
        try (OnnxTensor ti = OnnxTensor.createTensor(env, FloatBuffer.wrap(img), new long[]{1, 3, S, S});
             OnnxTensor tm = OnnxTensor.createTensor(env, FloatBuffer.wrap(msk), new long[]{1, 1, S, S})) {
            inputs.put(inImage, ti);
            inputs.put(inMask, tm);
            try (OrtSession.Result r = session.run(inputs)) {
                ((OnnxTensor) r.get(0)).getFloatBuffer().get(o);
            }
        }
        float max = 0;
        for (float v : o) if (v > max) max = v;
        float k = max <= 1.5f ? 255f : 1f;    // this export returns 0..255; be safe with 0..1
        for (int i = 0; i < SS; i++) {
            int r = clamp(o[i] * k), g = clamp(o[i + SS] * k), bl = clamp(o[i + 2 * SS] * k);
            ip[i] = 0xFF000000 | (r << 16) | (g << 8) | bl;
        }
        Bitmap res = Bitmap.createBitmap(ip, S, S, Bitmap.Config.ARGB_8888);

        // scale the result back and keep it only where the user painted (feathered)
        int pw = paste.width(), ph = paste.height();
        Bitmap patch = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
        Canvas cp = new Canvas(patch);
        cp.translate(crop.left - paste.left, crop.top - paste.top);
        cp.scale(1 / kx, 1 / ky);
        cp.drawBitmap(res, 0, 0, filter);
        res.recycle();

        float blur = Math.max(1.5f, 1f / Math.min(kx, ky));
        Bitmap pm = Bitmap.createBitmap(pw, ph, Bitmap.Config.ALPHA_8);
        Canvas cpm = new Canvas(pm);
        cpm.translate(-paste.left, -paste.top);
        Paint on = paint(Color.WHITE), off = paint(Color.WHITE);
        on.setMaskFilter(new BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL));
        off.setMaskFilter(new BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL));
        off.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        Stroke.drawAll(cpm, strokes, W, H, on, off, blur, fits);

        Paint dstIn = new Paint();
        dstIn.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        new Canvas(patch).drawBitmap(pm, 0, 0, dstIn);
        pm.recycle();
        new Canvas(full).drawBitmap(patch, paste.left, paste.top, null);
        patch.recycle();
    }

    private static boolean[] dilate(boolean[] m, int r) {
        boolean[] h = new boolean[SS], v = new boolean[SS];
        for (int y = 0; y < S; y++) {
            int row = y * S;
            for (int x = 0; x < S; x++) {
                if (!m[row + x]) continue;
                for (int d = Math.max(0, x - r); d <= Math.min(S - 1, x + r); d++) h[row + d] = true;
            }
        }
        for (int x = 0; x < S; x++) {
            for (int y = 0; y < S; y++) {
                if (!h[y * S + x]) continue;
                for (int d = Math.max(0, y - r); d <= Math.min(S - 1, y + r); d++) v[d * S + x] = true;
            }
        }
        return v;
    }

    private static int clamp(float v) {
        return v <= 0 ? 0 : v >= 255 ? 255 : Math.round(v);
    }

    static Paint paint(int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        return p;
    }
}
