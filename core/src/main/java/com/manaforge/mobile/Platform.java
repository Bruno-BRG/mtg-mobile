package com.manaforge.mobile;

import com.manaforge.mobile.server.LocalServer;
import com.manaforge.mobile.store.JdbcDriver;
import com.manaforge.mobile.store.SqlDriver;

import java.io.File;
import java.io.IOException;

/** What differs between the Android app and the desktop runner. */
public interface Platform {

    /** The app's private folder for databases, images and Forge's rules. */
    File dataDir();

    /** Forge's folder (the one that holds res/), ready to read. */
    File forgeDir();

    /**
     * Writes the card catalog shipped with the app to this file, once, before the first start. The phone streams the
     * APK's asset straight here instead of copying it out twice.
     */
    void installBundledCatalog(File target) throws IOException;

    LocalServer.WebRoot webRoot();

    String appVersionName();

    int appVersionCode();

    /** A name for this device in messages ("Aparelho de …" uses the player's name; this is the model). */
    String deviceName();

    /** Hands a downloaded and checked app file to the system installer. */
    void installUpdate(File apk) throws Exception;

    /** True when the device has a network (it may still not reach the server). */
    boolean hasNetwork();

    /** Calls back whenever the device's network comes, goes or changes. The desktop runner has no such signal. */
    default void watchNetwork(Runnable changed) {}

    /** Whether the device shows the app's "your turn" notifications. The desktop runner has none. */
    default boolean turnAlertsAllowed() {
        return false;
    }

    /** Asks the person to allow them, waits for the answer and says whether they are allowed now. */
    default boolean askForTurnAlerts() throws InterruptedException {
        return false;
    }

    /** A match is open on this page of the app: keep it connected when the app leaves the screen. */
    default void watchMatch(String path) {}

    default void stopWatchingMatch() {}

    /** Says that the table waits, unless the app is on screen. A tap opens the page. */
    default void showTurnAlert(String title, String text, String path) {}

    default void clearTurnAlert() {}

    /** Whether the ManaForge that came before this one, under another package name, is still installed. */
    default boolean oldAppInstalled() {
        return false;
    }

    /**
     * Opens the old app and keeps this one running behind it: Android stops an app that is not on screen, and both
     * have to run while the images are copied. Called again to go on with a copy that waits.
     */
    default void openOldApp() {}

    /** The copy is over: done with all images, or stopped. */
    default void oldAppCopied(boolean done) {}

    /** Opens Android's own question whether to uninstall the old app. */
    default void uninstallOldApp() {}

    /** Opens a SQLite file. Android overrides this with the system SQLite. */
    default SqlDriver openDatabase(File file) {
        return new JdbcDriver(file);
    }
}
