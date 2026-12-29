package app.clean.photos;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** One brush/eraser stroke or a rectangle, in normalised image coordinates (0..1). */
final class Stroke {
    static final int BRUSH = 0, ERASE = 1, RECT = 2;

    final int type;
    /** brush diameter as a fraction of the image width */
    final float width;
    /** a frame that keeps only the letters found inside it (see TextMask) */
    boolean refine;
    /** frames put by the text detector: its own box, used when no letters are found */
    float[] inner;
    float[] p = new float[32];
    int n;

    Stroke(int type, float width) {
        this.type = type;
        this.width = width;
    }

    void add(float x, float y) {
        if (n + 2 > p.length) p = Arrays.copyOf(p, p.length * 2);
        p[n++] = x;
        p[n++] = y;
    }

    /** second corner of a rectangle */
    void setCorner(float x, float y) {
        if (n < 4) add(x, y);
        else { p[2] = x; p[3] = y; }
    }

    Stroke copy() {
        Stroke s = new Stroke(type, width);
        s.refine = refine;
        s.inner = inner;
        s.p = p.clone();
        s.n = n;
        return s;
    }

    /**
     * Draws in the pixel space of a W x H image. {@code grow} widens brush strokes and
     * rectangles (and narrows the eraser) by that many pixels on each side.
     * A "letters only" frame draws its mask from {@code fits}; without one it draws nothing yet.
     */
    void draw(Canvas c, float W, float H, Paint on, Paint off, float grow, Map<Stroke, Bitmap> fits) {
        if (type == RECT) {
            if (n < 4) return;
            float l = TextMask.clamp01(Math.min(p[0], p[2])) * W, r = TextMask.clamp01(Math.max(p[0], p[2])) * W;
            float t = TextMask.clamp01(Math.min(p[1], p[3])) * H, b = TextMask.clamp01(Math.max(p[1], p[3])) * H;
            Bitmap fit = refine && fits != null ? fits.get(this) : null;
            if (refine && fit == null) return;
            if (fit != null && fit != TextMask.FULL) {
                Paint fp = new Paint(Paint.FILTER_BITMAP_FLAG);
                fp.setColor(on.getColor());
                c.drawBitmap(fit, null, new RectF(l, t, r, b), fp);
                return;
            }
            if ((fit == TextMask.FULL || !refine) && inner != null) {
                l = inner[0] * W; t = inner[1] * H; r = inner[2] * W; b = inner[3] * H;
            }
            on.setStyle(Paint.Style.FILL);
            c.drawRect(l - grow, t - grow, r + grow, b + grow, on);
            return;
        }
        Paint paint = type == ERASE ? off : on;
        float w = width * W + (type == ERASE ? -2 * grow : 2 * grow);
        if (w <= 0) return;
        if (n == 2) {
            paint.setStyle(Paint.Style.FILL);
            c.drawCircle(p[0] * W, p[1] * H, w / 2, paint);
            return;
        }
        Path path = new Path();
        path.moveTo(p[0] * W, p[1] * H);
        for (int i = 2; i < n; i += 2) path.lineTo(p[i] * W, p[i + 1] * H);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(w);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(path, paint);
    }

    static void drawAll(Canvas c, List<Stroke> strokes, float W, float H, Paint on, Paint off, float grow,
                        Map<Stroke, Bitmap> fits) {
        for (Stroke s : strokes) s.draw(c, W, H, on, off, grow, fits);
    }
}
