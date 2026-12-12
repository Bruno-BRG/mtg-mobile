package com.manaforge.mobile.images;

import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.util.Io;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Card images on the phone, one file per Scryfall id and size under files/images. The app never ships or hosts
 * images: a missing one comes straight from Scryfall to the phone. Scryfall asks clients for a User-Agent of their own
 * and at most about ten requests a second; every download, bulk or on demand, shares one limiter.
 *
 * Bytes and files on disk are kept as running counters, filled by one scan in a background thread at startup and
 * updated on every write and eviction, so the status endpoint never walks the tree. The cache is capped (1500 MB by
 * default) and evicts the least recently read images by last-modified time.
 */
public final class ImageCache {

    public static final Set<String> SIZES = Set.of("normal", "art_crop");
    static final String USER_AGENT = "ManaForgeMobile/0.1 (+https://github.com/manaforge)";
    static final long DEFAULT_CAP_BYTES = 1500L * 1024 * 1024;
    private static final long MIN_GAP_NANOS = 125_000_000L;

    /** Fetches one image; overridable in tests so they never touch Scryfall. */
    @FunctionalInterface
    interface Fetcher {
        byte[] fetch(String scryfallId, String size) throws IOException;
    }

    /** Thrown when Scryfall cannot be reached or answers with an error; the API maps it to 502. */
    public static final class Unreachable extends IOException {
        Unreachable(String message) {
            super(message);
        }
    }

    private final File root;
    private final Catalog catalog;
    private final long capBytes;
    private final Fetcher fetcher;
    private final ConcurrentHashMap<String, CompletableFuture<byte[]>> inflight = new ConcurrentHashMap<>();
    private final Object counterLock = new Object();
    /** [0] bytes on disk, [1] image files on disk. Guarded by counterLock. */
    private final long[] counters = new long[2];
    private final CountDownLatch ready = new CountDownLatch(1);
    private long nextSlot;

    public ImageCache(File root, Catalog catalog) {
        this(root, catalog, DEFAULT_CAP_BYTES, null);
    }

    ImageCache(File root, Catalog catalog, long capBytes, Fetcher fetcher) {
        this.root = root;
        this.catalog = catalog;
        this.capBytes = capBytes;
        this.fetcher = fetcher;
        root.mkdirs();
        Thread scan = new Thread(this::initialize, "images-scan");
        scan.setDaemon(true);
        scan.start();
    }

    public File file(String scryfallId, String size) {
        String safe = scryfallId.replaceAll("[^a-zA-Z0-9-]", "");
        String prefix = safe.length() >= 2 ? safe.substring(0, 2) : "_";
        return new File(root, size + File.separator + prefix + File.separator + safe + ".jpg");
    }

    public boolean has(String scryfallId, String size) {
        return file(scryfallId, size).isFile();
    }

    /** The image bytes from the cache, or empty when the phone does not have it. A hit is the most recent read. */
    public Optional<byte[]> cached(String scryfallId, String size) throws IOException {
        File file = file(scryfallId, size);
        if (!file.isFile()) {
            return Optional.empty();
        }
        byte[] bytes = Files.readAllBytes(file.toPath());
        file.setLastModified(System.currentTimeMillis());
        return Optional.of(bytes);
    }

    /** The image, downloading it from Scryfall first if the phone does not have it. */
    public byte[] get(String scryfallId, String size) throws IOException {
        Optional<byte[]> cached = cached(scryfallId, size);
        return cached.isPresent() ? cached.get() : download(scryfallId, size);
    }

    /**
     * Downloads one image into the cache and answers its bytes. Concurrent callers asking for the same id and size
     * share one download, and every download takes a slot from the same rate limiter.
     */
    public byte[] download(String scryfallId, String size) throws IOException {
        String key = scryfallId + "/" + size;
        CompletableFuture<byte[]> mine = new CompletableFuture<>();
        CompletableFuture<byte[]> pending = inflight.putIfAbsent(key, mine);
        if (pending != null) {
            try {
                return pending.join();
            } catch (CompletionException e) {
                throw rethrow(e.getCause());
            }
        }
        try {
            byte[] bytes = downloadNow(scryfallId, size);
            mine.complete(bytes);
            return bytes;
        } catch (IOException | RuntimeException | Error e) {
            mine.completeExceptionally(e);
            throw e;
        } finally {
            inflight.remove(key, mine);
        }
    }

