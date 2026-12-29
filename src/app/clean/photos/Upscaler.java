package app.clean.photos;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Bitmap;

import java.io.FileInputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.util.Collections;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

/**
 * Real-ESRGAN general x4v3 (SRVGGNetCompact, 5 MB) on the phone's CPU, in tiles with an overlap
 * so memory stays small and there are no seams. x2 = the x4 result averaged 2x2, per tile.
 */
final class Upscaler {
    /** the result may not be larger than this (memory and time) */
    static final long MAX_OUT = 24_000_000L;
    private static final int TILE = 128, PAD = 12;
    private static Upscaler instance;

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String input;

    static synchronized Upscaler get(Context c) throws Exception {
        if (instance == null) instance = new Upscaler(c.getApplicationContext());
        return instance;
    }

    /** Can a w x h photo be upscaled by this factor? */
    static boolean fits(int w, int h, int scale) {
        return (long) w * h * scale * scale <= MAX_OUT;
    }

    private Upscaler(Context c) throws Exception {
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions so = new OrtSession.SessionOptions();
        so.setIntraOpNumThreads(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors())));
        so.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
        try (AssetFileDescriptor fd = c.getAssets().openFd("sr.onnx");
             FileInputStream in = new FileInputStream(fd.getFileDescriptor())) {
            ByteBuffer buf = in.getChannel().map(FileChannel.MapMode.READ_ONLY, fd.getStartOffset(), fd.getLength());
            session = env.createSession(buf, so);
        }
        input = session.getInputNames().iterator().next();
    }

    synchronized Bitmap upscale(Bitmap src, int scale, Inpainter.Progress p) throws OrtException {
        int W = src.getWidth(), H = src.getHeight();
        if (!fits(W, H, scale)) throw new IllegalArgumentException("фото уже большое для ×" + scale);
        Bitmap out = Bitmap.createBitmap(W * scale, H * scale, Bitmap.Config.ARGB_8888);
        int nx = (W + TILE - 1) / TILE, ny = (H + TILE - 1) / TILE, total = nx * ny, done = 0;
        for (int ty = 0; ty < ny; ty++) {
            for (int tx = 0; tx < nx; tx++) {
                if (p != null) p.on(++done, total);
                int x0 = tx * TILE, y0 = ty * TILE, x1 = Math.min(W, x0 + TILE), y1 = Math.min(H, y0 + TILE);
                int px0 = Math.max(0, x0 - PAD), py0 = Math.max(0, y0 - PAD);
                int px1 = Math.min(W, x1 + PAD), py1 = Math.min(H, y1 + PAD);
                int tw = px1 - px0, th = py1 - py0, n = tw * th;
                int[] px = new int[n];
                src.getPixels(px, 0, tw, px0, py0, tw, th);
                float[] in = new float[3 * n];
                for (int i = 0; i < n; i++) {
                    int c = px[i];
                    in[i] = ((c >> 16) & 255) / 255f;
                    in[i + n] = ((c >> 8) & 255) / 255f;
                    in[i + 2 * n] = (c & 255) / 255f;
                }
                int ow = tw * 4, oh = th * 4, on = ow * oh;
                float[] o = new float[3 * on];
                try (OnnxTensor t = OnnxTensor.createTensor(env, FloatBuffer.wrap(in), new long[]{1, 3, th, tw});
                     OrtSession.Result r = session.run(Collections.singletonMap(input, t))) {
                    ((OnnxTensor) r.get(0)).getFloatBuffer().get(o);
                }
                // the tile's own part (without the overlap), at the wanted scale
                int cx = (x0 - px0) * 4, cy = (y0 - py0) * 4, cw = (x1 - x0) * 4, ch = (y1 - y0) * 4;
                int f = 4 / scale, rw = cw / f, rh = ch / f;
                int[] res = new int[rw * rh];
                for (int y = 0; y < rh; y++) {
                    for (int x = 0; x < rw; x++) {
                        float rr = 0, gg = 0, bb = 0;
                        for (int dy = 0; dy < f; dy++) {
                            int row = (cy + y * f + dy) * ow + cx + x * f;
                            for (int dx = 0; dx < f; dx++) {
                                int i = row + dx;
                                rr += o[i];
                                gg += o[i + on];
                                bb += o[i + 2 * on];
                            }
                        }
                        float k = 255f / (f * f);
                        res[y * rw + x] = 0xFF000000 | (clamp(rr * k) << 16) | (clamp(gg * k) << 8) | clamp(bb * k);
                    }
                }
                out.setPixels(res, 0, rw, x0 * scale, y0 * scale, rw, rh);
            }
        }
        return out;
    }

    private static int clamp(float v) {
        return v <= 0 ? 0 : v >= 255 ? 255 : Math.round(v);
    }
}
