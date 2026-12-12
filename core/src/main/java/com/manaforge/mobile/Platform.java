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

    /** Opens a SQLite file. Android overrides this with the system SQLite. */
    default SqlDriver openDatabase(File file) {
        return new JdbcDriver(file);
    }
}
