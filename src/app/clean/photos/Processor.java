package app.clean.photos;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;

/** Queues inpainting jobs on the worker thread and saves each result to the gallery. */
final class Processor {
    private Processor() {}

    static void submit(Context ctx, final Item it) {
        if (it.busy() || it.orig == null || it.strokes.isEmpty()) return;
        final Context app = ctx.getApplicationContext();
        final ArrayList<Stroke> strokes = new ArrayList<>(it.strokes);
        it.strokes.clear();
        final File base = it.current(), orig = it.orig;
        final boolean png = it.png();
        final String name = it.outName();
        it.state = Item.QUEUED;
        it.error = null;
        it.progress = null;
        Session.changed(it);

        Session.worker.execute(() -> {
            Session.main.post(() -> { it.state = Item.WORKING; Session.changed(it); });
            Bitmap full = null;
            try {
                if (Session.modelState == Session.MODEL_FAILED)
                    throw new Exception("модель не загрузилась: " + Session.modelError);
                Inpainter inp = Inpainter.get(app);
                full = Images.decodeFull(base);
                boolean any = inp.inpaint(full, strokes, (done, total) -> Session.main.post(() -> {
                    it.progress = total > 1 ? done + " из " + total : null;
                    Session.changed(it);
                }));
                if (!any) throw new Exception("ничего не закрашено");
                File out = new File(Session.workDir(app), "r" + it.id + "_" + System.nanoTime() + (png ? ".png" : ".jpg"));
                try (OutputStream os = new FileOutputStream(out)) {
                    full.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, 95, os);
                }
                full.recycle();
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
                if (full != null) full.recycle();
                final String msg = t instanceof OutOfMemoryError ? "не хватило памяти" : String.valueOf(t.getMessage());
                Session.main.post(() -> {
                    it.state = Item.ERROR;
                    it.error = msg;
                    it.progress = null;
                    if (it.strokes.isEmpty()) it.strokes.addAll(strokes);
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
        it.strokes.clear();
        it.strokes.addAll(v.strokes);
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
