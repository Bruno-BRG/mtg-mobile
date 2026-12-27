package com.manaforge.mobile;

import com.manaforge.engine.api.EngineCatalog;
import com.manaforge.engine.api.MatchEngine;
import com.manaforge.engine.internal.MobileEngines;
import com.manaforge.mobile.images.ImageCache;
import com.manaforge.mobile.images.ImageDownloader;
import com.manaforge.mobile.images.ImageImporter;
import com.manaforge.mobile.server.LocalServer;
import com.manaforge.mobile.server.MobileApi;
import com.manaforge.mobile.server.OfflineApi;
import com.manaforge.mobile.server.RemoteProxy;
import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.store.Db;
import com.manaforge.mobile.store.SqliteMatchJournal;
import com.manaforge.mobile.sync.AliasUpdater;
import com.manaforge.mobile.sync.CatalogUpdater;
import com.manaforge.mobile.sync.RemoteClient;
import com.manaforge.mobile.sync.SyncService;
import com.manaforge.mobile.sync.TokenUpdater;
import com.manaforge.mobile.sync.TranslationUpdater;
import com.manaforge.mobile.sync.UpdateChecker;

import java.io.File;
import java.io.IOException;
import java.net.BindException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Everything the phone runs, wired together: the stores, the engine (loading Forge in the background), the image
 * cache, sync, updates and the local HTTP server the web view talks to. One per process.
 *
 * Online or offline follows the connection: the app checks the server when the device's network changes, every few
 * seconds, and as soon as a request to the server cannot connect. A table made offline stays on the phone whatever
 * the mode, so a connection that comes back in the middle of an offline game does not take that game away.
 */
public final class MobileApp implements AutoCloseable {

    /**
     * The port the web view's origin uses. Fixed, so the UI's local storage (table preferences) survives restarts, and
     * not the old app's, so that both can run at once.
     */
    public static final int PORT = 48621;
    /** Where the ManaForge that came before answers, the com.manaforge.mobile package: its images are copied here. */
    private static final String OLD_APP = "http://127.0.0.1:48620";
    public static final String DEFAULT_SERVER = "https://manaforge.brunorocha.dev.br";
    private static final long WATCH_SECONDS = 15;
    /** How often the decks are brought in line with the account while the server is reachable. */
    private static final Duration SYNC_EVERY = Duration.ofMinutes(10);

