package com.manaforge.mobile.server;

import com.google.gson.JsonObject;
import com.manaforge.mobile.MobileApp;
import com.manaforge.mobile.images.ImageDownloader;
import com.manaforge.mobile.sync.SyncService;
import com.manaforge.mobile.sync.UpdateChecker;
import com.manaforge.mobile.util.Io;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * /api/mobile: the phone's own endpoints, answered in both modes. The shell script (shell.js) uses them for the
 * status chip and the panel: connection mode, sync, card images and updates.
 */
public final class MobileApi {

    /**
     * Both sizes of one card (the table's normal and the covers' art_crop) are about this big; the estimate improves
     * once some are on the phone.
     */
    private static final long TYPICAL_IMAGE_BYTES = 130_000;

    private final MobileApp app;

    public MobileApi(MobileApp app) {
        this.app = app;
    }

    public Optional<Reply> handle(Request request) throws IOException {
        String path = request.path().substring("/api/mobile/".length());
        String key = request.method() + " " + path;
        return Optional.ofNullable(switch (key) {
            case "GET shell.js" -> shell();
            case "GET status" -> Reply.ok(status());
            case "POST mode" -> {
                app.setPreferredMode(Json.string(request.json(), "mode", "auto"));
                yield Reply.ok(status());
            }
            case "POST server" -> {
                String url = Json.string(request.json(), "url", "").strip();
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    throw ApiException.invalid("url", "The address must start with http:// or https://");
                }
                app.setServerUrl(url);
                yield Reply.ok(status());
            }
            case "GET images/missing" -> Reply.ok(missing(request.param("scope", "decks")));
            case "POST images/download" -> {
                String scope = Json.string(request.json(), "scope", "decks");
                app.images().start(scope, () -> ids(scope));
                yield Reply.ok(status());
            }
            case "POST offline/prepare" -> {
                boolean everyCard = request.json().has("every_card") && request.json().get("every_card").getAsBoolean();
                app.prepareOffline(everyCard ? "offline-all" : "offline", () -> ids(everyCard ? "offline-all" : "offline"));
                yield Reply.ok(status());
            }
            case "POST images/pause" -> {
                app.images().pause();
                yield Reply.ok(status());
            }
            case "POST images/import" -> {
                if (!app.platform().oldAppInstalled()) {
                    throw ApiException.notFound("The old app is not on this device.");
                }
                app.importImages();
                yield Reply.ok(status());
            }
            case "POST images/import/stop" -> {
                app.importer().stop();
                yield Reply.ok(status());
            }
            case "POST old-app/uninstall" -> {
                app.platform().uninstallOldApp();
                yield Reply.ok(status());
            }
            case "POST turn-alert" -> Reply.ok(Map.of("allowed", turnAlert(request)));
            case "POST sync" -> Reply.ok(Map.of("result", app.sync().run(), "status", status()));
            case "POST update/check" -> {
                app.updates().check();
                yield Reply.ok(status());
            }
            case "POST update/apply" -> {
                app.applyUpdate();
                yield Reply.ok(status());
            }
            default -> null;
        });
    }

    /**
     * The page's "your turn" alert (resources/js/lib/turnAlerts.ts in mtg). The page follows the match and says when;
     * the phone only shows. allow asks the person first; every event answers whether alerts are allowed.
     */
    private boolean turnAlert(Request request) throws IOException {
        var phone = app.platform();
        var body = request.json();
        String event = Json.string(body, "event", "");
        switch (event) {
            case "allow" -> {
                try {
                    return phone.askForTurnAlerts();
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            case "watch" -> phone.watchMatch(page(body));
            case "show" -> phone.showTurnAlert(
                    Json.string(body, "title", "ManaForge"), Json.string(body, "text", ""), page(body));
            case "clear" -> phone.clearTurnAlert();
            case "stop" -> phone.stopWatchingMatch();
            default -> throw ApiException.invalid("event", "Unknown event.");
        }
        return phone.turnAlertsAllowed();
    }

    /** A page of this app, never another address. */
    private static String page(JsonObject body) {
        String path = Json.string(body, "path", "");
        if (!path.startsWith("/") || path.startsWith("//")) {
            throw ApiException.invalid("path", "Must be a page of the app.");
        }
        return path;
    }

    private Reply shell() throws IOException {
        try (InputStream in = MobileApi.class.getResourceAsStream("/mobile/shell.js")) {
            return Reply.bytes("text/javascript; charset=utf-8", Io.readAll(in)).header("Cache-Control", "no-store");
        }
    }

    /**
     * decks: the cards of the phone's decks, the community's included. tokens: every printed token. all: every
     * printing, and tokens. offline: decks, then tokens; offline-all: those first, then every other printing, so
     * what the table needs is on the phone before the long tail.
     */
    private Collection<String> ids(String scope) {
        return switch (scope) {
            case "offline", "offline-all" -> {
                var ids = new java.util.LinkedHashSet<String>(app.store().deckScryfallIds());
                ids.addAll(app.catalog().tokenIds());
                if (scope.equals("offline-all")) {
                    app.catalog().all().forEach(card -> ids.add(card.scryfallId()));
                }
                yield ids;
            }
            case "all" -> {
                var all = new java.util.ArrayList<String>();
                app.catalog().all().forEach(card -> all.add(card.scryfallId()));
                all.addAll(app.catalog().tokenIds());
                yield all;
            }
            case "tokens" -> app.catalog().tokenIds();
            default -> app.store().deckScryfallIds();
        };
    }

    private Map<String, Object> missing(String scope) {
        int missing = app.images().cachedMissing(scope, () -> ids(scope));
        return Map.of("scope", scope, "missing", missing, "estimated_bytes", missing * averageImageBytes());
    }

    private long averageImageBytes() {
        ImageDownloader.Progress progress = app.images().progress();
        return progress.done() > 20 && progress.bytes() > 0 ? progress.bytes() / progress.done() : TYPICAL_IMAGE_BYTES;
    }

    Map<String, Object> status() {
        var out = new LinkedHashMap<String, Object>();
        out.put("mode", app.online().isPresent() ? "online" : "offline");
        out.put("preferred", app.preferredMode());
        out.put("server_url", app.serverUrl());
        out.put("server_reachable", app.serverReachable());
        out.put("local_tables", app.store().openTables().stream().map(table -> table.code()).toList());
        out.put("local_drafts", app.store().drafts().stream().map(draft -> draft.code()).toList());
        out.put("decks", app.store().decks().size());
        out.put("community_decks", app.store().communityDecks().size());
        out.put("player", app.store().profile().name());
        out.put("device", app.platform().deviceName());
        out.put("app_version", app.platform().appVersionName());
        out.put("engine", app.engines().ready() ? "ready" : "loading");
        out.put("engine_load_ms", app.engines().loadMillis().orElse(0));
        out.put("engine_error", app.engines().failure().orElse(null));
        out.put("forge_revision", app.forgeRevision());
        out.put("catalog_printings", app.catalog().size());

        var images = new LinkedHashMap<String, Object>();
        images.put("missing_decks", app.images().cachedMissing("decks", app.store()::deckScryfallIds));
        images.put("missing_all", app.missingAllEstimate());
        images.put("missing_tokens", app.images().cachedMissing("tokens", app.catalog()::tokenIds));
        images.put("cached_bytes", app.imageCache().bytesOnDisk());
        images.put("average_bytes", averageImageBytes());
        images.put("progress", app.images().progress());
        out.put("images", images);

        var old = new LinkedHashMap<String, Object>();
        old.put("installed", app.platform().oldAppInstalled());
        old.put("copy", app.importer().progress());
        out.put("old_app", old);

        var offline = new LinkedHashMap<String, Object>();
        offline.put("preparing", app.preparing());
        offline.put("missing", app.images().cachedMissing("offline", () -> ids("offline")));
        offline.put("missing_every_card", app.missingAllEstimate());
        offline.put("signed_in", app.store().profile().remoteUserId() != null);
        out.put("offline", offline);

        SyncService.Result last = app.sync().last();
        var sync = new LinkedHashMap<String, Object>();
        sync.put("running", app.sync().running());
        sync.put("last_at", last == null ? null : last.at());
        sync.put("last_summary", last == null ? null : last.summary());
        sync.put("last_error", last == null ? null : last.error());
        out.put("sync", sync);

        UpdateChecker.Check update = app.updates().last();
        var updates = new LinkedHashMap<String, Object>();
        updates.put("available", update.available());
        updates.put("version", update.version());
        updates.put("notes", update.notes());
        updates.put("required", update.required());
        updates.put("message", app.updateMessage().orElse(update.message()));
        out.put("update", updates);
        return out;
    }
}
