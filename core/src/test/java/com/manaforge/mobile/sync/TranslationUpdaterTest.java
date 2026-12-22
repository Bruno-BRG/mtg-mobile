package com.manaforge.mobile.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.manaforge.mobile.store.AppStore;
import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.store.Db;
import com.manaforge.mobile.store.JdbcDriver;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The phone copying the Portuguese cards: only what is new, and all of it once the server read them anew. */
class TranslationUpdaterTest {

    @TempDir
    Path dir;

    private HttpServer server;
    private final List<String> asked = new ArrayList<>();
    private volatile String version = "1";
    private volatile String printedName = "Choque";
    private Db catalogDb;
    private Db appDb;

    @BeforeEach
    void serve() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/mobile/", exchange -> {
            String path = exchange.getRequestURI().getPath().replace("/api/mobile/", "");
            String after = URLDecoder.decode(
                    exchange.getRequestURI().getRawQuery().replaceAll(".*after=([^&]*).*", "$1"), StandardCharsets.UTF_8);
            asked.add(path + ":" + after);
            boolean first = after.isEmpty() || after.equals("0");
            String body = path.equals("translations")
                    ? "{\"cards\":[" + (first ? "{\"name\":\"Shock & Awe\",\"printed_name\":\"" + printedName
                            + "\",\"type_line\":null,\"oracle_text\":\"Dano.\"}" : "")
                            + "],\"next_after\":" + (first ? "\"shock & awe\"" : "null")
                    : "{\"printings\":[" + (first ? "{\"id\":7,\"scryfall_id\":\"a\",\"translated_id\":\"b\"}" : "")
                            + "],\"next_after\":" + (first ? "7" : "null");
            byte[] bytes = (body + ",\"version\":" + version + "}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        catalogDb = new Db(new JdbcDriver(dir.resolve("catalog.db").toFile()));
        catalogDb.script("CREATE TABLE cards (id integer primary key, scryfall_id varchar, name varchar, "
                + "set_code varchar, collector_number varchar);\n");
        appDb = new Db(new JdbcDriver(dir.resolve("app.db").toFile()));
    }

    @AfterEach
    void stop() {
        server.stop(0);
        catalogDb.close();
        appDb.close();
    }

    @Test
    void copiesWhatIsNewAndStartsOverWithANewVersion() throws Exception {
        Catalog catalog = new Catalog(catalogDb);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        var updater = new TranslationUpdater(catalog, new AppStore(appDb), new RemoteClient(() -> base, () -> null));

        updater.update();
        assertEquals(List.of("Choque", ""), catalog.translatedNames("pt").get("Shock & Awe"));
        assertEquals("b", catalog.translatedPrinting("pt", "a").orElseThrow());

        asked.clear();
        updater.update();
        assertEquals(List.of("translations:shock & awe", "translated-printings:7"), asked, "only what came after");

        version = "2";
        printedName = "Choque Novo";
        updater.update();
        assertEquals("Choque Novo", catalog.translatedNames("pt").get("Shock & Awe").get(0));
        assertEquals("b", catalog.translatedPrinting("pt", "a").orElseThrow());
    }
}
