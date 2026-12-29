package app.clean.photos;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Updates from the GitHub releases of the app's repository. Android itself checks that the
 * downloaded APK is signed with the same key as the installed app and asks before installing.
 * This is the only thing in the app that uses the network.
 */
final class Updater {
    static final String REPO = "fralloger/chistka";
    private static final String LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";

    static final class Release {
        final String version, url;
        final long size;

        Release(String version, String url, long size) {
            this.version = version;
            this.url = url;
            this.size = size;
        }
    }

    static volatile boolean busy;
    static volatile int percent;
    static volatile String version = "";

    private Updater() {}

    static String installed(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** Asks GitHub; null if this already is the latest version. Blocks. */
    static Release check(Context c) throws Exception {
        HttpURLConnection conn = open(LATEST);
        String body;
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int r;
            while ((r = in.read(b)) > 0) buf.write(b, 0, r);
            body = new String(buf.toByteArray(), StandardCharsets.UTF_8);
        }
        JSONObject rel = new JSONObject(body);
        String v = rel.getString("tag_name").replaceFirst("^v", "");
        if (!isNewer(v, installed(c))) return null;
        JSONArray assets = rel.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject a = assets.getJSONObject(i);
            if (a.getString("name").endsWith(".apk"))
                return new Release(v, a.getString("browser_download_url"), a.optLong("size", -1));
        }
        return null;
    }

    /** Main thread: download in the background (kept alive by WorkService), then install. */
    static void start(Context ctx, final Release r) {
        if (busy) return;
        final Context app = ctx.getApplicationContext();
        busy = true;
        percent = 0;
        version = r.version;
        WorkService.sync(app);
        new Thread(() -> {
            String err = null;
            try {
                install(app, r);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fe = err;
            Session.main.post(() -> {
                busy = false;
                WorkService.sync(app);
                if (fe != null) Toast.makeText(app, "Обновление не скачалось: " + fe, Toast.LENGTH_LONG).show();
            });
        }, "update").start();
    }

    private static void install(final Context c, Release r) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        if (r.size > 0) params.setSize(r.size);
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            HttpURLConnection conn = open(r.url);
            long total = r.size > 0 ? r.size : conn.getContentLengthLong();
            try (InputStream in = conn.getInputStream(); OutputStream out = session.openWrite("update.apk", 0, total)) {
                byte[] buf = new byte[1 << 16];
                long done = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    int p = total > 0 ? (int) (done * 100 / total) : 0;
                    if (p != percent) {
                        percent = p;
                        Session.main.post(() -> WorkService.sync(c));
                    }
                }
                session.fsync(out);
            }
            // mutable: the system puts the result into this intent
            PendingIntent result = PendingIntent.getBroadcast(c, id, new Intent(c, UpdateReceiver.class),
                    PendingIntent.FLAG_MUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            session.commit(result.getIntentSender());
        } catch (IOException | RuntimeException e) {
            installer.abandonSession(id);
            throw e;
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15_000);
        conn.setReadTimeout(30_000);
        conn.setRequestProperty("User-Agent", "chistka-android");
        if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + conn.getResponseCode());
        return conn;
    }

    /** "1.10" is newer than "1.9". */
    static boolean isNewer(String candidate, String current) {
        String[] a = candidate.split("\\."), b = current.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = part(a, i), y = part(b, i);
            if (x != y) return x > y;
        }
        return false;
    }

    private static int part(String[] p, int i) {
        if (i >= p.length) return 0;
        try {
            return Integer.parseInt(p[i].trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
