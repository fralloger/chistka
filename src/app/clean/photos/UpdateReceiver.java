package app.clean.photos;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/** The system installer's answers during an update. */
public class UpdateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @SuppressWarnings("deprecation")
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (Session.visible) {
                context.startActivity(confirm);
            } else {
                // Android does not let a background app open the installer: ask via a notification
                WorkService.channels(context);
                PendingIntent pi = PendingIntent.getActivity(context, 1, confirm,
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                Notification n = new Notification.Builder(context, WorkService.CH_DONE)
                        .setSmallIcon(R.drawable.ic_notify)
                        .setContentTitle("Обновление скачано")
                        .setContentText("Нажми, чтобы установить версию " + Updater.version)
                        .setAutoCancel(true)
                        .setContentIntent(pi)
                        .build();
                context.getSystemService(NotificationManager.class).notify(WorkService.ID_UPDATE, n);
            }
        } else if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
            Toast.makeText(context, "Не получилось установить обновление: "
                    + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE), Toast.LENGTH_LONG).show();
        }
    }
}
