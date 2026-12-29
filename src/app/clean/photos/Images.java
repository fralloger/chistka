package app.clean.photos;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Decoding with EXIF orientation applied, saving to the gallery. */
final class Images {
    static final int DISPLAY = 2560, THUMB = 256;
    /** full-size decode limit; a 50 MP photo is halved to stay within the app's memory */
    static final long MAX_PIXELS = 26_000_000L;
    static final String FOLDER = Environment.DIRECTORY_PICTURES + "/Clean";

    private Images() {}

    /** Copies a shared image into the app's cache. meta[0] = display name, meta[1] = mime. */
    static File copyToCache(Context c, Uri uri, File dir, String base, String[] meta) throws IOException {
        ContentResolver cr = c.getContentResolver();
        String mime = cr.getType(uri);
        String name = null;
        try (Cursor q = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst()) name = q.getString(0);
        } catch (Exception ignored) {
        }
        if (name == null) name = uri.getLastPathSegment();
        if (mime == null) mime = "image/jpeg";
        String ext = mime.equals("image/png") ? ".png" : mime.equals("image/webp") ? ".webp"
                : mime.contains("hei") ? ".heic" : ".jpg";
        File f = new File(dir, base + ext);
        try (InputStream in = cr.openInputStream(uri); OutputStream out = new FileOutputStream(f)) {
            if (in == null) throw new IOException("нет доступа к файлу");
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        }
        meta[0] = name;
        meta[1] = mime;
        return f;
    }

    static int orientation(File f) {
        try {
            return new ExifInterface(f.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
        } catch (Exception e) {
            return 1;
        }
    }

    /** Preview-size decode: the longer side at most maxSide (power-of-two sampling). */
    static Bitmap decode(File f, int maxSide) throws IOException {
        return decode(f, maxSide, MAX_PIXELS);
    }

    /** Full-size mutable decode for processing. */
    static Bitmap decodeFull(File f) throws IOException {
        return decode(f, 0, MAX_PIXELS);
    }

    private static Bitmap decode(File f, int maxSide, long maxPixels) throws IOException {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getPath(), o);
        if (o.outWidth > 0 && o.outHeight > 0) {
            int s = sample(o.outWidth, o.outHeight, maxSide, maxPixels);
            BitmapFactory.Options d = new BitmapFactory.Options();
            d.inSampleSize = s;
            d.inPreferredConfig = Bitmap.Config.ARGB_8888;
            d.inMutable = true;
            Bitmap b = BitmapFactory.decodeFile(f.getPath(), d);
            if (b != null) return orient(b, orientation(f));
        }
        // formats BitmapFactory does not know: ImageDecoder applies the orientation itself
        Bitmap b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(f), (dec, info, src) -> {
            dec.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
            dec.setMutableRequired(true);
            int s = sample(info.getSize().getWidth(), info.getSize().getHeight(), maxSide, maxPixels);
            if (s > 1) dec.setTargetSampleSize(s);
        });
        if (b.getConfig() != Bitmap.Config.ARGB_8888 || !b.isMutable()) {
            Bitmap c = b.copy(Bitmap.Config.ARGB_8888, true);
            b.recycle();
            b = c;
        }
        return b;
    }

    private static int sample(int w, int h, int maxSide, long maxPixels) {
        int s = 1;
        while ((maxSide > 0 && Math.max(w, h) / s > maxSide) || (long) (w / s) * (h / s) > maxPixels) s *= 2;
        return s;
    }

    /** Same transforms as PIL's ImageOps.exif_transpose. */
    static Bitmap orient(Bitmap b, int o) {
        if (o <= 1 || o > 8) return b;
        Matrix m = new Matrix();
        switch (o) {
            case 2: m.postScale(-1, 1); break;
            case 3: m.postRotate(180); break;
            case 4: m.postScale(1, -1); break;
            case 5: m.postRotate(90); m.postScale(-1, 1); break;
            case 6: m.postRotate(90); break;
            case 7: m.postRotate(-90); m.postScale(-1, 1); break;
            case 8: m.postRotate(-90); break;
        }
        Bitmap r = Bitmap.createBitmap(b, 0, 0, b.getWidth(), b.getHeight(), m, true);
        if (r != b) b.recycle();
        if (!r.isMutable() || r.getConfig() != Bitmap.Config.ARGB_8888) {
            Bitmap c = r.copy(Bitmap.Config.ARGB_8888, true);
            r.recycle();
            r = c;
        }
        return r;
    }

    private static final String[] EXIF_TAGS = {
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
            ExifInterface.TAG_SUBSEC_TIME, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
            ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_ISO_SPEED_RATINGS,
            ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM,
            ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_FLASH,
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
            ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF,
            ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP,
    };

    /** Keeps date, camera and place of the original so the gallery sorts the copy next to it. */
    static void copyExif(File from, File to) {
        try {
            ExifInterface a = new ExifInterface(from.getPath());
            ExifInterface b = new ExifInterface(to.getPath());
            for (String t : EXIF_TAGS) {
                String v = a.getAttribute(t);
                if (v != null) b.setAttribute(t, v);
            }
            b.setAttribute(ExifInterface.TAG_ORIENTATION, "1");
            b.saveAttributes();
        } catch (Exception ignored) {
        }
    }

    /** Writes the file to Pictures/Clean; reuses {@code existing} when it is still ours. */
    static Uri save(Context c, File file, String mime, String name, Uri existing) throws IOException {
        ContentResolver cr = c.getContentResolver();
        if (existing != null) {
            try (OutputStream out = cr.openOutputStream(existing, "wt")) {
                if (out != null) {
                    copy(file, out);
                    return existing;
                }
            } catch (Exception ignored) {
                // deleted from the gallery meanwhile: make a new one
            }
        }
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri u = cr.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v);
        if (u == null) throw new IOException("галерея не дала создать файл");
        try (OutputStream out = cr.openOutputStream(u)) {
            if (out == null) throw new IOException("галерея не дала записать файл");
            copy(file, out);
        } catch (IOException e) {
            cr.delete(u, null, null);
            throw e;
        }
        v.clear();
        v.put(MediaStore.MediaColumns.IS_PENDING, 0);
        cr.update(u, v, null, null);
        return u;
    }

    static void delete(Context c, Uri u) {
        try {
            c.getContentResolver().delete(u, null, null);
        } catch (Exception ignored) {
        }
    }

    private static void copy(File f, OutputStream out) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
        }
    }
}
