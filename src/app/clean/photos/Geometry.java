package app.clean.photos;

/**
 * Crop / rotate / flip of a photo, plain Java (no Android classes) so it can be tested on a PC.
 *
 * The picture is first turned by quarter turns, then mirrored (flips are in the turned picture's
 * axes), then straightened by {@link #angle} degrees (clockwise). Straightening shrinks the usable
 * area to the largest centred rectangle of the turned picture's proportions; the crop is kept in
 * that area as fractions (u0, v0)-(u1, v1).
 */
final class Geometry {
    int quarter;            // 0..3, clockwise
    boolean flipH, flipV;
    float angle;            // -45..45
    float u0 = 0, v0 = 0, u1 = 1, v1 = 1;

    Geometry copy() {
        Geometry g = new Geometry();
        g.quarter = quarter; g.flipH = flipH; g.flipV = flipV; g.angle = angle;
        g.u0 = u0; g.v0 = v0; g.u1 = u1; g.v1 = v1;
        return g;
    }

    boolean identity() {
        return quarter == 0 && !flipH && !flipV && Math.abs(angle) < 0.05f
                && u0 <= 0.0005f && v0 <= 0.0005f && u1 >= 0.9995f && v1 >= 0.9995f;
    }

    /** Size of the picture after the quarter turns. */
    static float[] turned(float w, float h, int quarter) {
        return quarter % 2 == 0 ? new float[]{w, h} : new float[]{h, w};
    }

    /** Usable share of the turned picture at this straightening angle. */
    static float usable(float w1, float h1, float angle) {
        double a = Math.toRadians(Math.abs(angle)), c = Math.cos(a), s = Math.sin(a);
        return (float) Math.min(w1 / (w1 * c + h1 * s), h1 / (w1 * s + h1 * c));
    }

    /** Output size in pixels for a w x h source. */
    int[] outSize(int w, int h) {
        float[] t = turned(w, h, quarter);
        float k = usable(t[0], t[1], angle);
        return new int[]{Math.max(1, Math.round((u1 - u0) * k * t[0])), Math.max(1, Math.round((v1 - v0) * k * t[1]))};
    }

    /**
     * Affine map from source pixels to output pixels as {a, b, c, d, e, f}:
     * x' = a x + b y + c, y' = d x + e y + f.
     */
    double[] affine(int w, int h) {
        // quarter turn (clockwise, screen y down)
        double[] m;
        switch (quarter & 3) {
            case 1: m = new double[]{0, -1, h, 1, 0, 0}; break;       // (x, y) -> (h - y, x)
            case 2: m = new double[]{-1, 0, w, 0, -1, h}; break;
            case 3: m = new double[]{0, 1, 0, -1, 0, w}; break;       // (x, y) -> (y, w - x)
            default: m = new double[]{1, 0, 0, 0, 1, 0};
        }
        float[] t = turned(w, h, quarter);
        double w1 = t[0], h1 = t[1];
        if (flipH) m = then(m, new double[]{-1, 0, w1, 0, 1, 0});
        if (flipV) m = then(m, new double[]{1, 0, 0, 0, -1, h1});
        // to the centre, straighten, to the crop's top-left corner
        m = then(m, new double[]{1, 0, -w1 / 2, 0, 1, -h1 / 2});
        double a = Math.toRadians(angle), c = Math.cos(a), s = Math.sin(a);
        m = then(m, new double[]{c, -s, 0, s, c, 0});
        float k = usable(t[0], t[1], angle);
        m = then(m, new double[]{1, 0, -(u0 - 0.5) * k * w1, 0, 1, -(v0 - 0.5) * k * h1});
        return m;
    }

    /** n after m. */
    private static double[] then(double[] m, double[] n) {
        return new double[]{
                n[0] * m[0] + n[1] * m[3], n[0] * m[1] + n[1] * m[4], n[0] * m[2] + n[1] * m[5] + n[2],
                n[3] * m[0] + n[4] * m[3], n[3] * m[1] + n[4] * m[4], n[3] * m[2] + n[4] * m[5] + n[5]};
    }

    // ---- edits, keeping what the user sees consistent ----

    /** Turn the visible picture 90 degrees clockwise (cw) or counter-clockwise. */
    void turn(boolean cw) {
        // turning swaps the mirror axes; the crop turns with the picture
        boolean h = flipH;
        flipH = flipV;
        flipV = h;
        quarter = (quarter + (cw ? 1 : 3)) & 3;
        float a = u0, b = v0, c = u1, d = v1;
        if (cw) { u0 = 1 - d; u1 = 1 - b; v0 = a; v1 = c; }
        else { u0 = b; u1 = d; v0 = 1 - c; v1 = 1 - a; }
    }

    /** Mirror the visible picture left-right (horizontal) or top-bottom. */
    void mirror(boolean horizontal) {
        angle = -angle;
        if (horizontal) {
            flipH = !flipH;
            float a = u0; u0 = 1 - u1; u1 = 1 - a;
        } else {
            flipV = !flipV;
            float a = v0; v0 = 1 - v1; v1 = 1 - a;
        }
    }

    /**
     * Largest crop of proportion r (width / height, in pixels; r <= 0 = free) around the current
     * crop's centre, for a w x h source.
     */
    void aspect(float r, int w, int h) {
        if (r <= 0) return;
        float[] t = turned(w, h, quarter);
        float k = usable(t[0], t[1], angle);
        float aw = k * t[0], ah = k * t[1];                 // usable area, pixels
        float cw = Math.min(aw, ah * r), ch = cw / r;
        float du = cw / aw / 2, dv = ch / ah / 2;
        float cu = clamp((u0 + u1) / 2, du, 1 - du), cv = clamp((v0 + v1) / 2, dv, 1 - dv);
        u0 = cu - du; u1 = cu + du; v0 = cv - dv; v1 = cv + dv;
    }

    static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : v > hi ? hi : v;
    }
}
