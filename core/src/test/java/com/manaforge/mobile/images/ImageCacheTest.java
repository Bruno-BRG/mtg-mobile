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

/** The image cache's counters, single-flight downloads and disk cap. */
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
        ImageCache cache = new ImageCache(root(), null, ImageCache.DEFAULT_CAP_BYTES, (id, size) -> {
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

    @Test
    void theLeastRecentlyReadImageIsEvictedOverTheCap() throws Exception {
        byte[] hundred = new byte[100];
        ImageCache cache = new ImageCache(root(), null, 250, (id, size) -> hundred);
        assertTrue(cache.awaitCounters(5_000));

        cache.download("aa-5", "normal");
        cache.download("bb-6", "normal");
        cache.file("aa-5", "normal").setLastModified(1_000L);
        cache.download("cc-7", "normal");

        assertFalse(cache.has("aa-5", "normal"), "the oldest image goes first");
        assertTrue(cache.has("bb-6", "normal"));
        assertTrue(cache.has("cc-7", "normal"));
        assertEquals(200, cache.bytesOnDisk());
        assertEquals(2, cache.filesOnDisk());
    }
}
