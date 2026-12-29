package app.clean.photos;

/**
 * Plain-Java image math (no Android classes, so it can be tested on a desktop JVM).
 * Finds the letters of a caption/watermark inside a frame with morphological top-hats:
 * thin bright strokes stand out in (image - opening), thin dark ones in (closing - image).
 */
final class MaskMath {
    private MaskMath() {}

    /** Square (2r+1) min or max filter, edges replicated; van Herk/Gil-Werman, O(1) per pixel. */
    static int[] filter(int[] src, int w, int h, int r, boolean max) {
        if (r <= 0) return src.clone();
        int[] tmp = new int[w * h], out = new int[w * h];
        int len = Math.max(w, h) + 2 * r;
        int[] g = new int[len], hh = new int[len];
        for (int y = 0; y < h; y++) pass(src, tmp, y * w, 1, w, r, max, g, hh);
        for (int x = 0; x < w; x++) pass(tmp, out, x, w, h, r, max, g, hh);
        return out;
    }

    private static void pass(int[] src, int[] dst, int off, int stride, int n, int r, boolean max, int[] g, int[] h) {
        int k = 2 * r + 1, m = n + 2 * r;
        for (int p = 0; p < m; p++) {
            int v = src[off + clamp(p - r, 0, n - 1) * stride];
            g[p] = p % k == 0 ? v : max ? Math.max(g[p - 1], v) : Math.min(g[p - 1], v);
        }
        for (int p = m - 1; p >= 0; p--) {
            int v = src[off + clamp(p - r, 0, n - 1) * stride];
            h[p] = (p == m - 1 || (p + 1) % k == 0) ? v : max ? Math.max(h[p + 1], v) : Math.min(h[p + 1], v);
        }
        for (int i = 0; i < n; i++) {
            int a = h[i], b = g[i + k - 1];
            dst[off + i * stride] = max ? Math.max(a, b) : Math.min(a, b);
        }
    }

    /** Otsu over values 0..255: {threshold, between-class variance}. */
    static double[] otsu(int[] v) {
        int[] hist = new int[256];
        for (int x : v) hist[x < 0 ? 0 : x > 255 ? 255 : x]++;
        double n = v.length, sum = 0;
        for (int i = 0; i < 256; i++) sum += i * (double) hist[i];
        double sumB = 0, wB = 0, best = -1;
        int th = 0;
        for (int t = 0; t < 256; t++) {
            wB += hist[t];
            if (wB == 0) continue;
            double wF = n - wB;
            if (wF == 0) break;
            sumB += t * (double) hist[t];
            double mB = sumB / wB, mF = (sum - sumB) / wF;
            double between = wB * wF * (mB - mF) * (mB - mF);
            if (between > best) { best = between; th = t; }
        }
        return new double[]{th, Math.max(0, best) / (n * n)};
    }

