package com.manaforge.mobile.sync;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.manaforge.mobile.store.Catalog;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Reads every printed token card from Scryfall into the phone's catalog, as the server's daily catalog update does,
 * so the table shows a token as its real card instead of a drawing. About forty search pages.
 */
public final class TokenUpdater {

    static final String FIRST_PAGE =
            "https://api.scryfall.com/cards/search?q=is%3Atoken&unique=prints&include_extras=true&order=set";
    /** Scryfall asks for at most ten requests a second. */
    private static final long PAGE_PAUSE_MILLIS = 120;

    private final Catalog catalog;
    private final String firstPage;

    public TokenUpdater(Catalog catalog) {
        this(catalog, FIRST_PAGE);
    }

    TokenUpdater(Catalog catalog, String firstPage) {
        this.catalog = catalog;
        this.firstPage = firstPage;
    }

    /** Fetches all token printings and stores them. Answers how many were stored. */
    public int refresh() throws IOException, InterruptedException {
        List<Catalog.TokenPrinting> tokens = new ArrayList<>();
        String page = firstPage;
        while (page != null) {
            JsonObject body = get(page);
            collect(body, tokens);
            page = body.has("has_more") && body.get("has_more").getAsBoolean() && body.has("next_page")
                    ? body.get("next_page").getAsString()
                    : null;
            if (page != null) {
                Thread.sleep(PAGE_PAUSE_MILLIS);
            }
        }
        catalog.replaceTokens(tokens);
        return tokens.size();
    }

    /** Adds a search page's token cards; a two-faced token is pictured by its front face. */
    static void collect(JsonObject page, List<Catalog.TokenPrinting> tokens) {
        JsonArray data = page.has("data") ? page.getAsJsonArray("data") : new JsonArray();
        for (JsonElement element : data) {
            JsonObject card = element.getAsJsonObject();
            JsonObject images = card.has("image_uris") ? card.getAsJsonObject("image_uris")
                    : card.has("card_faces") && card.getAsJsonArray("card_faces").get(0).getAsJsonObject()
                            .has("image_uris")
                            ? card.getAsJsonArray("card_faces").get(0).getAsJsonObject().getAsJsonObject("image_uris")
                            : new JsonObject();
            String id = text(card, "id");
            String set = text(card, "set");
            String number = text(card, "collector_number");
            if (id.isBlank() || set.isBlank() || number.isBlank()) {
                continue;
            }
            tokens.add(new Catalog.TokenPrinting(id, set.toLowerCase(Locale.ROOT), number, text(card, "name"),
                    text(images, "art_crop"), text(images, "normal")));
        }
    }

    private static String text(JsonObject object, String key) {
        return object.has(key) && !object.get(key).isJsonNull() ? object.get(key).getAsString() : "";
    }

    private static JsonObject get(String url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(30_000);
        connection.setRequestProperty("User-Agent", "ManaForgeMobile/0.1");
        connection.setRequestProperty("Accept", "application/json");
        if (connection.getResponseCode() != 200) {
            throw new IOException("Scryfall answered " + connection.getResponseCode() + " for the token list.");
        }
        try (Reader in = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(in).getAsJsonObject();
        }
    }
}
