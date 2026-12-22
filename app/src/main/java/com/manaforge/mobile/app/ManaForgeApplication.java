package com.manaforge.mobile.app;

import android.app.Application;
import android.util.Log;

import com.manaforge.mobile.ForgeRevision;
import com.manaforge.mobile.MobileApp;

import java.util.concurrent.CompletableFuture;

/**
 * Holds the one MobileApp of the process. It starts with the process, off the main thread: the first start extracts
 * Forge's rules and copies the card catalog, later starts only open the files. Forge then loads its card database
 * in the background while the lobby is already usable.
 */
public final class ManaForgeApplication extends Application {

    static final String TAG = "ManaForge";

    private final CompletableFuture<MobileApp> app = new CompletableFuture<>();
    private volatile String stage = "Starting…";
    private TurnAlerts turnAlerts;

    @Override
    public void onCreate() {
        super.onCreate();
        turnAlerts = new TurnAlerts(this);
        new Thread(null, () -> {
            try {
                long began = System.nanoTime();
                var forgeDir = ForgeAssets.ensure(this, message -> stage = message);
                stage = "Opening your decks…";
                var started = new MobileApp(new AndroidPlatform(this, forgeDir, turnAlerts), ForgeRevision.current());
                Log.i(TAG, "Ready on " + started.url() + " in " + (System.nanoTime() - began) / 1_000_000 + " ms");
                app.complete(started);
            } catch (Throwable failure) {
                Log.e(TAG, "Could not start", failure);
                app.completeExceptionally(failure);
            }
        }, "mobile-start", 16L << 20).start();
    }

    CompletableFuture<MobileApp> app() {
        return app;
    }

    TurnAlerts turnAlerts() {
        return turnAlerts;
    }

    String stage() {
        return stage;
    }
}
