package com.manaforge.mobile.sync;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.manaforge.mobile.store.Catalog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Copies the names some printings carry instead of the card's own ("Pain Box" is Darksteel Forge) from the server
 * (GET /api/mobile/aliases), so a search or an import finds them offline. The list is short: each sync reads it whole.
 */
public final class AliasUpdater {

    private final Catalog catalog;
    private final RemoteClient remote;

    public AliasUpdater(Catalog catalog, RemoteClient remote) {
        this.catalog = catalog;
        this.remote = remote;
    }

    public void update() throws IOException {
        List<Catalog.Alias> aliases = new ArrayList<>();
        for (JsonElement element : remote.getJson("/api/mobile/aliases").getAsJsonObject().getAsJsonArray("aliases")) {
            JsonObject alias = element.getAsJsonObject();
            JsonElement printing = alias.get("scryfall_id");
            aliases.add(new Catalog.Alias(alias.get("alias").getAsString(), alias.get("name").getAsString(),
                    printing == null || printing.isJsonNull() ? null : printing.getAsString()));
        }
        // A server that has not read them yet answers none; the phone keeps what it has.
        if (!aliases.isEmpty()) {
            catalog.replaceAliases(aliases);
        }
    }
}
