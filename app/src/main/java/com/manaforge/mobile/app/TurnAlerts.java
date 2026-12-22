package com.manaforge.mobile.app;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import java.lang.ref.WeakReference;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Tells the player that the table waits for them while the app is not on screen. The page decides when (it holds the
 * match's stream); this class owns the notifications, their permission and the service that keeps the page running in
 * the background while a match is open.
 */
final class TurnAlerts {

    static final int WATCH_ID = 1;
    static final int PERMISSION_REQUEST = 7;
    private static final int TURN_ID = 2;
    private static final String TURN_CHANNEL = "turn";
    private static final String WATCH_CHANNEL = "match";
    /** The page waits for the answer on one of the phone server's threads, so a dialog left open gives up. */
    private static final long PERMISSION_WAIT_SECONDS = 60;

    private final Context context;
    private final NotificationManager notifications;
    /** The screen while it is visible; the permission dialog needs it, and nothing is shown over it. */
    private volatile WeakReference<Activity> screen = new WeakReference<>(null);
    /** The page of the match to keep connected in the background; null while no match is open. */
    private volatile String watchedPath;
    private CompletableFuture<Boolean> asking;

    TurnAlerts(Context context) {
        this.context = context;
        notifications = context.getSystemService(NotificationManager.class);
        var turn = new NotificationChannel(TURN_CHANNEL, "Your turn", NotificationManager.IMPORTANCE_HIGH);
        turn.setDescription("The table waits for you while ManaForge is not on screen.");
        turn.enableVibration(true);
        notifications.createNotificationChannel(turn);
        var watch = new NotificationChannel(WATCH_CHANNEL, "Match in progress", NotificationManager.IMPORTANCE_LOW);
        watch.setDescription("Keeps the match connected while ManaForge is not on screen.");
        watch.setShowBadge(false);
        notifications.createNotificationChannel(watch);
    }

    boolean allowed() {
        return notifications.areNotificationsEnabled();
    }

    /** Asks the person for the permission when Android wants one, and waits for the answer. Never on the main thread. */
    boolean ask() throws InterruptedException {
        Activity activity = screen.get();
        if (allowed() || Build.VERSION.SDK_INT < 33 || activity == null
                || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED) {
            return allowed();
        }
        CompletableFuture<Boolean> answer;
        synchronized (this) {
            if (asking == null || asking.isDone()) {
                asking = new CompletableFuture<>();
                activity.runOnUiThread(() -> activity.requestPermissions(
                        new String[] {Manifest.permission.POST_NOTIFICATIONS}, PERMISSION_REQUEST));
            }
            answer = asking;
        }
        try {
            answer.get(PERMISSION_WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException | TimeoutException unanswered) {
            // Nobody answered: what the system says now stands.
        }
        return allowed();
    }

    synchronized void answered() {
        if (asking != null) {
            asking.complete(true);
        }
    }

    void watch(String path) {
        watchedPath = path;
    }

    void stopWatching() {
        watchedPath = null;
        clear();
        context.stopService(new Intent(context, MatchService.class));
    }

    /** The app came to the screen: it needs neither the alert nor the service. */
    void onScreen(Activity activity) {
        screen = new WeakReference<>(activity);
        clear();
        context.stopService(new Intent(context, MatchService.class));
    }

    /** The app left the screen. With a match open and the alerts allowed, the service keeps the page connected. */
    void offScreen() {
        screen = new WeakReference<>(null);
        if (watchedPath == null || !allowed()) {
            return;
        }
        try {
            context.startForegroundService(new Intent(context, MatchService.class));
        } catch (IllegalStateException refused) {
            // Android did not let a service start now. The match goes on; the alert comes only while the page still runs.
            Log.w(ManaForgeApplication.TAG, "The match is not kept in the background", refused);
        }
    }

    void show(String title, String text, String path) {
        if (screen.get() != null || !allowed()) {
            return;
        }
        notifications.notify(TURN_ID, new Notification.Builder(context, TURN_CHANNEL)
                .setSmallIcon(R.drawable.ic_turn)
                .setContentTitle(title)
                .setContentText(text)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setAutoCancel(true)
                .setContentIntent(open(path))
                .build());
    }

    void clear() {
        notifications.cancel(TURN_ID);
    }

    Notification watching() {
        String path = watchedPath;
        return new Notification.Builder(context, WATCH_CHANNEL)
                .setSmallIcon(R.drawable.ic_turn)
                .setContentTitle("Match in progress")
                .setContentText("ManaForge tells you when the table waits for you.")
                .setOngoing(true)
                .setContentIntent(open(path == null ? "/" : path))
                .build();
    }

    private PendingIntent open(String path) {
        var intent = new Intent(context, MainActivity.class)
                .putExtra("path", path)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivity(context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
}
