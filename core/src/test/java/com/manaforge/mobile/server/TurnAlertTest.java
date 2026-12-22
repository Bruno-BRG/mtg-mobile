package com.manaforge.mobile.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.manaforge.mobile.DesktopMain;
import com.manaforge.mobile.MobileApp;
import com.manaforge.mobile.Platform;

import java.io.File;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The page's "your turn" alert reaches the phone, and opens nothing but a page of the app. */
class TurnAlertTest {

    private static final File CATALOG = new File(System.getProperty("manaforge.catalog"));

    private final HttpClient http = HttpClient.newHttpClient();
    private final List<String> calls = new CopyOnWriteArrayList<>();

    @TempDir
    Path data;

    @Test
    void passesThePagesEventsToThePhone() throws Exception {
        try (MobileApp app = new MobileApp(phone(), "test")) {
            String page = "\"path\":\"/tables/ABC123\"";
            assertEquals(200, send(app, "{\"event\":\"watch\"," + page + "}").statusCode());
            var shown = send(app, "{\"event\":\"show\",\"title\":\"Your turn\",\"text\":\"Main phase\"," + page + "}");
            assertEquals("{\"allowed\":true}", shown.body());
            assertEquals(200, send(app, "{\"event\":\"clear\"}").statusCode());
            assertEquals(200, send(app, "{\"event\":\"stop\"}").statusCode());
            assertEquals("{\"allowed\":false}", send(app, "{\"event\":\"allow\"}").body(), "the person said no");
            List<String> expected = List.of("watchMatch[/tables/ABC123]",
                    "showTurnAlert[Your turn, Main phase, /tables/ABC123]", "clearTurnAlert", "stopWatchingMatch",
                    "askForTurnAlerts");
            assertEquals(expected, calls);

            calls.clear();
            for (String path : List.of("//evil.test", "https://evil.test", "")) {
                assertEquals(422, send(app, "{\"event\":\"show\",\"path\":\"" + path + "\"}").statusCode(), path);
                assertEquals(422, send(app, "{\"event\":\"watch\",\"path\":\"" + path + "\"}").statusCode(), path);
            }
            assertEquals(422, send(app, "{\"event\":\"dance\"}").statusCode());
            assertTrue(calls.isEmpty(), calls.toString());
        }
    }

    private HttpResponse<String> send(MobileApp app, String body) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create(app.url() + "api/mobile/turn-alert"))
                .header("Content-Type", "application/json").POST(BodyPublishers.ofString(body)).build(),
                BodyHandlers.ofString());
    }

    /** The desktop runner with alerts: allowed until it asks the person, who says no. Forge has no part in this. */
    private Platform phone() {
        Platform desktop = DesktopMain.platform(data.toFile(), new File(data.toFile(), "no-forge"), CATALOG, data.toFile());
        return (Platform) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {Platform.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.equals("turnAlertsAllowed")) {
                        return true;
                    }
                    if (name.contains("TurnAlert") || name.endsWith("Match")) {
                        calls.add(args == null ? name : name + Arrays.toString(args));
                        return name.equals("askForTurnAlerts") ? false : null;
                    }
                    return method.invoke(desktop, args);
                });
    }
}
