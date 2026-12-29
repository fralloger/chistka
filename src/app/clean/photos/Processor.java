package app.clean.photos;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;

/**
 * Queues work on a photo (removing marks, crop/turn, upscaling) on the worker thread; each
 * result becomes a new version of the photo and is saved to the gallery.
 */
final class Processor {
    /** Turns the full-size photo into the next version (may return the same bitmap). */
    interface Job {
        Bitmap run(Context app, Bitmap full, Inpainter.Progress p) throws Exception;
    }

    private Processor() {}

    /** Removes what is marked. The marks go with the version, so «Откат» brings them back. */
    static void submit(Context ctx, final Item it) {
        if (it.busy() || it.orig == null || it.strokes.isEmpty()) return;
        final ArrayList<Stroke> strokes = new ArrayList<>(it.strokes);
        it.strokes.clear();
        run(ctx, it, "Убираю", strokes, (app, full, p) -> {
            if (Session.modelState == Session.MODEL_FAILED)
                throw new Exception("модель не загрузилась: " + Session.modelError);
            if (!Inpainter.get(app).inpaint(full, strokes, p)) throw new Exception("ничего не закрашено");
            return full;
        });
    }

    /** Crop / turn / mirror / straighten. Marks no longer fit the new frame, so they are put aside. */
    static void edit(Context ctx, final Item it, final Geometry g) {
        if (it.busy() || it.current() == null) return;
        final ArrayList<Stroke> strokes = new ArrayList<>(it.strokes);
        it.strokes.clear();
        run(ctx, it, "Поворачиваю", strokes, (app, full, p) -> transform(full, g));
    }

    /** Upscale x2 or x4 with Real-ESRGAN. The marks stay where they are. */
    static void upscale(Context ctx, final Item it, final int scale) {
        if (it.busy() || it.current() == null) return;
        run(ctx, it, "Улучшаю", null, (app, full, p) -> Upscaler.get(app).upscale(full, scale, p));
    }

    static Bitmap transform(Bitmap full, Geometry g) {
        int W = full.getWidth(), H = full.getHeight();
        int[] os = g.outSize(W, H);
        double[] a = g.affine(W, H);
        Matrix m = new Matrix();
        m.setValues(new float[]{(float) a[0], (float) a[1], (float) a[2], (float) a[3], (float) a[4], (float) a[5], 0, 0, 1});
        Bitmap out = Bitmap.createBitmap(os[0], os[1], Bitmap.Config.ARGB_8888);
        new Canvas(out).drawBitmap(full, m, new Paint(Paint.FILTER_BITMAP_FLAG));
        return out;
    }

    /**
     * Common part: queue, decode the current version at full size, run the job, save JPEG/PNG
     * with the original's EXIF, update the gallery copy. {@code strokes}: what «Откат» should
     * bring back (null = leave the marks alone).
     */
    private static void run(Context ctx, final Item it, final String task, final ArrayList<Stroke> strokes, final Job job) {
        final Context app = ctx.getApplicationContext();
        final File base = it.current(), orig = it.orig;
        final boolean png = it.png();
        final String name = it.outName();
        it.state = Item.QUEUED;
        it.task = task;
        it.error = null;
        it.progress = null;
        Session.changed(it);

        Session.worker.execute(() -> {
            Session.main.post(() -> { it.state = Item.WORKING; Session.changed(it); });
            Bitmap full = null, result = null;
            try {
                full = Images.decodeFull(base);
                result = job.run(app, full, (done, total) -> Session.main.post(() -> {
                    it.progress = total > 1 ? done + " из " + total : null;
                    Session.changed(it);
                }));
                if (result != full) { full.recycle(); full = null; }
                File out = new File(Session.workDir(app), "r" + it.id + "_" + System.nanoTime() + (png ? ".png" : ".jpg"));
                try (OutputStream os = new FileOutputStream(out)) {
                    result.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 95, os);
                }
                result.recycle();
                result = null;
                full = null;
                if (!png) Images.copyExif(orig, out);
                Bitmap thumb = Images.decode(out, Images.THUMB);
                String saveError = null;
                try {
                    it.saved = Images.save(app, out, png ? "image/png" : "image/jpeg", name, it.saved);
                } catch (Exception e) {
                    saveError = "не удалось сохранить в галерею: " + e.getMessage();
                }
                final String se = saveError;
                Session.main.post(() -> {
                    Session.jobDone();
                    it.versions.add(new Item.Version(out, strokes));
                    it.thumb = thumb;
                    it.state = se == null ? Item.IDLE : Item.ERROR;
                    it.error = se;
                    it.progress = null;
                    Session.changed(it);
                });
            } catch (Throwable t) {
                if (result != null && result != full) result.recycle();
                if (full != null) full.recycle();
                final String msg = t instanceof OutOfMemoryError ? "не хватило памяти" : String.valueOf(t.getMessage());
                Session.main.post(() -> {
                    it.state = Item.ERROR;
                    it.error = msg;
                    it.progress = null;
                    if (strokes != null && it.strokes.isEmpty()) it.strokes.addAll(strokes);
                    Session.changed(it);
                });
            }
        });
    }

    /** Drops the last result: the photo goes back one step, its marks come back for editing. */
    static void revert(Context ctx, final Item it) {
        if (it.busy() || it.versions.isEmpty()) return;
        final Context app = ctx.getApplicationContext();
        Item.Version v = it.versions.remove(it.versions.size() - 1);
        if (v.strokes != null) {
            it.strokes.clear();
            it.strokes.addAll(v.strokes);
        }
        it.state = Item.IDLE;
        it.error = null;
        final File cur = it.current();
        final boolean back = it.versions.isEmpty();
        final boolean png = it.png();
        final String name = it.outName();
        Session.changed(it);
        Session.worker.execute(() -> {
            Bitmap thumb = null;
            try {
                if (back) {
                    if (it.saved != null) Images.delete(app, it.saved);
                    it.saved = null;
                } else {
                    it.saved = Images.save(app, cur, png ? "image/png" : "image/jpeg", name, it.saved);
                }
                thumb = Images.decode(cur, Images.THUMB);
            } catch (Exception ignored) {
            }
            v.file.delete();
            final Bitmap t = thumb;
            Session.main.post(() -> {
                if (t != null) it.thumb = t;
                Session.changed(it);
            });
        });
    }
}
