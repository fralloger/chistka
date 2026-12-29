package app.clean.photos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;

/** The crop frame over the turned / mirrored / straightened picture. */
final class EditView extends View {
    interface Listener {
        void changed();
    }

    Geometry g = new Geometry();
    /** locked proportion of the crop (width / height in pixels), 0 = free */
    float ratio;
    Listener listener;

    private Bitmap img;
    private final Matrix m = new Matrix();
    private float ox, oy, aw, ah;        // usable area on screen
    private final float dp;
    private final Paint bmp = new Paint(Paint.FILTER_BITMAP_FLAG), shade = new Paint(), line = new Paint(Paint.ANTI_ALIAS_FLAG),
            grid = new Paint(Paint.ANTI_ALIAS_FLAG), handle = new Paint(Paint.ANTI_ALIAS_FLAG);

    private static final int NONE = 0, MOVE = 1, CORNER = 2, EDGE = 3;
    private int mode, corner, edge;      // corner: 0 tl, 1 tr, 2 br, 3 bl; edge: 0 l, 1 t, 2 r, 3 b
    private float lastX, lastY;

    EditView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        shade.setColor(0xB0000000);
        line.setColor(0xFFFFFFFF);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.5f * dp);
        grid.setColor(0x66FFFFFF);
        grid.setStrokeWidth(1 * dp);
        handle.setColor(0xFFFFFFFF);
        handle.setStrokeWidth(4 * dp);
        handle.setStrokeCap(Paint.Cap.ROUND);
    }

    void setImage(Bitmap b) {
        img = b;
        invalidate();
    }

    int imgW() { return img == null ? 1 : img.getWidth(); }

    int imgH() { return img == null ? 1 : img.getHeight(); }

    private void layout() {
        int iw = img.getWidth(), ih = img.getHeight();
        float[] t = Geometry.turned(iw, ih, g.quarter);
        float k = Geometry.usable(t[0], t[1], g.angle);
        float uw = k * t[0], uh = k * t[1], pad = 28 * dp;
        float z = Math.min((getWidth() - 2 * pad) / uw, (getHeight() - 2 * pad) / uh);
        aw = uw * z;
        ah = uh * z;
        ox = (getWidth() - aw) / 2;
        oy = (getHeight() - ah) / 2;
        Geometry full = g.copy();
        full.u0 = 0; full.v0 = 0; full.u1 = 1; full.v1 = 1;
        double[] a = full.affine(iw, ih);
        m.setValues(new float[]{(float) a[0] * z, (float) a[1] * z, (float) a[2] * z + ox,
                (float) a[3] * z, (float) a[4] * z, (float) a[5] * z + oy, 0, 0, 1});
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(0xFF000000);
        if (img == null) return;
        layout();
        c.drawBitmap(img, m, bmp);
        float L = ox + g.u0 * aw, T = oy + g.v0 * ah, R = ox + g.u1 * aw, B = oy + g.v1 * ah;
        int W = getWidth(), H = getHeight();
        c.drawRect(0, 0, W, T, shade);
        c.drawRect(0, B, W, H, shade);
        c.drawRect(0, T, L, B, shade);
        c.drawRect(R, T, W, B, shade);
        if (mode != NONE) {
            for (int i = 1; i < 3; i++) {
                float x = L + (R - L) * i / 3, y = T + (B - T) * i / 3;
                c.drawLine(x, T, x, B, grid);
                c.drawLine(L, y, R, y, grid);
            }
        }
        c.drawRect(L, T, R, B, line);
        float h = 18 * dp;
        c.drawLine(L, T, L + h, T, handle); c.drawLine(L, T, L, T + h, handle);
        c.drawLine(R, T, R - h, T, handle); c.drawLine(R, T, R, T + h, handle);
        c.drawLine(R, B, R - h, B, handle); c.drawLine(R, B, R, B - h, handle);
        c.drawLine(L, B, L + h, B, handle); c.drawLine(L, B, L, B - h, handle);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (img == null) return false;
        float x = e.getX(), y = e.getY();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                getParent().requestDisallowInterceptTouchEvent(true);
                float L = ox + g.u0 * aw, T = oy + g.v0 * ah, R = ox + g.u1 * aw, B = oy + g.v1 * ah;
                float[][] cs = {{L, T}, {R, T}, {R, B}, {L, B}};
                float best = 36 * dp;
                mode = NONE;
                for (int i = 0; i < 4; i++) {
                    float d = (float) Math.hypot(x - cs[i][0], y - cs[i][1]);
                    if (d < best) { best = d; mode = CORNER; corner = i; }
                }
                if (mode == NONE && ratio <= 0) {
                    float tol = 24 * dp;
                    boolean inY = y > T && y < B, inX = x > L && x < R;
                    if (inY && Math.abs(x - L) < tol) { mode = EDGE; edge = 0; }
                    else if (inX && Math.abs(y - T) < tol) { mode = EDGE; edge = 1; }
                    else if (inY && Math.abs(x - R) < tol) { mode = EDGE; edge = 2; }
                    else if (inX && Math.abs(y - B) < tol) { mode = EDGE; edge = 3; }
                }
                if (mode == NONE && x > L && x < R && y > T && y < B) mode = MOVE;
                lastX = x;
                lastY = y;
                invalidate();
                return true;
            }
            case MotionEvent.ACTION_MOVE:
                if (mode == MOVE) {
                    float du = (x - lastX) / aw, dv = (y - lastY) / ah;
                    du = Geometry.clamp(du, -g.u0, 1 - g.u1);
                    dv = Geometry.clamp(dv, -g.v0, 1 - g.v1);
                    g.u0 += du; g.u1 += du; g.v0 += dv; g.v1 += dv;
                } else if (mode == CORNER) {
                    dragCorner(x, y);
                } else if (mode == EDGE) {
                    float minU = 48 * dp / aw, minV = 48 * dp / ah;
                    float u = Geometry.clamp((x - ox) / aw, 0, 1), v = Geometry.clamp((y - oy) / ah, 0, 1);
                    if (edge == 0) g.u0 = Math.min(u, g.u1 - minU);
                    else if (edge == 2) g.u1 = Math.max(u, g.u0 + minU);
                    else if (edge == 1) g.v0 = Math.min(v, g.v1 - minV);
                    else g.v1 = Math.max(v, g.v0 + minV);
                }
                lastX = x;
                lastY = y;
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                mode = NONE;
                invalidate();
                if (listener != null) listener.changed();
                return true;
        }
        return false;
    }

    /** The opposite corner stays; with a locked proportion the frame keeps it. */
    private void dragCorner(float x, float y) {
        float L = ox + g.u0 * aw, T = oy + g.v0 * ah, R = ox + g.u1 * aw, B = oy + g.v1 * ah;
        float fx = corner == 0 || corner == 3 ? R : L, fy = corner == 0 || corner == 1 ? B : T;
        float sx = corner == 0 || corner == 3 ? -1 : 1, sy = corner == 0 || corner == 1 ? -1 : 1;
        float min = 48 * dp;
        // room to the area's border in the dragging direction
        float maxW = sx < 0 ? fx - ox : ox + aw - fx, maxH = sy < 0 ? fy - oy : oy + ah - fy;
        float w = Geometry.clamp((x - fx) * sx, min, maxW), h = Geometry.clamp((y - fy) * sy, min, maxH);
        if (ratio > 0) {
            if (w / h > ratio) w = h * ratio; else h = w / ratio;
            if (w > maxW) { w = maxW; h = w / ratio; }
            if (h > maxH) { h = maxH; w = h * ratio; }
        }
        float nx = fx + sx * w, ny = fy + sy * h;
        float a = (Math.min(fx, nx) - ox) / aw, b = (Math.max(fx, nx) - ox) / aw;
        float c = (Math.min(fy, ny) - oy) / ah, d = (Math.max(fy, ny) - oy) / ah;
        g.u0 = Geometry.clamp(a, 0, 1); g.u1 = Geometry.clamp(b, 0, 1);
        g.v0 = Geometry.clamp(c, 0, 1); g.v1 = Geometry.clamp(d, 0, 1);
    }
}