    /**
     * lum: luminance (0..255) of a region ww x hh; the frame is at (rl, rt), size w x h, inside it.
     * k: window (wider than a letter stroke), d: dilation radius.
     * The local background is close(open(lum)): it drops thin bright AND thin dark strokes, so
     * letters, their shadow or outline differ from it while the gaps between letters do not.
     * Returns the alpha (0..255) of the found letters for the frame, or null when nothing
     * letter-like was found (the caller then uses the whole frame).
     */
    static int[] letters(int[] lum, int ww, int hh, int rl, int rt, int w, int h, int k, int d) {
        int r = k / 2;
        int[] open = filter(filter(lum, ww, hh, r, false), ww, hh, r, true);
        int[] bg = filter(filter(open, ww, hh, r, true), ww, hh, r, false);
        int n = w * h;
        int[] sdev = new int[n], dev = new int[n];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int i = (y + rt) * ww + x + rl, j = y * w + x;
                sdev[j] = lum[i] - bg[i];
                dev[j] = Math.abs(sdev[j]);
            }
        }
        double[] o = otsu(dev);
        if (Math.sqrt(o[1]) < 3) return null;                  // nothing stands out
        int th = Math.max((int) o[0], 10), weak = Math.max(5, th / 3);

        // The frame's outer ring is padding: it tells how much the background itself sticks out.
        // The caption is the sign (brighter or darker than the background) that exceeds that rate.
        int ring = Math.max(2, Math.round(0.06f * Math.min(w, h)));
        int ringN = 0, ringPos = 0, ringNeg = 0, inN = 0, inPos = 0, inNeg = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int v = sdev[y * w + x];
                boolean onRing = x < ring || x >= w - ring || y < ring || y >= h - ring;
                if (onRing) { ringN++; if (v > th) ringPos++; else if (v < -th) ringNeg++; }
                else { inN++; if (v > th) inPos++; else if (v < -th) inNeg++; }
            }
        }
        if (ringN == 0 || inN == 0) return null;
        if ((ringPos + ringNeg) / (double) ringN > 0.3) return null;        // busy texture: whole frame
        double exPos = inPos - inN * ringPos / (double) ringN, exNeg = inNeg - inN * ringNeg / (double) ringN;
        boolean bright = exPos >= exNeg;
        if (Math.max(exPos, exNeg) < 0.002 * n) return null;

        // pieces of strong pixels: keep those of the caption's sign that do not touch the frame
        // (pieces touching it are background: a ridge, a branch, texture)
        int[] m = new int[n], comp = new int[n], stack = new int[n];
        int minArea = Math.max(6, (k / 10) * (k / 10));
        int keptSame = 0, keptOpp = 0;
        for (int start = 0; start < n; start++) {
            if (dev[start] <= th || comp[start] != 0) continue;
            int sp = 0, head = 0, pos = 0, neg = 0;
            boolean edge = false;
            stack[sp++] = start;
            comp[start] = 1;
            while (head < sp) {             // the stack doubles as the piece's pixel list
                int i = stack[head++], x = i % w, y = i / w;
                if (sdev[i] > 0) pos++; else neg++;
                if (x == 0 || y == 0 || x == w - 1 || y == h - 1) edge = true;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        int j = yy * w + xx;
                        if (dev[j] > th && comp[j] == 0) { comp[j] = 1; stack[sp++] = j; }
                    }
                }
            }
            if (!edge && sp >= minArea && (bright ? pos >= neg : neg >= pos)) {
                for (int q = 0; q < sp; q++) m[stack[q]] = 255;
                keptSame += bright ? pos : neg;
                keptOpp += bright ? neg : pos;
            }
        }
        // opposite-sign pixels glued to the letters = a shadow or an outline: its soft tail needs
        // a wider margin, otherwise a ghost of it stays
        boolean halo = keptOpp > 0.03 * Math.max(1, keptSame);
        if (halo) d *= 2;

        // grow a few pixels into fainter ones: antialiased edges, a soft shadow or outline
        int grow = Math.max(2, k / 8) * (halo ? 2 : 1), sp = 0, cnt = 0;
        for (int i = 0; i < n; i++) if (m[i] != 0) { stack[sp++] = i; cnt++; }
        int from = 0;
        for (int step = 0; step < grow && from < sp; step++) {
            int to = sp;
            for (int q = from; q < to; q++) {
                int i = stack[q], x = i % w, y = i / w;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        int j = yy * w + xx;
                        if (m[j] == 0 && dev[j] > weak) { m[j] = 255; stack[sp++] = j; cnt++; }
                    }
                }
            }
            from = to;
        }
        double cov = cnt / (double) n;
        if (cnt < 12 || cov < 0.002 || cov > 0.6) return null;          // nothing, or not letters

        if (d > 0) m = filter(m, w, h, d, true);
        // soft 3x3 edge
        int[] a = new int[n];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int s = 0, c = 0;
                for (int dy = -1; dy <= 1; dy++) {
                    int yy = y + dy;
                    if (yy < 0 || yy >= h) continue;
                    for (int dx = -1; dx <= 1; dx++) {
                        int xx = x + dx;
                        if (xx < 0 || xx >= w) continue;
                        s += m[yy * w + xx];
                        c++;
                    }
                }
                a[y * w + x] = s / c;
            }
        }
        return a;
    }

    /**
     * For frames placed by the text detector: do the found letters look like the text the
     * detector saw? Most of them must lie in its box (inner, frame pixels) and cover a fair
     * share of it. Returns {share of letters inside, coverage of the box}.
     */
    static double[] agreement(int[] a, int w, int h, int il, int it, int ir, int ib) {
        long all = 0, in = 0;
        int cover = 0, area = Math.max(1, (ir - il) * (ib - it));
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int v = a[y * w + x];
                all += v;
                if (x >= il && x < ir && y >= it && y < ib) {
                    in += v;
                    if (v > 128) cover++;
                }
            }
        }
        return new double[]{all == 0 ? 0 : in / (double) all, cover / (double) area};
    }

    static boolean agrees(double[] g) {
        return g[0] >= 0.6 && g[1] >= 0.15;
    }

    /** Window and dilation for a frame of w x h pixels in an image of W x H. */
    static int window(int w, int h) {
        return Math.max(3, Math.min(151, Math.round(0.35f * Math.min(w, h)))) | 1;
    }

    static int dilation(int W, int H) {
        return Math.max(1, Math.round(0.0018f * Math.max(W, H)));
    }

    static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }
}
