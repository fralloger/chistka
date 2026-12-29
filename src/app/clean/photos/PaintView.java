package app.clean.photos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;

import java.util.HashMap;
import java.util.HashSet;

/**
 * Shows the photo and lets the user paint the mask: one finger draws, two fingers zoom and pan.
 * The mask is kept as vector strokes on the {@link Item}; an ALPHA_8 overlay shows it in red.
 */
final class PaintView extends View {
    interface Callback {
        void onStrokesChanged();
    }

    static final int MASK_COLOR = 0x99FF3B30;

    Callback callback;
    int tool = Stroke.RECT;
    /** new frames keep only the letters found inside them */
    boolean refine = true;
    /** brush diameter on screen, px */
    float brushPx;

    private Item item;
    private Bitmap image, alt;
    private boolean showAlt, locked;
    private String message;
    private Bitmap overlay;
    private Canvas oc;
    private final Matrix m = new Matrix(), inv = new Matrix();
    private float fitScale = 1;
    private boolean needFit = true;

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint ovPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint rectPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint onA = new Paint(Paint.ANTI_ALIAS_FLAG), offA = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG), dim = new Paint(), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frame = new Paint(Paint.ANTI_ALIAS_FLAG), frameFill = new Paint();
    private final float dp;
    /** letters found in "letters only" frames, on the shown bitmap */
    private final HashMap<Stroke, Bitmap> fits = new HashMap<>();
    private final HashSet<Stroke> pending = new HashSet<>();

    private static final int NONE = 0, DRAW = 1, ZOOM = 2;
    private int mode = NONE;
    private Stroke cur;
    private long downTime;
    private float travel, lastSx, lastSy, lastIx, lastIy;
    private float lastFx, lastFy, lastSpan;
    private boolean zoomReset;
    private long previewUntil;

    PaintView(Context c) {
        super(c);
        dp = c.getResources().getDisplayMetrics().density;
        brushPx = 28 * dp;
        ovPaint.setColor(MASK_COLOR);
        rectPaint.setColor(MASK_COLOR);
        onA.setColor(Color.WHITE);
        offA.setColor(Color.WHITE);
        offA.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
        ring.setStyle(Paint.Style.STROKE);
        ring.setColor(Color.WHITE);
        ring.setStrokeWidth(1.5f * dp);
        ring.setShadowLayer(2 * dp, 0, 0, 0xAA000000);
        dim.setColor(0x99000000);
        text.setColor(Color.WHITE);
        text.setTextSize(16 * dp);
        text.setTextAlign(Paint.Align.CENTER);
        pill.setColor(0xCC000000);
        frame.setStyle(Paint.Style.STROKE);
        frame.setColor(0xDDFFFFFF);
        frame.setStrokeWidth(1.5f * dp);
        frame.setPathEffect(new DashPathEffect(new float[]{6 * dp, 4 * dp}, 0));
        frame.setShadowLayer(1.5f * dp, 0, 0, 0x99000000);
        frameFill.setColor(0x33FF3B30);
    }

    Item item() {
        return item;
    }

    /** keepView: same photo, new version (keep zoom). */
    void setImage(Item it, Bitmap b, boolean keepView) {
        boolean sameSize = image != null && b != null && image.getWidth() == b.getWidth() && image.getHeight() == b.getHeight();
        item = it;
        image = b;
        fits.clear();
        pending.clear();
        alt = null;
        showAlt = false;
        cur = null;
        mode = NONE;
        if (b != null) {
            if (overlay == null || overlay.getWidth() != b.getWidth() || overlay.getHeight() != b.getHeight()) {
                overlay = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ALPHA_8);
                oc = new Canvas(overlay);
            }
            renderOverlay();
        }
        if (!(keepView && sameSize)) needFit = true;
        if (getWidth() > 0) fitIfNeeded();
        invalidate();
    }

    void setAlt(Bitmap b) {
        alt = b;
        if (showAlt) invalidate();
    }

    boolean hasAlt() {
        return alt != null;
    }

    void setShowAlt(boolean on) {
        showAlt = on && alt != null;
        invalidate();
    }

    void setStatus(boolean locked, String message) {
        this.locked = locked;
        this.message = message;
        if (locked && mode == DRAW) cancelStroke();
        invalidate();
    }

    void previewBrush() {
        previewUntil = SystemClock.uptimeMillis() + 900;
        invalidate();
        postInvalidateDelayed(950);
    }

    /** Redraws the overlay from the item's strokes (after undo, revert, mask copy). */
    void renderOverlay() {
        if (overlay == null || item == null) return;
        overlay.eraseColor(0);
        Stroke.drawAll(oc, item.strokes, overlay.getWidth(), overlay.getHeight(), onA, offA, 0, fits);
        requestFits();
        invalidate();
    }

    /** Switches every frame of this photo between "letters only" and "whole frame". */
    void setRefineAll(boolean on) {
        refine = on;
        if (item == null) return;
        for (Stroke s : item.strokes) if (s.type == Stroke.RECT) s.refine = on;
        renderOverlay();
    }

    private void requestFits() {
        if (image == null || item == null) return;
        for (final Stroke s : item.strokes) {
            if (s.type != Stroke.RECT || !s.refine || fits.containsKey(s) || pending.contains(s)) continue;
            pending.add(s);
            final Bitmap img = image;
            Session.preview.execute(() -> {
                Bitmap f;
                try {
                    f = TextMask.fit(img, s);
                } catch (Throwable t) {
                    f = TextMask.FULL;
                }
                final Bitmap ff = f;
                post(() -> {
                    pending.remove(s);
                    if (img != image) return;
                    fits.put(s, ff);
                    renderOverlay();
                });
            });
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        needFit = true;
        fitIfNeeded();
    }

    private void fitIfNeeded() {
        if (!needFit || image == null || getWidth() == 0) return;
        needFit = false;
        float vw = getWidth(), vh = getHeight(), bw = image.getWidth(), bh = image.getHeight();
        fitScale = Math.min(vw / bw, vh / bh);
        m.setScale(fitScale, fitScale);
        m.postTranslate((vw - bw * fitScale) / 2, (vh - bh * fitScale) / 2);
    }

    private float scale() {
        float[] v = new float[9];
        m.getValues(v);
        return v[Matrix.MSCALE_X];
    }

    private void clampMatrix() {
        float vw = getWidth(), vh = getHeight();
        float s = scale(), max = Math.max(fitScale * 10, 4);
        if (s < fitScale) m.postScale(fitScale / s, fitScale / s, vw / 2, vh / 2);
        else if (s > max) m.postScale(max / s, max / s, vw / 2, vh / 2);
        RectF r = new RectF(0, 0, image.getWidth(), image.getHeight());
        m.mapRect(r);
        float dx = 0, dy = 0;
        if (r.width() <= vw) dx = (vw - r.width()) / 2 - r.left;
        else if (r.left > 0) dx = -r.left;
        else if (r.right < vw) dx = vw - r.right;
        if (r.height() <= vh) dy = (vh - r.height()) / 2 - r.top;
        else if (r.top > 0) dy = -r.top;
        else if (r.bottom < vh) dy = vh - r.bottom;
        m.postTranslate(dx, dy);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(0xFF0B0B0C);
        if (image == null) {
            if (message != null) c.drawText(message, getWidth() / 2f, getHeight() / 2f, text);
            return;
        }
        fitIfNeeded();
        c.save();
        if (showAlt && alt != null) {
            // the original in its own proportions (after a crop or a turn they differ)
            float k = Math.min(getWidth() / (float) alt.getWidth(), getHeight() / (float) alt.getHeight());
            float w = alt.getWidth() * k, h = alt.getHeight() * k;
            c.drawBitmap(alt, null, new RectF((getWidth() - w) / 2, (getHeight() - h) / 2, (getWidth() + w) / 2, (getHeight() + h) / 2), bmpPaint);
        } else {
            c.concat(m);
            c.drawBitmap(image, 0, 0, bmpPaint);
            if (overlay != null) c.drawBitmap(overlay, 0, 0, ovPaint);
            if (cur != null && cur.type == Stroke.RECT && cur.n >= 4) {
                float W = image.getWidth(), H = image.getHeight();
                c.drawRect(Math.min(cur.p[0], cur.p[2]) * W, Math.min(cur.p[1], cur.p[3]) * H,
                        Math.max(cur.p[0], cur.p[2]) * W, Math.max(cur.p[1], cur.p[3]) * H, refine ? frameFill : rectPaint);
            }
        }
        c.restore();
        if (!showAlt && item != null) {
            // "letters only" frames: dashed outline, the red inside is what will be removed
            float W = image.getWidth(), H = image.getHeight();
            RectF r = new RectF();
            for (Stroke s : item.strokes) {
                if (s.type != Stroke.RECT || !s.refine || s.n < 4) continue;
                r.set(TextMask.clamp01(Math.min(s.p[0], s.p[2])) * W, TextMask.clamp01(Math.min(s.p[1], s.p[3])) * H,
                        TextMask.clamp01(Math.max(s.p[0], s.p[2])) * W, TextMask.clamp01(Math.max(s.p[1], s.p[3])) * H);
                m.mapRect(r);
                c.drawRect(r, frame);
            }
            if (cur != null && cur.type == Stroke.RECT && cur.n >= 4 && refine) {
                r.set(Math.min(cur.p[0], cur.p[2]) * W, Math.min(cur.p[1], cur.p[3]) * H,
                        Math.max(cur.p[0], cur.p[2]) * W, Math.max(cur.p[1], cur.p[3]) * H);
                m.mapRect(r);
                c.drawRect(r, frame);
            }
        }

        float cx = getWidth() / 2f;
        if (showAlt) drawPill(c, "Было", cx, 28 * dp);
        if (message != null) {
            c.drawRect(0, 0, getWidth(), getHeight(), dim);
            c.drawText(message, cx, getHeight() / 2f, text);
        }
        if (SystemClock.uptimeMillis() < previewUntil) c.drawCircle(cx, getHeight() / 2f, brushPx / 2, ring);
    }

    private void drawPill(Canvas c, String s, float cx, float cy) {
        float w = text.measureText(s) + 28 * dp, h = 30 * dp;
        c.drawRoundRect(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2, h / 2, h / 2, pill);
        c.drawText(s, cx, cy + 6 * dp, text);
    }

    // ---- touch ----

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (image == null) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                mode = NONE;
                if (!locked && !showAlt) {
                    mode = DRAW;
                    downTime = e.getEventTime();
                    travel = 0;
                    startStroke(e.getX(), e.getY());
                }
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                if (mode == DRAW) {
                    // a second finger right after the first: it was a zoom, not a stroke
                    if (e.getEventTime() - downTime < 350 && travel < 48 * dp) cancelStroke();
                    else finishStroke();
                }
                mode = ZOOM;
                zoomReset = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (mode == DRAW) {
                    for (int h = 0; h < e.getHistorySize(); h++) moveStroke(e.getHistoricalX(h), e.getHistoricalY(h));
                    moveStroke(e.getX(), e.getY());
                } else if (mode == ZOOM && e.getPointerCount() >= 2) {
                    float fx = (e.getX(0) + e.getX(1)) / 2, fy = (e.getY(0) + e.getY(1)) / 2;
                    float span = (float) Math.hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1));
                    if (!zoomReset) {
                        m.postTranslate(fx - lastFx, fy - lastFy);
                        if (lastSpan > 8 * dp && span > 8 * dp) m.postScale(span / lastSpan, span / lastSpan, fx, fy);
                        clampMatrix();
                        invalidate();
                    }
                    zoomReset = false;
                    lastFx = fx;
                    lastFy = fy;
                    lastSpan = span;
                }
                return true;
            case MotionEvent.ACTION_POINTER_UP:
                zoomReset = true;
                return true;
            case MotionEvent.ACTION_UP:
                if (mode == DRAW) finishStroke();
                mode = NONE;
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (mode == DRAW) cancelStroke();
                mode = NONE;
                return true;
        }
        return false;
    }

    private float[] toImage(float x, float y) {
        m.invert(inv);
        float[] p = {x, y};
        inv.mapPoints(p);
        return p;
    }

    private void startStroke(float x, float y) {
        float[] p = toImage(x, y);
        float bw = image.getWidth(), bh = image.getHeight();
        lastSx = x;
        lastSy = y;
        lastIx = p[0];
        lastIy = p[1];
        if (tool == Stroke.RECT) {
            cur = new Stroke(Stroke.RECT, 0);
            cur.add(p[0] / bw, p[1] / bh);
            cur.add(p[0] / bw, p[1] / bh);
        } else {
            cur = new Stroke(tool, brushPx / (scale() * bw));
            cur.add(p[0] / bw, p[1] / bh);
            Paint paint = tool == Stroke.ERASE ? offA : onA;
            paint.setStyle(Paint.Style.FILL);
            oc.drawCircle(p[0], p[1], cur.width * bw / 2, paint);
        }
        invalidate();
    }

    private void moveStroke(float x, float y) {
        if (cur == null) return;
        float d = (float) Math.hypot(x - lastSx, y - lastSy);
        if (d < 1.5f * dp) return;
        travel += d;
        lastSx = x;
        lastSy = y;
        float[] p = toImage(x, y);
        float bw = image.getWidth(), bh = image.getHeight();
        if (cur.type == Stroke.RECT) {
            cur.setCorner(p[0] / bw, p[1] / bh);
        } else {
            cur.add(p[0] / bw, p[1] / bh);
            Paint paint = cur.type == Stroke.ERASE ? offA : onA;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(cur.width * bw);
            paint.setStrokeCap(Paint.Cap.ROUND);
            oc.drawLine(lastIx, lastIy, p[0], p[1], paint);
        }
        lastIx = p[0];
        lastIy = p[1];
        invalidate();
    }

    private void finishStroke() {
        Stroke s = cur;
        cur = null;
        if (s == null || item == null) return;
        if (s.type == Stroke.RECT) {
            float w = Math.abs(s.p[2] - s.p[0]) * image.getWidth() * scale();
            float h = Math.abs(s.p[3] - s.p[1]) * image.getHeight() * scale();
            if (w < 6 * dp || h < 6 * dp) {          // a tap: remove the frame under the finger
                removeFrameAt(s.p[0], s.p[1]);
                invalidate();
                return;
            }
            s.refine = refine;
        }
        item.strokes.add(s);
        if (s.type == Stroke.RECT) renderOverlay();
        invalidate();
        if (callback != null) callback.onStrokesChanged();
    }

    private void removeFrameAt(float x, float y) {
        for (int i = item.strokes.size() - 1; i >= 0; i--) {
            Stroke s = item.strokes.get(i);
            if (s.type != Stroke.RECT || s.n < 4) continue;
            if (x >= Math.min(s.p[0], s.p[2]) && x <= Math.max(s.p[0], s.p[2])
                    && y >= Math.min(s.p[1], s.p[3]) && y <= Math.max(s.p[1], s.p[3])) {
                item.strokes.remove(i);
                renderOverlay();
                if (callback != null) callback.onStrokesChanged();
                return;
            }
        }
    }

    private void cancelStroke() {
        cur = null;
        renderOverlay();
    }
}
