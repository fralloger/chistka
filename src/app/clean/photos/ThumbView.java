package app.clean.photos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;

/** A photo in the strip, with a badge: red = marked, yellow = working, green = done, ! = error. */
final class ThumbView extends View {
    final Item item;
    boolean selected;

    private final float dp;
    private final Paint img = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badge = new Paint(Paint.ANTI_ALIAS_FLAG), mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clip = new Path();
    private final RectF r = new RectF();

    ThumbView(Context c, Item item) {
        super(c);
        this.item = item;
        dp = c.getResources().getDisplayMetrics().density;
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(2.5f * dp);
        border.setColor(0xFFFFFFFF);
        fill.setColor(0xFF232325);
        mark.setColor(0xFF000000);
        mark.setStyle(Paint.Style.STROKE);
        mark.setStrokeWidth(2 * dp);
        mark.setStrokeCap(Paint.Cap.ROUND);
        mark.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override
    protected void onDraw(Canvas c) {
        float inset = 3 * dp, rad = 10 * dp;
        r.set(inset, inset, getWidth() - inset, getHeight() - inset);
        clip.reset();
        clip.addRoundRect(r, rad, rad, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        c.drawRect(r, fill);
        Bitmap b = item.thumb;
        if (b != null) {
            int bw = b.getWidth(), bh = b.getHeight(), s = Math.min(bw, bh);
            Rect src = new Rect((bw - s) / 2, (bh - s) / 2, (bw + s) / 2, (bh + s) / 2);
            c.drawBitmap(b, src, r, img);
        }
        c.restore();
        if (selected) c.drawRoundRect(r, rad, rad, border);

        float bx = getWidth() - 12 * dp, by = getHeight() - 12 * dp, br = 8 * dp;
        if (item.state == Item.ERROR) {
            badge.setColor(0xFFFF453A);
            c.drawCircle(bx, by, br, badge);
            mark.setColor(0xFFFFFFFF);
            c.drawLine(bx, by - 4 * dp, bx, by + 1 * dp, mark);
            c.drawPoint(bx, by + 4 * dp, mark);
        } else if (item.busy()) {
            long t = SystemClock.uptimeMillis() % 1200;
            badge.setColor(0xFFFFD60A);
            badge.setAlpha(item.state == Item.WORKING ? (int) (140 + 115 * Math.abs(600 - t) / 600f) : 255);
            c.drawCircle(bx, by, br, badge);
            badge.setAlpha(255);
            postInvalidateDelayed(80);
        } else if (!item.versions.isEmpty()) {
            badge.setColor(0xFF30D158);
            c.drawCircle(bx, by, br, badge);
            mark.setColor(0xFF000000);
            Path p = new Path();
            p.moveTo(bx - 4 * dp, by);
            p.lineTo(bx - 1 * dp, by + 3 * dp);
            p.lineTo(bx + 4 * dp, by - 3 * dp);
            c.drawPath(p, mark);
        } else if (!item.strokes.isEmpty()) {
            badge.setColor(PaintView.MASK_COLOR | 0xFF000000);
            c.drawCircle(bx, by, 6 * dp, badge);
        }
    }
}