    private static IOException rethrow(Throwable failure) throws IOException {
        if (failure instanceof IOException io) {
            throw io;
        }
        if (failure instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (failure instanceof Error error) {
            throw error;
        }
        throw new IOException(failure);
    }

    private byte[] downloadNow(String scryfallId, String size) throws IOException {
        acquireSlot();
        byte[] bytes = fetcher != null ? fetcher.fetch(scryfallId, size) : fetchFromScryfall(scryfallId, size);
        store(scryfallId, size, bytes);
        return bytes;
    }

    /** Waits for this download's slot: every Scryfall image request goes through here, at most eight a second. */
    void acquireSlot() {
        long wait;
        synchronized (this) {
            long now = System.nanoTime();
            wait = Math.max(0, nextSlot - now);
            nextSlot = Math.max(now, nextSlot) + MIN_GAP_NANOS;
        }
        if (wait > 0) {
            try {
                Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private byte[] fetchFromScryfall(String scryfallId, String size) throws IOException {
        String url = catalog.byScryfallId(scryfallId)
                .map(card -> "art_crop".equals(size) ? card.imageArtCrop() : card.imageNormal())
                .or(() -> catalog.tokenImage(scryfallId, size))
                .filter(address -> address != null && !address.isBlank())
                .orElse("https://api.scryfall.com/cards/" + scryfallId + "?format=image&version=" + size);
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(10_000);
        connection.setReadTimeout(30_000);
        connection.setRequestProperty("User-Agent", USER_AGENT);
        connection.setRequestProperty("Accept", "image/*,*/*;q=0.8");
        connection.setInstanceFollowRedirects(true);
        int status;
        try {
            status = connection.getResponseCode();
        } catch (IOException e) {
            throw new Unreachable("Scryfall did not answer: " + e.getMessage());
        }
        if (status == 404) {
            connection.disconnect();
            throw new FileNotFoundException(scryfallId);
        }
        if (status != 200) {
            connection.disconnect();
            throw new Unreachable("Scryfall answered " + status);
        }
        try (InputStream in = connection.getInputStream()) {
            return Io.readAll(in);
        }
    }

    private void store(String scryfallId, String size, byte[] bytes) throws IOException {
        File file = file(scryfallId, size);
        Files.createDirectories(file.getParentFile().toPath());
        File partial = new File(file.getPath() + ".part");
        // The write and the rename stay under the counter lock, so the startup scan never deletes an in-progress
        // .part and never counts a file the counter adds twice.
        synchronized (counterLock) {
            try (OutputStream out = new FileOutputStream(partial)) {
                out.write(bytes);
            }
            boolean existed = file.isFile();
            long previous = existed ? file.length() : 0;
            if (!partial.renameTo(file)) {
                Files.move(partial.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            counters[0] += bytes.length - previous;
            if (!existed) {
                counters[1]++;
            }
        }
        evictIfNeeded();
    }

    /** Bytes on disk for all cached images, from the running counter: the status endpoint never scans. */
    public long bytesOnDisk() {
        synchronized (counterLock) {
            return counters[0];
        }
    }

    /** Image files on disk, from the running counter. */
    public long filesOnDisk() {
        synchronized (counterLock) {
            return counters[1];
        }
    }

    /** True once the startup scan has filled the counters. */
    boolean awaitCounters(long millis) throws InterruptedException {
        return ready.await(millis, TimeUnit.MILLISECONDS);
    }

    private void initialize() {
        try {
            List<File> all = new ArrayList<>();
            collect(root, all);
            synchronized (counterLock) {
                long bytes = 0;
                long files = 0;
                for (File file : all) {
                    if (!file.isFile()) {
                        continue;
                    }
                    if (file.getName().endsWith(".part")) {
                        // A download that stopped with the app: no answer will ever rename it.
                        file.delete();
                        continue;
                    }
                    bytes += file.length();
                    files++;
                }
                counters[0] = bytes;
                counters[1] = files;
            }
        } finally {
            ready.countDown();
        }
        evictIfNeeded();
    }

    private void evictIfNeeded() {
        synchronized (counterLock) {
            if (counters[0] <= capBytes) {
                return;
            }
            List<File> images = new ArrayList<>();
            collect(root, images);
            images.removeIf(file -> !file.isFile() || !file.getName().endsWith(".jpg"));
            images.sort(Comparator.comparingLong(File::lastModified));
            long target = Math.max(0, (long) (capBytes * 0.90));
            long bytes = counters[0];
            long files = counters[1];
            for (File file : images) {
                if (bytes <= target) {
                    break;
                }
                long length = file.length();
                if (file.delete()) {
                    bytes -= length;
                    files--;
                }
            }
            counters[0] = Math.max(0, bytes);
            counters[1] = Math.max(0, files);
        }
    }

    private static void collect(File file, List<File> out) {
        File[] children = file.listFiles();
        if (children == null) {
            if (file.isFile()) {
                out.add(file);
            }
            return;
        }
        for (File child : children) {
            collect(child, out);
        }
    }
}
