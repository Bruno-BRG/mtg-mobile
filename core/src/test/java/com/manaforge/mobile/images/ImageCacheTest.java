package com.manaforge.mobile.images;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The image cache's counters, single-flight downloads, and that it never drops an image. */
class ImageCacheTest {

    @TempDir
    Path dir;

    private File root;

    private File root() {
        if (root == null) {
            root = new File(dir.toFile(), "images");
        }
        return root;
    }

    private static void write(File file, byte[] bytes) throws Exception {
        Files.createDirectories(file.getParentFile().toPath());
        Files.write(file.toPath(), bytes);
    }

    /** The status endpoint reads counters: one startup scan fills them, and neither a read nor a later file rescans. */
    @Test
    void countersComeFromTheStartupScanOnly() throws Exception {
        ImageCache probe = new ImageCache(root(), null);
        write(probe.file("aa-1", "normal"), new byte[10]);

        ImageCache cache = new ImageCache(root(), null);
        assertTrue(cache.awaitCounters(5_000), "the startup scan did not finish");
        assertEquals(10, cache.bytesOnDisk());
        assertEquals(1, cache.filesOnDisk());

        write(cache.file("bb-2", "normal"), new byte[7]);
        assertEquals(10, cache.bytesOnDisk(), "bytesOnDisk must not walk the tree");
        assertEquals(1, cache.filesOnDisk());
    }

    @Test
    void orphanPartFilesAreDeletedAtStartup() throws Exception {
        ImageCache probe = new ImageCache(root(), null);
        File partial = new File(probe.file("cc-3", "normal").getPath() + ".part");
        write(partial, new byte[5]);

        ImageCache cache = new ImageCache(root(), null);
        assertTrue(cache.awaitCounters(5_000));
        assertFalse(partial.isFile(), "a stopped download leaves no .part behind");
        assertEquals(0, cache.bytesOnDisk());
    }

    @Test
    void concurrentDownloadsOfTheSameImageShareOneFetch() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        byte[] expected = {1, 2, 3, 4};
        ImageCache cache = new ImageCache(root(), null, (id, size) -> {
            calls.incrementAndGet();
            try {
                Thread.sleep(150);
            } catch (InterruptedException e) {
                throw new java.io.IOException(e);
            }
            return expected;
        });
        assertTrue(cache.awaitCounters(5_000));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<byte[]> first = pool.submit(() -> {
                start.await();
                return cache.get("dd-4", "normal");
            });
            Future<byte[]> second = pool.submit(() -> {
                start.await();
                return cache.get("dd-4", "normal");
            });
            start.countDown();
            assertArrayEquals(expected, first.get(10, TimeUnit.SECONDS));
            assertArrayEquals(expected, second.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, calls.get(), "one id and size is downloaded once, even for concurrent callers");
    }

    /**
     * A full download (40 000 cards, several GB) must survive a restart and an app update: no size limit deletes
     * images that were already on the phone, and downloading more never removes older ones.
     */
    @Test
    void imagesAreNeverDroppedHoweverManyThereAre() throws Exception {
        ImageCache probe = new ImageCache(root(), null);
        int existing = 300;
        for (int i = 0; i < existing; i++) {
            write(probe.file(String.format("%02x-old-%d", i % 256, i), "normal"), new byte[4096]);
        }
        probe.file("00-old-0", "normal").setLastModified(1_000L);

        ImageCache cache = new ImageCache(root(), null, (id, size) -> new byte[4096]);
        assertTrue(cache.awaitCounters(5_000));
        for (int i = 0; i < 50; i++) {
            cache.download("ff-new-" + i, "art_crop");
        }

        for (int i = 0; i < existing; i++) {
            assertTrue(cache.has(String.format("%02x-old-%d", i % 256, i), "normal"), "image " + i + " was dropped");
        }
        assertEquals(existing + 50, cache.filesOnDisk());
        assertEquals((existing + 50) * 4096L, cache.bytesOnDisk());
    }
}
