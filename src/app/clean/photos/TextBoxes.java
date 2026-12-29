package app.clean.photos;

import java.util.ArrayList;
import java.util.List;

/**
 * Post-processing of the PaddleOCR (DB) text detector, plain Java so it can be tested on a PC:
 * probability map -> text boxes, grown like DB's "unclip" and merged along a line.
 */
final class TextBoxes {
    static final float BIN = 0.3f, BOX = 0.6f, UNCLIP = 1.5f;

    private TextBoxes() {}

    /** Boxes {x0, y0, x1, y1} in map pixels (x1, y1 exclusive). */
    static List<float[]> find(float[] prob, int w, int h) {
        int n = w * h;
        boolean[] seen = new boolean[n];
        int[] stack = new int[n];
        List<float[]> out = new ArrayList<>();
        for (int start = 0; start < n; start++) {
            if (seen[start] || prob[start] <= BIN) continue;
            int sp = 0, x0 = w, y0 = h, x1 = -1, y1 = -1, cnt = 0;
            double sum = 0;
            stack[sp++] = start;
            seen[start] = true;
            while (sp > 0) {
                int i = stack[--sp], x = i % w, y = i / w;
                cnt++;
                sum += prob[i];
                if (x < x0) x0 = x;
                if (x > x1) x1 = x;
                if (y < y0) y0 = y;
                if (y > y1) y1 = y;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        int j = yy * w + xx;
                        if (!seen[j] && prob[j] > BIN) { seen[j] = true; stack[sp++] = j; }
                    }
                }
            }
            int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
            if (cnt < 10 || Math.min(bw, bh) < 3 || sum / cnt < BOX) continue;
            float d = bw * bh * UNCLIP / (2f * (bw + bh));
            out.add(new float[]{x0 - d, y0 - d, x1 + 1 + d, y1 + 1 + d});
        }
        // pieces of one line (a word split in two, a symbol next to a word) become one box
        boolean merged = true;
        while (merged) {
            merged = false;
            for (int i = 0; i < out.size() && !merged; i++) {
                for (int j = i + 1; j < out.size(); j++) {
                    float[] a = out.get(i), b = out.get(j);
                    float ha = a[3] - a[1], hb = b[3] - b[1];
                    float overlap = Math.min(a[3], b[3]) - Math.max(a[1], b[1]);
                    float gap = Math.max(a[0], b[0]) - Math.min(a[2], b[2]);
                    if (overlap >= 0.5f * Math.min(ha, hb) && Math.max(ha, hb) <= 2.2f * Math.min(ha, hb)
                            && gap <= 0.8f * Math.max(ha, hb)) {
                        a[0] = Math.min(a[0], b[0]);
                        a[1] = Math.min(a[1], b[1]);
                        a[2] = Math.max(a[2], b[2]);
                        a[3] = Math.max(a[3], b[3]);
                        out.remove(j);
                        merged = true;
                        break;
                    }
                }
            }
        }
        return out;
    }

    /**
     * A box (map pixels) to a "letters only" frame in normalised coordinates: {frame l, t, r, b,
     * inner l, t, r, b}. The frame leaves room around the text (a symbol like the copyright sign
     * often is not in the detector's box); the inner box is the fallback when no letters are found.
     */
    static float[] frame(float[] b, int w, int h) {
        float bh = b[3] - b[1];
        float px = 1.8f * bh, py = 0.6f * bh, ix = 0.15f * bh, iy = 0.15f * bh;
        return new float[]{
                clamp01((b[0] - px) / w), clamp01((b[1] - py) / h), clamp01((b[2] + px) / w), clamp01((b[3] + py) / h),
                clamp01((b[0] - ix) / w), clamp01((b[1] - iy) / h), clamp01((b[2] + ix) / w), clamp01((b[3] + iy) / h)};
    }

    private static float clamp01(float v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }
}
