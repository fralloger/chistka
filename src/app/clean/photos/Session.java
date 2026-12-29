package app.clean.photos;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Process-wide state: the photo list and the two background threads. */
final class Session {
    interface Listener {
        void onItemChanged(Item it);

        void onModelState();
    }

    static final int MODEL_LOADING = 0, MODEL_READY = 1, MODEL_FAILED = -1;

    static final ArrayList<Item> items = new ArrayList<>();
    static int current = -1;
    static Listener listener;
    static final Handler main = new Handler(Looper.getMainLooper());
    /** copies sources, decodes previews */
    static final ExecutorService loader = Executors.newSingleThreadExecutor();
    /** decodes the photo being shown, never waits behind the copying */
    static final ExecutorService preview = Executors.newSingleThreadExecutor();
    /** text detection, so it never waits behind inpainting */
    static final ExecutorService detect = Executors.newSingleThreadExecutor();
    /** loads the model, then runs inpainting jobs one by one */
    static final ExecutorService worker = Executors.newSingleThreadExecutor();

    /** the app's screen is in front (no "done" notification needed) */
    static boolean visible;
    static boolean updateChecked;
    private static Context app;
    private static int doneCount;

    static volatile int modelState = MODEL_LOADING;
    static volatile String modelError;
    private static boolean started;
    private static int nextId;

    static File workDir(Context c) {
        File d = new File(c.getCacheDir(), "work");
        d.mkdirs();
        return d;
    }

    /** First call in a process: wipe leftovers of an earlier run and start loading the model. */
    static void start(Context ctx) {
        if (started) return;
        started = true;
        app = ctx.getApplicationContext();
        File[] old = workDir(app).listFiles();
        if (old != null) for (File f : old) f.delete();
        worker.execute(() -> {
            try {
                Inpainter.get(app);
                modelState = MODEL_READY;
            } catch (Throwable t) {
                modelError = String.valueOf(t.getMessage());
                modelState = MODEL_FAILED;
            }
            main.post(() -> { if (listener != null) listener.onModelState(); });
        });
    }

    static Item find(int id) {
        for (Item it : items) if (it.id == id) return it;
        return null;
    }

    static Item current() {
        return current >= 0 && current < items.size() ? items.get(current) : null;
    }

    static void changed(Item it) {
        if (listener != null) listener.onItemChanged(it);
        if (app != null) WorkService.sync(app);
    }

    static int activeJobs() {
        int n = 0;
        for (Item it : items) if (it.busy()) n++;
        return n;
    }

    static Item working() {
        for (Item it : items) if (it.state == Item.WORKING) return it;
        return null;
    }

    static void jobDone() {
        doneCount++;
    }

    static int takeDoneCount() {
        int n = doneCount;
        doneCount = 0;
        return n;
    }

    /** Adds photos (skipping ones already in the list); returns the index of the first new one, or -1. */
    static int add(Context ctx, List<Uri> uris) {
        final Context app = ctx.getApplicationContext();
        int first = -1;
        outer:
        for (Uri u : uris) {
            for (Item it : items) if (it.uri.equals(u)) continue outer;
            final Item it = new Item(++nextId, u);
            items.add(it);
            if (first < 0) first = items.size() - 1;
            loader.execute(() -> load(app, it));
        }
        return first;
    }

    private static void load(Context app, Item it) {
        try {
            String[] meta = new String[2];
            File f = Images.copyToCache(app, it.uri, workDir(app), "src" + it.id, meta);
            Bitmap thumb = Images.decode(f, Images.THUMB);
            main.post(() -> {
                it.name = meta[0];
                it.mime = meta[1];
                it.orig = f;
                it.thumb = thumb;
                changed(it);
            });
        } catch (Throwable t) {
            main.post(() -> {
                it.loadError = "Не удалось открыть фото: " + t.getMessage();
                it.state = Item.ERROR;
                it.error = it.loadError;
                changed(it);
            });
        }
    }

    static void remove(Item it) {
        int i = items.indexOf(it);
        if (i < 0) return;
        items.remove(i);
        if (current >= items.size()) current = items.size() - 1;
        else if (i < current) current--;
    }
}
