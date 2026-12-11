package com.manaforge.mobile.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.store.Db;
import com.manaforge.mobile.store.JdbcDriver;
import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Token printings from a fake Scryfall search reach the printing lookup the engine uses, and the image cache. */
class TokenUpdaterTest {

    @TempDir
    Path dir;

    @Test
    void storesEveryPageAndIndexesTokensBySetAndNumber() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        String first = "{\"has_more\":true,\"next_page\":\"" + base + "/p2\",\"data\":[{\"id\":\"tok-1\",\"set\":\"TBRO\","
                + "\"collector_number\":\"7\",\"name\":\"Powerstone\",\"image_uris\":{\"normal\":\"n1\",\"art_crop\":\"a1\"}}]}";
        String second = "{\"has_more\":false,\"data\":[{\"id\":\"tok-2\",\"set\":\"tlci\",\"collector_number\":\"17\","
                + "\"name\":\"Map\",\"card_faces\":[{\"image_uris\":{\"normal\":\"n2\",\"art_crop\":\"a2\"}},{}]},"
                + "{\"id\":\"\",\"set\":\"tx\",\"collector_number\":\"1\"}]}";
        server.createContext("/p1", exchange -> reply(exchange, first));
        server.createContext("/p2", exchange -> reply(exchange, second));
        server.start();
        try (Db db = new Db(new JdbcDriver(dir.resolve("catalog.db").toFile()))) {
            db.script("CREATE TABLE cards (id INTEGER PRIMARY KEY, scryfall_id TEXT, name TEXT, set_code TEXT, "
                    + "collector_number TEXT);\n");
            Catalog catalog = new Catalog(db);

            assertEquals(2, new TokenUpdater(catalog, base + "/p1").refresh());
            assertEquals(2, catalog.tokenCount());
            assertEquals(Optional.of("tok-1"), catalog.scryfallId("tbro", "7"));
            assertEquals(Optional.of("tok-2"), catalog.scryfallId("TLCI", "17"));
            assertEquals(Optional.of("a2"), catalog.tokenImage("tok-2", "art_crop"));
            // Tokens stay out of the name lookup: "Map" says nothing of which Map.
            assertTrue(catalog.scryfallIdByName("Map").isEmpty());
        } finally {
            server.stop(0);
        }
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
