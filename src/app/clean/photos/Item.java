package app.clean.photos;

import android.graphics.Bitmap;
import android.net.Uri;

import java.io.File;
import java.util.ArrayList;

/** One photo in the session. Mutated on the main thread only, except {@link #saved}. */
final class Item {
    static final int IDLE = 0, QUEUED = 1, WORKING = 2, ERROR = 3;

    static final class Version {
        final File file;
        /** the marks to bring back on undo; null = leave the current marks alone */
        final ArrayList<Stroke> strokes;

        Version(File file, ArrayList<Stroke> strokes) {
            this.file = file;
            this.strokes = strokes;
        }
    }

    final int id;
    final Uri uri;
    String name = "";
    String mime = "image/jpeg";
    /** private copy of the original; null until loaded */
    File orig;
    String loadError;

    final ArrayList<Version> versions = new ArrayList<>();
    final ArrayList<Stroke> strokes = new ArrayList<>();
    int state = IDLE;
    String error, progress;
    /** what is being done, for the status line: «Убираю», «Улучшаю»… */
    String task = "Убираю";
    Bitmap thumb;

    /** MediaStore entry of the saved result; touched on the worker thread only */
    Uri saved;

    Item(int id, Uri uri) {
        this.id = id;
        this.uri = uri;
    }

    File current() {
        return versions.isEmpty() ? orig : versions.get(versions.size() - 1).file;
    }

    boolean busy() {
        return state == QUEUED || state == WORKING;
    }

    boolean png() {
        return "image/png".equals(mime);
    }

    String outName() {
        String base = name == null || name.isEmpty() ? "photo_" + id : name;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        return base + "_clean" + (png() ? ".png" : ".jpg");
    }
}
