package com.manaforge.mobile.app;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;

import androidx.core.content.FileProvider;

import com.manaforge.mobile.Platform;
import com.manaforge.mobile.server.LocalServer;
import com.manaforge.mobile.util.Io;

import com.manaforge.mobile.store.SqlDriver;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Optional;

/** The phone side of the app: files, the APK's assets, the network state and the system installer. */
final class AndroidPlatform implements Platform {

    /** ManaForge up to 1.0.11, signed with a key that is gone. This app cannot replace it, only sit beside it. */
    private static final String OLD_APP = "com.manaforge.mobile";

    private final Context context;
    private final File forgeDir;
    private final TurnAlerts turnAlerts;

    AndroidPlatform(Context context, File forgeDir, TurnAlerts turnAlerts) {
        this.context = context.getApplicationContext();
        this.forgeDir = forgeDir;
        this.turnAlerts = turnAlerts;
        // Earlier versions copied the catalog to the cache and then to files; drop that 27 MB leftover.
        File stale = new File(this.context.getCacheDir(), "catalog-bundled.sqlite");
        if (stale.isFile()) {
            stale.delete();
        }
    }

    @Override
    public File dataDir() {
        return context.getFilesDir();
    }

    @Override
    public File forgeDir() {
        return forgeDir;
    }

    /** Streams the catalog shipped in the APK to its final file, once, instead of copying it out to the cache first. */
    @Override
    public void installBundledCatalog(File target) throws IOException {
        target.getAbsoluteFile().getParentFile().mkdirs();
        try (InputStream in = context.getAssets().open("catalog.sqlite");
                OutputStream out = new BufferedOutputStream(new FileOutputStream(target), 1 << 16)) {
            Io.copy(in, out);
        } catch (IOException e) {
            throw new IllegalStateException("The APK has no card catalog.", e);
        }
    }

    @Override
    public LocalServer.WebRoot webRoot() {
        return path -> {
            try {
                return Optional.of(context.getAssets().open("web/" + path));
            } catch (FileNotFoundException e) {
                return Optional.empty();
            }
        };
    }

    @Override
    public String appVersionName() {
        return packageInfo().versionName;
    }

    @Override
    public int appVersionCode() {
        return (int) (Build.VERSION.SDK_INT >= 28 ? packageInfo().getLongVersionCode() : packageInfo().versionCode);
    }

    @Override
    public String deviceName() {
        return Build.MANUFACTURER + " " + Build.MODEL;
    }

    /** Opens the system installer on the verified file. Android asks the person to confirm; nothing installs silently. */
    @Override
    public void installUpdate(File apk) {
        Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".updates", apk);
        Intent install = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(install);
    }

    @Override
    public boolean hasNetwork() {
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(connectivity.getActiveNetwork());
        return capabilities != null && capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    @Override
    public void watchNetwork(Runnable changed) {
        ConnectivityManager connectivity = context.getSystemService(ConnectivityManager.class);
        connectivity.registerDefaultNetworkCallback(new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                changed.run();
            }

            @Override
            public void onLost(Network network) {
                changed.run();
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                changed.run();
            }
        });
    }

    @Override
    public boolean turnAlertsAllowed() {
        return turnAlerts.allowed();
    }

    @Override
    public boolean askForTurnAlerts() throws InterruptedException {
        return turnAlerts.ask();
    }

    @Override
    public void watchMatch(String path) {
        turnAlerts.watch(path);
    }

    @Override
    public void stopWatchingMatch() {
        turnAlerts.stopWatching();
    }

    @Override
    public void showTurnAlert(String title, String text, String path) {
        turnAlerts.show(title, text, path);
    }

    @Override
    public void clearTurnAlert() {
        turnAlerts.clear();
    }

    @Override
    public boolean oldAppInstalled() {
        return openOldAppIntent() != null;
    }

    private Intent openOldAppIntent() {
        return context.getPackageManager().getLaunchIntentForPackage(OLD_APP);
    }

    @Override
    public void openOldApp() {
        Intent open = openOldAppIntent();
        if (open == null) {
            return;
        }
        // The service first: Android lets one start only while this app is on screen.
        context.startForegroundService(new Intent(context, ImportService.class));
        context.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Override
    public void oldAppCopied(boolean done) {
        ImportService.ended(context, done);
    }

    @Override
    public void uninstallOldApp() {
        context.startActivity(new Intent(Intent.ACTION_DELETE, Uri.fromParts("package", OLD_APP, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @Override
    public SqlDriver openDatabase(File file) {
        return new AndroidSqlDriver(file);
    }

    private PackageInfo packageInfo() {
        try {
            return context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalStateException(e);
        }
    }
}
