package com.manaforge.mobile.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.store.Db;
import com.manaforge.mobile.store.JdbcDriver;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The phone's catalog catching up with a fake server: only the printings it lacks, and only what came after. */
class CatalogUpdaterTest {

    private static final String CARDS = "CREATE TABLE cards (id integer primary key autoincrement not null, "
            + "scryfall_id varchar not null, name varchar not null, mana_cost varchar not null default '', "
            + "cmc double not null default 0, type_line varchar not null default '', "
            + "oracle_text text not null default '', flavor_text text null, colors varchar not null default '', "
            + "color_identity varchar not null default '', power varchar null, toughness varchar null, "
            + "loyalty varchar null, rarity varchar not null default 'common', set_code varchar not null default '', "
            + "set_name varchar not null default '', collector_number varchar not null default '', "
            + "artist varchar not null default '', keywords varchar not null default '', created_at datetime null, "
            + "updated_at datetime null, image_art_crop varchar not null default '', "
            + "image_normal varchar not null default '');\n"
            + "CREATE UNIQUE INDEX cards_scryfall_id_unique ON cards (scryfall_id);\n"
            + "INSERT INTO cards (scryfall_id, name, set_code, collector_number) VALUES ('old-1', 'Shock', 'm21', '159');\n";

    @TempDir
    Path dir;

    private HttpServer server;
    private final List<String> asked = new ArrayList<>();
    private Db catalogDb;
    private Db appDb;

    @BeforeEach
    void serve() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/mobile/catalog", exchange -> {
            String query = exchange.getRequestURI().getQuery();
            asked.add(query);
            String body = query.startsWith("after=0&")
                    ? "{\"cards\":[" + card(7, "old-1", "Shock") + "," + card(9, "new-1", "Brand New Dragon")
                            + "],\"next_after\":9,\"latest_id\":9}"
                    : "{\"cards\":[],\"next_after\":null,\"latest_id\":9}";
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        catalogDb = new Db(new JdbcDriver(dir.resolve("catalog.db").toFile()));
        catalogDb.script(CARDS);
        appDb = new Db(new JdbcDriver(dir.resolve("app.db").toFile()));
    }

    @AfterEach
    void stop() {
        server.stop(0);
        catalogDb.close();
        appDb.close();
    }

    @Test
    void addsOnlyTheMissingPrintingsAndThenAsksOnlyForNewOnes() throws Exception {
        Catalog catalog = new Catalog(catalogDb);
        AppStore store = new AppStore(appDb);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        CatalogUpdater updater = new CatalogUpdater(catalog, store, new RemoteClient(() -> base, () -> null));

        assertEquals(1, updater.update(), "Shock was there already; only the dragon is new");
        assertTrue(catalog.byName("Brand New Dragon").isPresent());
        assertEquals("m21", catalog.byName("Shock").orElseThrow().setCode(), "a card the phone had is not touched");
        assertEquals("9", store.setting("catalog.server_after").orElseThrow());

        asked.clear();
        assertEquals(0, updater.update());
        assertEquals(List.of("after=9&limit=2000"), asked, "the next sync starts after the last id it read");
    }

    @Test
    void aNewInstallStartsWhereTheBundledCatalogEnds() throws Exception {
        catalogDb.script("CREATE TABLE catalog_meta (name TEXT PRIMARY KEY, value TEXT NOT NULL);\n"
                + "INSERT INTO catalog_meta VALUES ('server_after', '9');\n");
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        CatalogUpdater updater = new CatalogUpdater(new Catalog(catalogDb), new AppStore(appDb),
                new RemoteClient(() -> base, () -> null));

        assertEquals(0, updater.update());
        assertEquals(List.of("after=9&limit=2000"), asked, "the bundled printings are not read again");
    }

    private static String card(long id, String scryfallId, String name) {
        return "{\"id\":" + id + ",\"scryfall_id\":\"" + scryfallId + "\",\"name\":\"" + name
                + "\",\"mana_cost\":\"{4}{R}{R}\",\"cmc\":6,\"type_line\":\"Creature — Dragon\",\"oracle_text\":\"Flying\","
                + "\"flavor_text\":null,\"colors\":\"R\",\"color_identity\":\"R\",\"power\":\"5\",\"toughness\":\"5\","
                + "\"loyalty\":null,\"rarity\":\"rare\",\"set_code\":\"tst\",\"set_name\":\"Test\","
                + "\"collector_number\":\"1\",\"artist\":\"\",\"keywords\":\"Flying\"}";
    }
}
