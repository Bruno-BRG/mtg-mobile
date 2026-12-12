package com.manaforge.mobile.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The proxy passes a request on to the server as the web view sent it, with a length the server's edge accepts. */
class RemoteProxyTest {

    private HttpServer server;
    private final AtomicReference<String> seen = new AtomicReference<>();

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] body = exchange.getRequestBody().readAllBytes();
            String length = exchange.getRequestHeaders().getFirst("Content-Length");
            String type = exchange.getRequestHeaders().getFirst("Content-Type");
            seen.set(exchange.getRequestMethod() + " " + exchange.getRequestURI().getPath() + " length=" + length
                    + " type=" + type + " body=" + new String(body, StandardCharsets.UTF_8));
            byte[] answer = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private RemoteProxy proxy() {
        return new RemoteProxy("http://127.0.0.1:" + server.getAddress().getPort());
    }

    /** As the web view sends it: a JSON type with a JSON body, none without a body. */
    private static Request request(String method, String path, String body) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (!body.isEmpty()) {
            headers.put("content-type", "application/json");
        }
        return new Request(method, path, Map.of(), body, headers);
    }

    @Test
    void aPostWithoutABodyGoesOutWithLengthZero() throws IOException {
        Reply reply = proxy().forward(request("POST", "/api/tables/ABC/seats/1/bot", ""), null);

        assertEquals(200, reply.status());
        assertEquals("POST /api/tables/ABC/seats/1/bot length=0 type=application/json body=", seen.get());
    }

    @Test
    void aPostWithABodyGoesOutWhole() throws IOException {
        proxy().forward(request("POST", "/api/tables/ABC/seats/1/bot", "{\"level\":\"hard\"}"), null);

        assertEquals("POST /api/tables/ABC/seats/1/bot length=16 type=application/json body={\"level\":\"hard\"}", seen.get());
    }

    @Test
    void aGetCarriesNoBody() throws IOException {
        proxy().forward(request("GET", "/api/tables", ""), null);

        assertEquals("GET /api/tables length=null type=null body=", seen.get());
    }
}
