package com.manaforge.mobile.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.widget.Toast;

import com.manaforge.mobile.images.ImageImporter;

import java.util.Locale;

/**
 * Keeps this app running behind the old one while the card images are copied (see ImageImporter), and shows how far
 * the copy is over the old app's screen. It ends with the copy.
 */
public final class ImportService extends Service {

    private static final int PROGRESS_ID = 3;
    private static final int ENDED_ID = 4;
    private static final String CHANNEL = "import";
    private static final long REFRESH_MS = 1_500;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::refresh;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        notifications(this).cancel(ENDED_ID);
        startForeground(PROGRESS_ID, progress(this));
        main.removeCallbacks(refresh);
        main.postDelayed(refresh, REFRESH_MS);
        return START_NOT_STICKY;
    }

    private void refresh() {
        ImageImporter importer = importer(this);
        if (importer == null || !importer.running()) {
            stopSelf();
            return;
        }
        notifications(this).notify(PROGRESS_ID, progress(this));
        main.postDelayed(refresh, REFRESH_MS);
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(refresh);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    /** Says that the copy is over: the old app is on screen then, not this one. */
    static void ended(Context context, boolean done) {
        String text = done
                ? say("Images copied. Go back to the new ManaForge.", "Imagens copiadas. Volte ao ManaForge novo.")
                : say("The copy of the images stopped. Open the new ManaForge to go on.",
                        "A cópia das imagens parou. Abra o ManaForge novo para continuar.");
        new Handler(Looper.getMainLooper()).post(() -> {
            context.stopService(new Intent(context, ImportService.class));
            Toast.makeText(context, text, Toast.LENGTH_LONG).show();
            notifications(context).notify(ENDED_ID, builder(context).setContentTitle(text).setAutoCancel(true).build());
        });
    }

    private static Notification progress(Context context) {
        ImageImporter importer = importer(context);
        ImageImporter.Progress now = importer == null ? null : importer.progress();
        boolean waiting = now == null || !"running".equals(now.state()) || now.totalBytes() == 0;
        int percent = waiting ? 0 : (int) Math.min(100, 100 * now.bytes() / now.totalBytes());
        return builder(context)
                .setContentTitle(say("Copying the card images", "Copiando as imagens dos cards"))
                .setContentText(waiting
                        ? say("Waiting for the old ManaForge. Leave it on the screen.",
                                "Esperando o ManaForge antigo. Deixe ele na tela.")
                        : now.images() + say(" images. Leave the old ManaForge on the screen.",
                                " imagens. Deixe o ManaForge antigo na tela."))
                .setProgress(100, percent, waiting)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }

    private static Notification.Builder builder(Context context) {
        var channel = new NotificationChannel(CHANNEL, say("Copy of the card images", "Cópia das imagens dos cards"),
                NotificationManager.IMPORTANCE_DEFAULT);
        channel.setSound(null, null);
        notifications(context).createNotificationChannel(channel);
        var open = PendingIntent.getActivity(context, 1,
                new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_turn).setContentIntent(open);
    }

    private static ImageImporter importer(Context context) {
        var app = ((ManaForgeApplication) context.getApplicationContext()).app();
        return app.isDone() && !app.isCompletedExceptionally() ? app.join().importer() : null;
    }

    private static NotificationManager notifications(Context context) {
        return context.getSystemService(NotificationManager.class);
    }

    private static String say(String english, String portuguese) {
        return Locale.getDefault().getLanguage().equals("pt") ? portuguese : english;
    }
}