    private final Platform platform;
    private final String forgeRevision;
    private final Db appDb;
    private final Db catalogDb;
    private final AppStore store;
    private final Catalog catalog;
    private final SqliteMatchJournal journal;
    private final MobileEngines engines;
    private final ImageCache imageCache;
    private final ImageDownloader images;
    private final ImageImporter importer;
    private final RemoteClient remote;
    private final UpdateChecker updates;
    private final SyncService sync;
    private final LocalServer server;
    private final ScheduledExecutorService watcher = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "mobile-watcher");
        thread.setDaemon(true);
        return thread;
    });

    private volatile RemoteProxy proxy;
    private volatile boolean online;
    private volatile boolean reachable;
    private volatile int missingAll = -1;
    private volatile long missingAllVersion = -1;
    private volatile String updateMessage;
    /** The session cookie last written to the store, so the watcher does not fsync the same value every 15 s. */
    private volatile String sessionCookie;
    private final ExecutorService syncer = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "mobile-sync");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean checkQueued = new AtomicBoolean();
    private volatile boolean preparing;
    private volatile String syncedCookie;
    private volatile Instant syncedAt = Instant.EPOCH;

    public MobileApp(Platform platform, String forgeRevision) throws IOException {
        this.platform = platform;
        this.forgeRevision = forgeRevision;
        File data = platform.dataDir();
        data.mkdirs();

        File catalogFile = new File(data, "catalog.db");
        if (!catalogFile.isFile()) {
            platform.installBundledCatalog(catalogFile);
        }
        appDb = new Db(platform.openDatabase(new File(data, "app.db")));
        catalogDb = new Db(platform.openDatabase(catalogFile));
        store = new AppStore(appDb);
        catalog = new Catalog(catalogDb);
        store.seedStarterDecks(catalog);
        journal = new SqliteMatchJournal(appDb);

        engines = new MobileEngines(platform.forgeDir().getAbsolutePath(), forgeRevision, journal, catalog);
        engines.startLoading();

        imageCache = new ImageCache(new File(data, "images"), catalog);
        images = new ImageDownloader(imageCache, this::translatedPrintings);
        importer = new ImageImporter(imageCache, System.getProperty("manaforge.oldApp", OLD_APP), data);

        proxy = new RemoteProxy(serverUrl());
        remote = new RemoteClient(this::serverUrl, () -> proxy.sessionCookie());
        updates = new UpdateChecker(remote, platform.appVersionCode());
        sync = new SyncService(store, remote, updates, new CatalogUpdater(catalog, store, remote),
                new TranslationUpdater(catalog, store, remote), new AliasUpdater(catalog, remote));
        sessionCookie = store.setting("session.cookie").orElse(null);
        if (sessionCookie != null) {
            proxy.rememberCookie(sessionCookie);
        }

        var offline = new OfflineApi(store, catalog, imageCache, engineAccess(), journal);
        var mobile = new MobileApi(this);
        server = startServer(offline, mobile);

        // The web view opens as soon as the app is built, in the mode the last check found, so a player who was online
        // does not see the page load offline and reload a moment later. The first reachability check, the
        // missing-image count and the token refresh run on the watcher thread after this returns and correct it.
        online = "auto".equals(preferredMode()) && platform.hasNetwork()
                && store.setting("last.online").map(Boolean::parseBoolean).orElse(false);
        watcher.scheduleWithFixedDelay(this::watch, WATCH_SECONDS, WATCH_SECONDS, TimeUnit.SECONDS);
        watcher.execute(this::watch);
        watcher.execute(this::countMissingImages);
        platform.watchNetwork(this::networkChanged);
    }

    /** The device's network came, went or changed: check the server now rather than at the next round. */
    public void networkChanged() {
        if (!platform.hasNetwork()) {
            connectionLost();
        }
        checkSoon();
    }

    /** One check a second after a burst of network callbacks or failed requests, not one per callback. */
    private void checkSoon() {
        if (checkQueued.compareAndSet(false, true)) {
            watcher.schedule(() -> {
                checkQueued.set(false);
                watch();
            }, 1, TimeUnit.SECONDS);
        }
    }

    /** A request to the server could not connect: play on the phone until the server answers again. */
    public void connectionLost() {
        reachable = false;
        online = false;
    }

    private LocalServer startServer(OfflineApi offline, MobileApi mobile) throws IOException {
        LocalServer.Mode mode = new LocalServer.Mode() {
            @Override
            public Optional<RemoteProxy> online() {
                return MobileApp.this.online();
            }

            @Override
            public void lost() {
                connectionLost();
                checkSoon();
            }

            @Override
            public RemoteProxy server() {
                return proxy;
            }

            @Override
            public void reached() {
                reachable = true;
                online = "auto".equals(preferredMode());
                checkSoon();
            }

            @Override
            public String serverUrl() {
                return MobileApp.this.serverUrl();
            }
        };
        try {
            LocalServer started = new LocalServer(PORT, offline, mobile, platform.webRoot(), mode);
            started.startServer();
            return started;
        } catch (BindException e) {
            // Another copy holds the port (a second desktop runner); take any free one.
            LocalServer started = new LocalServer(0, offline, mobile, platform.webRoot(), mode);
            started.startServer();
            return started;
        }
    }

    /**
     * Printed token cards come from Scryfall, not from the bundled catalog: fetched the first time there is a network,
     * then once a week. Without them a token is drawn instead of shown as its card.
     */
    private void refreshTokensWhenDue() {
        Instant last = store.setting("tokens.updated_at").map(Instant::parse).orElse(Instant.EPOCH);
        boolean due = catalog.tokenCount() == 0 || last.isBefore(Instant.now().minus(Duration.ofDays(7)));
        if (!due || !platform.hasNetwork()) {
            return;
        }
        try {
            int count = new TokenUpdater(catalog).refresh();
            store.setSetting("tokens.updated_at", Instant.now().toString());
            System.err.println("Token printings from Scryfall: " + count);
            countMissingImages();
        } catch (IOException e) {
            System.err.println("Token printings could not be read; next try in half a minute: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Every few seconds and on every network change: is the server there? Online follows the answer. Sync runs when
     * the server comes back, when the player signs in or out (the session cookie changes), and every ten minutes, so
     * the decks are on the phone before the connection goes. Fetches token cards when they are due.
     */
    private void watch() {
        boolean was = reachable;
        reachable = platform.hasNetwork() && proxy.reachable();
        online = "auto".equals(preferredMode()) && reachable;
        String lastOnline = Boolean.toString(online);
        if (!lastOnline.equals(store.setting("last.online").orElse(null))) {
            store.setSetting("last.online", lastOnline);
        }
        String cookie = proxy.sessionCookie();
        if (cookie != null && !cookie.equals(sessionCookie)) {
            store.setSetting("session.cookie", cookie);
            sessionCookie = cookie;
        }
        if (reachable && (!was || !Objects.equals(cookie, syncedCookie)
                || syncedAt.isBefore(Instant.now().minus(SYNC_EVERY)))) {
            syncNow();
        }
        refreshTokensWhenDue();
    }

    /** Sync has its own thread, so a long deck download never holds up the connection checks. */
    private void syncNow() {
        syncedCookie = proxy.sessionCookie();
        syncedAt = Instant.now();
        syncer.execute(() -> {
            sync.run();
            // Decks or the catalog may have changed, and images may have arrived since the last count.
            images.invalidateMissing();
            missingAllVersion = -1;
            countMissingImages();
        });
    }

    /** Counts what the image downloader still needs, one column per printing, and only when the catalog changed. */
    private void countMissingImages() {
        long version = catalog.version();
        if (missingAllVersion == version) {
            return;
        }
        missingAll = images.missing(catalog.allScryfallIds()).size() + images.missing(catalog.tokenIds()).size();
        missingAllVersion = version;
    }

    private OfflineApi.Engines engineAccess() {
        return new OfflineApi.Engines() {
            @Override
            public boolean ready() {
                return engines.ready();
            }

            @Override
            public MatchEngine engine() {
                return engines.engine();
            }

            @Override
            public EngineCatalog catalog() {
                return engines.catalog();
            }

            @Override
            public String forgeRevision() {
                return forgeRevision;
            }
        };
    }

    // Mode and server ----------------------------------------------------------------------------------------------

    public Optional<RemoteProxy> online() {
        return online ? Optional.of(proxy) : Optional.empty();
    }

    public String preferredMode() {
        return store.setting("mode").orElse("auto");
    }

    /** "auto" plays online whenever the server is reachable; "offline" always plays on the phone. */
    public void setPreferredMode(String mode) {
        store.setSetting("mode", "offline".equals(mode) ? "offline" : "auto");
        reachable = platform.hasNetwork() && proxy.reachable();
        online = "auto".equals(preferredMode()) && reachable;
    }

    public String serverUrl() {
        return store.setting("server.url").orElse(DEFAULT_SERVER);
    }

    public void setServerUrl(String url) {
        store.setSetting("server.url", url);
        String cookie = proxy.sessionCookie();
        proxy = new RemoteProxy(url);
        if (cookie != null) {
            proxy.rememberCookie(cookie);
        }
        setPreferredMode(preferredMode());
    }

    public boolean serverReachable() {
        return reachable;
    }

    // Offline play -------------------------------------------------------------------------------------------------

    /**
     * Gets the phone ready to play with no connection, in one go: a sync first when the server is there (the
     * account's decks and the community decks the bots play), then the images those decks and the tokens need, and
     * with scope offline-all every other card after them. Runs on the sync thread; answers at once.
     */
    public synchronized void prepareOffline(String scope, java.util.function.Supplier<java.util.Collection<String>> ids) {
        if (preparing) {
            return;
        }
        preparing = true;
        syncer.execute(() -> {
            try {
                if (reachable) {
                    syncedCookie = proxy.sessionCookie();
                    syncedAt = Instant.now();
                    sync.run();
                }
                countMissingImages();
                images.start(scope, ids);
            } finally {
                preparing = false;
            }
        });
    }

    private Map<String, String> translatedPrintings() {
        return catalog.translatedPrintings(store.setting(OfflineApi.CARD_LANGUAGE).orElse(""));
    }

    /** Copies the images of the old app on this phone, the decks' and the tokens' first. Answers at once. */
    public void importImages() {
        images.pause();
        importer.start(() -> List.of(store.deckScryfallIds(), catalog.tokenIds(), catalog.allScryfallIds()),
                this::translatedPrintings, () -> {
                    images.invalidateMissing();
                    missingAllVersion = -1;
                    countMissingImages();
                    platform.oldAppCopied("done".equals(importer.progress().state()));
                });
        platform.openOldApp();
    }

    /** True while prepareOffline syncs, before its downloads start. */
    public boolean preparing() {
        return preparing;
    }

    // Updates ------------------------------------------------------------------------------------------------------

    /** Checks, downloads and verifies the newest app, then hands it to the installer. */
    public void applyUpdate() throws IOException {
        UpdateChecker.Check check = updates.check();
        if (!check.available()) {
            updateMessage = check.message();
            return;
        }
        File apk = updates.download(check, new File(platform.dataDir(), "updates/manaforge-" + check.version() + ".apk"));
        try {
            platform.installUpdate(apk);
            updateMessage = "The installer is open for version " + check.version() + ".";
        } catch (Exception e) {
            updateMessage = "Could not open the installer: " + e.getMessage();
        }
    }

    public Optional<String> updateMessage() {
        return Optional.ofNullable(updateMessage);
    }

    // Parts --------------------------------------------------------------------------------------------------------

    public Platform platform() {
        return platform;
    }

    public AppStore store() {
        return store;
    }

    public Catalog catalog() {
        return catalog;
    }

    public MobileEngines engines() {
        return engines;
    }

    public ImageCache imageCache() {
        return imageCache;
    }

    public ImageDownloader images() {
        return images;
    }

    public ImageImporter importer() {
        return importer;
    }

    public SyncService sync() {
        return sync;
    }

    public UpdateChecker updates() {
        return updates;
    }

    public String forgeRevision() {
        return forgeRevision;
    }

    public int missingAllEstimate() {
        return Math.max(0, missingAll);
    }
    /** The address the web view opens. */
    public String url() {
        return "http://127.0.0.1:" + server.getListeningPort() + "/";
    }

    @Override
    public void close() {
        importer.stop();
        watcher.shutdownNow();
        syncer.shutdownNow();
        server.stop();
        appDb.close();
        catalogDb.close();
    }
}
