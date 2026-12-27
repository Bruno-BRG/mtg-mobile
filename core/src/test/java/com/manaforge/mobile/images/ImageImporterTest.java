package com.manaforge.mobile.images;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The copy of the images from the old app on the same phone, against a stand-in that answers as version 1.0.10 does. */
class ImageImporterTest {

    @TempDir
    Path dir;

    /** What the old app holds; as in 1.0.10, an image it lacks is downloaded, kept, and then answered. */
    private final Set<String> held = ConcurrentHashMap.newKeySet();
    private final AtomicLong cachedBytes = new AtomicLong();
    private final AtomicInteger downloads = new AtomicInteger();
    private volatile byte[] picture = jpeg();
    private HttpServer old;

    private static byte[] jpeg() {
        byte[] bytes = new byte[1000];
        bytes[0] = (byte) 0xff;
        bytes[1] = (byte) 0xd8;
        return bytes;
    }

    private String startOld(int port) throws IOException {
        old = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        old.setExecutor(Executors.newCachedThreadPool());
        old.createContext("/api/mobile/status", exchange ->
                answer(exchange, ("{\"images\":{\"cached_bytes\":" + cachedBytes.get() + "}}").getBytes()));
        old.createContext("/api/cards/", exchange -> {
            String id = exchange.getRequestURI().getPath().split("/")[3];
            if (held.add(id + "/" + exchange.getRequestURI().getQuery().substring("size=".length()))) {
                downloads.incrementAndGet();
                cachedBytes.addAndGet(1000);
            }
            answer(exchange, picture);
        });
        old.start();
        return "http://127.0.0.1:" + old.getAddress().getPort();
    }

