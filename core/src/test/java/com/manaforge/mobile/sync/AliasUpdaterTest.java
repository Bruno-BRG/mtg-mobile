package com.manaforge.mobile.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.store.Db;
import com.manaforge.mobile.store.JdbcDriver;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The phone finding cards offline by the names their printings carry, copied from the server. */
class AliasUpdaterTest {

    @TempDir
    Path dir;

    private HttpServer server;
    private volatile String aliases = "{\"alias\":\"Pain Box\",\"name\":\"Darksteel Forge\",\"scryfall_id\":\"sld\"},"
            + "{\"alias\":\"Dracula, Lord of Bats\",\"name\":\"Back\",\"scryfall_id\":\"faces\"},"
            + "{\"alias\":\"Old Name\",\"name\":\"Darksteel Forge\",\"scryfall_id\":null}";
    private Db catalogDb;
    private Catalog catalog;
    private AliasUpdater updater;

    @BeforeEach
    void serve() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/mobile/aliases", exchange -> {
            byte[] bytes = ("{\"aliases\":[" + aliases + "]}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        catalogDb = new Db(new JdbcDriver(dir.resolve("catalog.db").toFile()));
        catalogDb.script("CREATE TABLE cards (id integer primary key autoincrement not null, scryfall_id varchar, "
                + "name varchar, mana_cost varchar, cmc double default 0, type_line varchar default '', "
                + "oracle_text text, flavor_text text, colors varchar, color_identity varchar, power varchar, "
                + "toughness varchar, loyalty varchar, rarity varchar, set_code varchar, set_name varchar, "
                + "collector_number varchar, artist varchar, keywords varchar, image_art_crop varchar, "
                + "image_normal varchar);\n"
                + "INSERT INTO cards (scryfall_id, name) VALUES ('2xm', 'Darksteel Forge'), ('sld', 'Darksteel Forge'), "
                + "('faces', 'Front // Back'), ('trk', 'All Good Things . . .'), ('unk', 'Strange Oil...');\n");
        catalog = new Catalog(catalogDb);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        updater = new AliasUpdater(catalog, new RemoteClient(() -> base, () -> null));
    }

    @AfterEach
    void stop() {
        server.stop(0);
        catalogDb.close();
    }

    @Test
    void findsThePrintingThatCarriesTheName() throws Exception {
        updater.update();

        Catalog.Found box = only("pain box");
        assertEquals("sld", box.card().scryfallId());
        assertEquals("Pain Box", box.alias());
        assertEquals(1, catalog.count("pain box", ""));
        assertEquals("sld", catalog.findForImport("Pain Box").orElseThrow().scryfallId());
        assertEquals("2xm", catalog.findForImport("Old Name").orElseThrow().scryfallId());
        assertEquals("faces", only("dracula").card().scryfallId());

        Catalog.Found forge = only("darksteel");
        assertEquals("2xm", forge.card().scryfallId());
        assertNull(forge.alias());

        aliases = "";
        updater.update();
        assertEquals("Pain Box", only("pain box").alias(), "an empty answer keeps what the phone has");
    }

    @Test
    void anEllipsisMatchesHoweverItIsWritten() {
        for (String stem : List.of("All Good Things", "Strange Oil")) {
            for (String dots : List.of("...", " . . .", "…")) {
                String id = stem.startsWith("All") ? "trk" : "unk";
                assertEquals(id, only(stem + dots).card().scryfallId(), stem + dots);
                assertEquals(id, catalog.findForImport(stem + dots).orElseThrow().scryfallId(), stem + dots);
            }
        }
    }

    private Catalog.Found only(String query) {
        List<Catalog.Found> found = catalog.search(query, "", 1, 10);
        assertEquals(1, found.size(), query);
        return found.get(0);
    }
}
