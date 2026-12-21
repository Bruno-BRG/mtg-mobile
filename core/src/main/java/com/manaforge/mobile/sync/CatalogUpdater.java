package com.manaforge.mobile.sync;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.Catalog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Brings the phone's card catalog up to the server's (GET /api/mobile/catalog). The server adds printings as Scryfall
 * publishes them and never changes their ids, so the phone keeps the last id it has read and asks only for what came
 * after it. The first run starts where the bundled catalog ends (Catalog.bundledServerAfter); a bundled catalog without
 * that mark is compared with the server's whole catalog, page by page.
 */
public final class CatalogUpdater {

    private static final String AFTER = "catalog.server_after";
    private static final int PAGE = 2000;

    private final Catalog catalog;
    private final AppStore store;
    private final RemoteClient remote;

    public CatalogUpdater(Catalog catalog, AppStore store, RemoteClient remote) {
        this.catalog = catalog;
        this.store = store;
        this.remote = remote;
    }

    /** Reads every page past the last id read before. Answers how many printings the phone gained. */
    public int update() throws IOException {
        long after = store.setting(AFTER).map(Long::parseLong).orElseGet(catalog::bundledServerAfter);
        int added = 0;
        while (true) {
            JsonObject page = remote.getJson("/api/mobile/catalog?after=" + after + "&limit=" + PAGE).getAsJsonObject();
            List<Catalog.Card> cards = new ArrayList<>();
            for (JsonElement element : page.getAsJsonArray("cards")) {
                cards.add(card(element.getAsJsonObject()));
            }
            added += catalog.addPrintings(cards);
            JsonElement next = page.get("next_after");
            if (next == null || next.isJsonNull()) {
                return added;
            }
            after = next.getAsLong();
            // Saved after each page, so an interrupted first run resumes where it stopped.
            store.setSetting(AFTER, Long.toString(after));
        }
    }

    private static Catalog.Card card(JsonObject c) {
        return new Catalog.Card(0, text(c, "scryfall_id"), text(c, "name"), text(c, "mana_cost"),
                c.has("cmc") && !c.get("cmc").isJsonNull() ? c.get("cmc").getAsDouble() : 0, text(c, "type_line"),
                text(c, "oracle_text"), text(c, "flavor_text"), text(c, "colors"), text(c, "color_identity"),
                text(c, "power"), text(c, "toughness"), text(c, "loyalty"), text(c, "rarity"), text(c, "set_code"),
                text(c, "set_name"), text(c, "collector_number"), text(c, "artist"), text(c, "keywords"), "", "");
    }

    private static String text(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }
}
