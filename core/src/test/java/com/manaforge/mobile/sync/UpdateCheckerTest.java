package com.manaforge.mobile.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The update check against a fake ManaForge server: versions, and the SHA-256 check before anything installs. */
class UpdateCheckerTest {

    private static final byte[] APK = "not really an apk".getBytes(StandardCharsets.UTF_8);

    private HttpServer server;
    private String manifest;

    @TempDir
    Path dir;

    @BeforeEach
    void serve() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/mobile/manifest", exchange -> {
            if (manifest == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                byte[] body = manifest.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        server.createContext("/files/app.apk", exchange -> {
            exchange.sendResponseHeaders(200, APK.length);
            exchange.getResponseBody().write(APK);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void offersANewerVersionAndChecksItsDownload() throws Exception {
        manifest = manifest(2, sha256(APK), 0);
        UpdateChecker checker = checker(1);
        UpdateChecker.Check check = checker.check();
        assertTrue(check.available());
        assertEquals("0.2.0", check.version());
        assertFalse(check.required());

        File apk = checker.download(check, dir.resolve("updates/app.apk").toFile());
        assertTrue(apk.isFile());
    }

    @Test
    void refusesADownloadThatDoesNotMatchItsHash() throws Exception {
        manifest = manifest(2, "00".repeat(32), 0);
        UpdateChecker checker = checker(1);
        File target = dir.resolve("updates/app.apk").toFile();
        assertThrows(IOException.class, () -> checker.download(checker.check(), target));
        assertFalse(target.exists());
    }

    @Test
    void saysWhenTheAppIsCurrentOrTooOld() throws Exception {
        manifest = manifest(2, sha256(APK), 0);
        assertFalse(checker(2).check().available());

        manifest = manifest(3, sha256(APK), 3);
        assertTrue(checker(2).check().required());
    }

    @Test
    void aServerWithoutUpdatesIsNotAnError() throws Exception {
        manifest = null;
        UpdateChecker.Check check = checker(1).check();
        assertFalse(check.available());
        assertTrue(check.message().contains("does not publish"));
    }

    private UpdateChecker checker(int installed) {
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        return new UpdateChecker(new RemoteClient(() -> base, () -> null), installed);
    }

    private static String manifest(int code, String sha, int minimum) {
        return "{\"app\":{\"version_code\":" + code + ",\"version_name\":\"0." + code + ".0\",\"apk_url\":"
                + "\"/files/app.apk\",\"sha256\":\"" + sha + "\",\"notes\":\"\",\"min_version_code\":" + minimum + "}}";
    }

    private static String sha256(byte[] bytes) throws Exception {
        return UpdateChecker.hex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