    private static void answer(HttpExchange exchange, byte[] body) throws IOException {
        exchange.sendResponseHeaders(200, body.length);
        try (var out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    @AfterEach
    void stop() {
        if (old != null) {
            old.stop(0);
        }
    }

    private void hold(Collection<String> ids, String... sizes) {
        for (String id : ids) {
            for (String size : sizes) {
                held.add(id + "/" + size);
                cachedBytes.addAndGet(1000);
            }
        }
    }

    private static List<String> cards(int count) {
        var ids = new ArrayList<String>();
        for (int i = 0; i < count; i++) {
            ids.add(UUID.randomUUID().toString());
        }
        return ids;
    }

    private ImageCache cache() throws Exception {
        ImageCache cache = new ImageCache(new File(dir.toFile(), "images"), null, (id, size) -> {
            throw new IOException("the copy never asks Scryfall itself");
        });
        assertTrue(cache.awaitCounters(5_000));
        return cache;
    }

    private static ImageImporter.Progress run(ImageImporter importer, List<Collection<String>> groups,
            Map<String, String> translated) throws InterruptedException {
        var ended = new CountDownLatch(1);
        importer.start(() -> groups, () -> translated, ended::countDown);
        assertTrue(ended.await(30, TimeUnit.SECONDS), "the copy did not end: " + importer.progress());
        return importer.progress();
    }

    @Test
    void everyImageTheOldAppHoldsIsCopiedAndNoneIsDownloaded() throws Exception {
        List<String> cards = cards(300);
        hold(cards, "normal", "art_crop");
        ImageCache cache = cache();
        var importer = new ImageImporter(cache, startOld(0), dir.toFile(), 50, 5_000);

        var progress = run(importer, List.of(cards.subList(0, 20), cards), Map.of());

        assertEquals("done", progress.state());
        assertEquals(600, progress.images());
        assertEquals(progress.totalBytes(), progress.bytes());
        assertEquals(0, downloads.get());
        for (String id : cards) {
            assertTrue(cache.has(id, "normal") && cache.has(id, "art_crop"), id);
        }
        assertArrayEquals(jpeg(), cache.get(cards.get(299), "normal"));
        assertEquals(600_000, cache.bytesOnDisk());

        assertEquals(0, run(importer, List.of(cards), Map.of()).images(), "a second copy finds nothing to do");
    }

    /** The old app holds the decks' images only: the copy must not make it download the whole catalog. */
    @Test
    void itStopsWhereTheOldAppHasNoMore() throws Exception {
        List<String> deck = cards(70);
        List<String> catalog = new ArrayList<>(cards(2_000));
        catalog.addAll(700, deck);
        hold(deck, "normal", "art_crop");
        ImageCache cache = cache();
        var importer = new ImageImporter(cache, startOld(0), dir.toFile(), 50, 5_000);

        assertEquals("done", run(importer, List.of(deck, catalog), Map.of()).state());

        for (String id : deck) {
            assertTrue(cache.has(id, "normal") && cache.has(id, "art_crop"), id);
        }
        assertTrue(downloads.get() <= 2 * 2 * ImageImporter.CHUNK, "downloads: " + downloads.get());
    }

    /** With the page in Portuguese, the old app holds the Portuguese pictures and not the English ones. */
    @Test
    void theTranslatedPicturesAreCopiedToo() throws Exception {
        List<String> english = cards(400);
        List<String> portuguese = cards(400);
        var translated = new ConcurrentHashMap<String, String>();
        for (int i = 0; i < english.size(); i++) {
            translated.put(english.get(i), portuguese.get(i));
        }
        hold(english, "art_crop");
        hold(portuguese, "normal");
        ImageCache cache = cache();
        var importer = new ImageImporter(cache, startOld(0), dir.toFile(), 50, 5_000);

        assertEquals("done", run(importer, List.of(english), translated).state());

        assertTrue(portuguese.stream().allMatch(id -> cache.has(id, "normal")));
        assertTrue(english.stream().allMatch(id -> cache.has(id, "art_crop")));
        assertTrue(downloads.get() <= 2 * ImageImporter.CHUNK, "downloads: " + downloads.get());
    }

    /** Android stops the old app when it leaves the screen; the copy waits and goes on when it is back. */
    @Test
    void itGoesOnWhenTheOldAppComesBack() throws Exception {
        List<String> cards = cards(3_000);
        hold(cards, "normal", "art_crop");
        String address = startOld(0);
        int port = old.getAddress().getPort();
        ImageCache cache = cache();
        var importer = new ImageImporter(cache, address, dir.toFile(), 50, 20_000);
        var ended = new CountDownLatch(1);
        importer.start(() -> List.of(cards), Map::of, ended::countDown);
        while (importer.progress().images() < 200) {
            Thread.sleep(5);
        }
        old.stop(0);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!"waiting".equals(importer.progress().state()) && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals("waiting", importer.progress().state());
        assertTrue(importer.progress().images() < 6_000);

        startOld(port);
        assertTrue(ended.await(30, TimeUnit.SECONDS), "the copy did not end: " + importer.progress());

        assertEquals("done", importer.progress().state());
        assertTrue(cards.stream().allMatch(id -> cache.has(id, "normal") && cache.has(id, "art_crop")));
        assertEquals(0, downloads.get());
    }

    @Test
    void anOldAppThatNeverAnswersEndsTheCopyWithTheReason() throws Exception {
        var importer = new ImageImporter(cache(), "http://127.0.0.1:1", dir.toFile(), 20, 200);

        var progress = run(importer, List.of(cards(3)), Map.of());

        assertEquals("failed", progress.state());
        assertTrue(progress.problem().startsWith("The old app did not answer."), progress.problem());
        assertFalse(importer.running());
    }

    /** Any app could hold the port: only pictures are kept. */
    @Test
    void whatIsNotAPictureIsNotKept() throws Exception {
        List<String> cards = cards(5);
        hold(cards, "normal", "art_crop");
        picture = "<html>not a card</html>".getBytes();
        ImageCache cache = cache();
        var importer = new ImageImporter(cache, startOld(0), dir.toFile(), 50, 5_000);

        assertEquals(0, run(importer, List.of(cards), Map.of()).images());
        assertEquals(0, cache.filesOnDisk());
    }
}
