package app.clean.photos;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * Keeps the app alive while photos are being cleaned or an update is downloading, so the work
 * goes on with the app in the background or the screen off; shows the progress in the shade.
 */
public final class WorkService extends Service {
    static final String CH_WORK = "work", CH_DONE = "done";
    static final int ID_WORK = 1, ID_DONE = 2, ID_UPDATE = 3;

    private static WorkService running;
    private static boolean starting;
    private PowerManager.WakeLock lock;

    /** Main thread: start, refresh or stop the service to match the work there is. */
    static void sync(Context c) {
        boolean work = Session.activeJobs() > 0 || Updater.busy;
        if (work) {
            if (running != null) running.refresh();
            else if (!starting) {
                starting = true;
                try {
                    c.startForegroundService(new Intent(c, WorkService.class));
                } catch (Exception e) {
                    starting = false;   // not allowed right now: the work still runs while the app is open
                }
            }
        } else if (running != null) {
            running.finish();
        }
    }

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel work = new NotificationChannel(CH_WORK, "Обработка", NotificationManager.IMPORTANCE_LOW);
        work.setShowBadge(false);
        nm.createNotificationChannel(work);
        nm.createNotificationChannel(new NotificationChannel(CH_DONE, "Готово и обновления", NotificationManager.IMPORTANCE_DEFAULT));
    }

    static PendingIntent openApp(Context c) {
        Intent i = new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = this;
        starting = false;
        channels(this);
        startForeground(ID_WORK, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        PowerManager pm = getSystemService(PowerManager.class);
        lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "chistka:work");
        lock.setReferenceCounted(false);
        lock.acquire(3 * 60 * 60 * 1000L);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // every startForegroundService() must be answered with startForeground(), even when the
        // service was just told to stop and a new job came in meanwhile
        running = this;
        starting = false;
        startForeground(ID_WORK, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        if (lock != null && !lock.isHeld()) lock.acquire(3 * 60 * 60 * 1000L);
        if (Session.activeJobs() == 0 && !Updater.busy) finish();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
        if (lock != null && lock.isHeld()) lock.release();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void refresh() {
        getSystemService(NotificationManager.class).notify(ID_WORK, build());
    }

    private Notification build() {
        Notification.Builder b = new Notification.Builder(this, CH_WORK)
                .setSmallIcon(R.drawable.ic_notify)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp(this));
        int jobs = Session.activeJobs();
        if (jobs > 0) {
            Item w = Session.working();
            b.setContentTitle(w != null && w.task != null ? w.task + " фото" : "Обработка фото");
            Item cur = Session.working();
            String text = jobs == 1 ? "Осталось 1 фото" : "Осталось фото: " + jobs;
            if (cur != null && cur.progress != null) text += " · часть " + cur.progress;
            b.setContentText(text).setProgress(0, 0, true);
        } else if (Updater.busy) {
            b.setContentTitle("Скачиваю обновление " + Updater.version)
                    .setContentText(Updater.percent + " %")
                    .setProgress(100, Updater.percent, Updater.percent <= 0);
        } else {
            b.setContentTitle("Чистка");
        }
        return b.build();
    }

    private void finish() {
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
        running = null;
        int done = Session.takeDoneCount();
        if (done > 0 && !Session.visible) {
            Notification n = new Notification.Builder(this, CH_DONE)
                    .setSmallIcon(R.drawable.ic_notify)
                    .setContentTitle("Готово: " + done + " фото")
                    .setContentText("Сохранено в Pictures/Clean")
                    .setAutoCancel(true)
                    .setContentIntent(openApp(this))
                    .build();
            getSystemService(NotificationManager.class).notify(ID_DONE, n);
        }
    }
}
