package com.manaforge.mobile.sync;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.Catalog;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Copies the cards as printed in Portuguese from the server: names and texts (GET /api/mobile/translations), and which
 * printing shows each of the catalog's (GET /api/mobile/translated-printings). Like the catalog, it reads only what
 * came after the last page; when the server has read the language anew, its version changes and the copy starts over.
 */
public final class TranslationUpdater {

    private static final String LANG = "pt";
    private static final int PAGE = 2000;
    private static final String VERSION = "translations.version";
    private static final String AFTER_NAME = "translations.after_name";
    private static final String AFTER_PRINTING = "translations.after_printing";

    private final Catalog catalog;
    private final AppStore store;
    private final RemoteClient remote;

    public TranslationUpdater(Catalog catalog, AppStore store, RemoteClient remote) {
        this.catalog = catalog;
        this.store = store;
        this.remote = remote;
    }

    public void update() throws IOException {
        copy("/api/mobile/translations", AFTER_NAME, "", page -> {
            List<Catalog.Translation> cards = new ArrayList<>();
            for (JsonElement element : page.getAsJsonArray("cards")) {
                JsonObject card = element.getAsJsonObject();
                cards.add(new Catalog.Translation(text(card, "name"), text(card, "printed_name"),
                        text(card, "type_line"), text(card, "oracle_text")));
            }
            catalog.saveTranslations(LANG, cards);
        });
        copy("/api/mobile/translated-printings", AFTER_PRINTING, "0", page -> {
            Map<String, String> printings = new HashMap<>();
            for (JsonElement element : page.getAsJsonArray("printings")) {
                JsonObject printing = element.getAsJsonObject();
                printings.put(text(printing, "scryfall_id"), text(printing, "translated_id"));
            }
            catalog.saveTranslatedPrintings(LANG, printings);
        });
    }

    private interface Page {
        void save(JsonObject page);
    }

    /** Reads the pages after the last one saved. Each is saved as it comes, so an interrupted copy resumes there. */
    private void copy(String path, String setting, String start, Page target) throws IOException {
        while (true) {
            String after = store.setting(setting).orElse(start);
            JsonObject page = remote.getJson(path + "?lang=" + LANG + "&after="
                    + java.net.URLEncoder.encode(after, "UTF-8") + "&limit=" + PAGE).getAsJsonObject();
            String version = page.get("version").getAsString();
            if (!version.equals(store.setting(VERSION).orElse(version))) {
                store.setSetting(AFTER_NAME, "");
                store.setSetting(AFTER_PRINTING, "0");
                store.setSetting(VERSION, version);
                if (!after.equals(start)) {
                    continue;
                }
            }
            store.setSetting(VERSION, version);
            target.save(page);
            JsonElement next = page.get("next_after");
            if (next == null || next.isJsonNull()) {
                return;
            }
            store.setSetting(setting, next.getAsString());
        }
    }

    private static String text(JsonObject object, String key) {
        JsonElement value = object.get(key);
        return value == null || value.isJsonNull() ? null : value.getAsString();
    }
}
