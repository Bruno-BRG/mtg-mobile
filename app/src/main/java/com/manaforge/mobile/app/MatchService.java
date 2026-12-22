package com.manaforge.mobile.app;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.concurrent.TimeUnit;

/**
 * Keeps the app running while a match is open and the app is not on screen, so the page still hears the match and can
 * say that the table waits (see TurnAlerts). It stops when the app comes back, when the match ends, when the person
 * swipes the app away, and by itself after a while, so a forgotten match does not drain the battery.
 */
public final class MatchService extends Service {

    private static final long LONGEST_MS = TimeUnit.MINUTES.toMillis(30);

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable giveUp = this::stopSelf;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(TurnAlerts.WATCH_ID, ((ManaForgeApplication) getApplication()).turnAlerts().watching());
        main.removeCallbacks(giveUp);
        main.postDelayed(giveUp, LONGEST_MS);
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        stopSelf();
    }

    @Override
    public void onDestroy() {
        main.removeCallbacks(giveUp);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
