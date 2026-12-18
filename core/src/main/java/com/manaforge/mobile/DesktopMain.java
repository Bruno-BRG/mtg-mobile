package com.manaforge.mobile;

import com.manaforge.mobile.server.LocalServer;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * The phone's software on a desktop JVM: the same local server, engine and stores, with the web UI from a folder.
 * Used to try the app in a browser at phone and tablet sizes, and by the tests.
 *
 * ./gradlew :core:run --args="<data dir> <web dist dir> [server url]"
 */
public final class DesktopMain {

    private DesktopMain() {}

    public static Platform platform(File data, File forgeDir, File catalog, File web) {
        return new Platform() {
            @Override
            public File dataDir() {
                return data;
            }

            @Override
            public File forgeDir() {
                return forgeDir;
            }

            @Override
            public void installBundledCatalog(File target) throws IOException {
                Files.copy(catalog.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }

            @Override
            public LocalServer.WebRoot webRoot() {
                return path -> {
                    File file = new File(web, path);
                    return file.isFile() ? Optional.of((InputStream) new FileInputStream(file)) : Optional.empty();
                };
            }

            @Override
            public String appVersionName() {
                return "desktop";
            }

            @Override
            public int appVersionCode() {
                return Integer.parseInt(System.getProperty("manaforge.versionCode", "1"));
            }

            @Override
            public String deviceName() {
                return "PC";
            }

            @Override
            public void installUpdate(File apk) {
                System.out.println("Update downloaded and verified: " + apk);
            }

            @Override
            public boolean hasNetwork() {
                return true;
            }
        };
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        File data = new File(args.length > 0 ? args[0] : "build/desktop-data");
        File web = new File(args.length > 1 ? args[1] : "../mtg/dist");
        File forge = new File(System.getProperty("manaforge.forge.dir", "../mtg/forge/forge-gui"));
        File catalog = new File(System.getProperty("manaforge.catalog", "../mtg/import/database.sqlite"));
        MobileApp app = new MobileApp(platform(data, forge, catalog, web), ForgeRevision.current());
        if (args.length > 2) {
            app.setServerUrl(args[2]);
        }
        System.out.println("ManaForge Mobile on " + app.url() + " (" + (app.online().isPresent() ? "online" : "offline") + ")");
        Runtime.getRuntime().addShutdownHook(new Thread(app::close));
        Thread.currentThread().join();
    }
}
