package com.manaforge.mobile.images;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.util.Io;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

/**
 * Copies the card images of an older ManaForge on the same phone, so that nobody downloads gigabytes again when the
 * app's signature changes. Android never installs an app over one with another signature, and an uninstall erases its
 * images; so the new app has another package name, sits beside the old one and reads the images through the old app's
 * own server on 127.0.0.1 (every version answers GET /api/cards/{id}/image from its cache).
 *
 * The old app has no list of what it holds, and downloads an image it lacks from Scryfall before it answers. Its
 * status tells the two apart: cached_bytes grows by what it had to download. A group of images that all had to be
 * downloaded, twice in a row, means that the old app has no more of that kind, and the copy goes on to the next kind.
 */
public final class ImageImporter {

    /** state: idle, running, waiting (the old app does not answer), done, stopped or failed (see problem). */
    public record Progress(String state, int images, long bytes, long totalBytes, String problem) {}

    /** Cards that belong together: the decks', the tokens, the whole catalog. The old app downloaded them in order. */
    public interface Groups extends Supplier<List<Collection<String>>> {}

    static final int CHUNK = 48;
    private static final int WORKERS = 8;
    private static final int EMPTY_CHUNKS = 2;
    private static final int CHUNK_TRIES = 5;
    private static final int LARGEST_IMAGE = 8 << 20;
    /** Left free on the phone, so the copy never fills it. */
    private static final long SPARE_BYTES = 500L << 20;

    private final ImageCache cache;
    private final String oldApp;
    private final File disk;
    private final long retryMillis;
    private final long patienceMillis;

    private String state = "idle";
    private String problem;
    private int images;
    private long bytes;
    private long totalBytes;
    private boolean stop;

    public ImageImporter(ImageCache cache, String oldApp, File disk) {
        this(cache, oldApp, disk, 2_000, 5 * 60_000);
    }

    ImageImporter(ImageCache cache, String oldApp, File disk, long retryMillis, long patienceMillis) {
        this.cache = cache;
        this.oldApp = oldApp;
        this.disk = disk;
        this.retryMillis = retryMillis;
        this.patienceMillis = patienceMillis;
    }

    public synchronized Progress progress() {
        return new Progress(state, images, bytes, totalBytes, problem);
    }

    public synchronized boolean running() {
        return "running".equals(state) || "waiting".equals(state);
    }

    public synchronized void stop() {
        stop = true;
        notifyAll();
    }

    /**
     * Starts the copy, or goes on with one that stopped: what the phone already has is not asked for again.
     * translated maps a printing to the one whose picture the table shows instead (see ImageDownloader). ended runs
     * on the copy's thread when it is over, whatever way.
     */
    public synchronized void start(Groups groups, Supplier<Map<String, String>> translated, Runnable ended) {
        if (running()) {
            return;
        }
        state = "waiting";
        problem = null;
        images = 0;
        bytes = 0;
        totalBytes = 0;
        stop = false;
        Thread copy = new Thread(() -> {
            try {
                String end = copy(groups.get(), translated.get());
                finish(end, null);
            } catch (Problem e) {
                finish("failed", e.getMessage());
            } catch (InterruptedException e) {
                finish("stopped", null);
            } catch (RuntimeException e) {
                e.printStackTrace();
                finish("failed", String.valueOf(e.getMessage()));
            }
            ended.run();
        }, "images-import");
        copy.setDaemon(true);
        copy.start();
    }

    private synchronized void finish(String end, String why) {
        state = end;
        problem = why;
    }

    /** The copy cannot go on. The message is one of the fixed texts that shell.js translates. */
    private static final class Problem extends Exception {
        Problem(String message) {
            super(message);
        }
    }

    private record Image(String id, String size) {}

    private String copy(List<Collection<String>> groups, Map<String, String> translated)
            throws InterruptedException, Problem {
        long held = cachedBytes();
        synchronized (this) {
            totalBytes = held;
        }
        long needed = held - cache.bytesOnDisk() + SPARE_BYTES;
        if (disk.getUsableSpace() < needed) {
            throw new Problem("There is not enough free space on this device to copy the images.");
        }
        ExecutorService pool = Executors.newFixedThreadPool(WORKERS);
        try {
            for (Collection<String> group : groups) {
                for (List<Image> kind : kinds(group, translated)) {
                    if (!copyKind(kind, pool)) {
                        return "stopped";
                    }
                }
            }
        } finally {
            pool.shutdownNow();
        }
        return "done";
    }

    /** The missing images of these cards by kind: the old app may hold one kind and not another. */
    private List<List<Image>> kinds(Collection<String> ids, Map<String, String> translated) {
        var art = new ArrayList<Image>();
        var shown = new ArrayList<Image>();
        var own = new ArrayList<Image>();
        for (String id : ids) {
            if (id == null || id.isBlank() || Catalog.isScriptOnly(id)) {
                continue;
            }
            want(art, id, "art_crop");
            String other = translated.get(id);
            if (other != null) {
                want(shown, other, "normal");
            }
            want(own, id, "normal");
        }
        return List.of(shown, own, art);
    }

    private void want(List<Image> list, String id, String size) {
        if (!cache.has(id, size)) {
            list.add(new Image(id, size));
        }
    }

    /** False when the person stopped the copy. */
    private boolean copyKind(List<Image> wanted, ExecutorService pool) throws InterruptedException, Problem {
        int empty = 0;
        int tries = 0;
        long before = cachedBytes();
        for (int from = 0; from < wanted.size() && empty < EMPTY_CHUNKS; from += CHUNK) {
            List<Image> chunk = wanted.subList(from, Math.min(from + CHUNK, wanted.size()));
            var asked = new ArrayList<Future<Long>>();
            for (Image image : chunk) {
                asked.add(pool.submit((Callable<Long>) () -> copyOne(image)));
            }
            long got = 0;
            boolean lost = false;
            for (Future<Long> one : asked) {
                try {
                    got += one.get();
                } catch (ExecutionException e) {
                    lost = true;
                }
            }
            if (disk.getUsableSpace() < SPARE_BYTES / 2) {
                throw new Problem("There is not enough free space on this device to copy the images.");
            }
            long after = cachedBytes();
            synchronized (this) {
                if (stop) {
                    return false;
                }
                totalBytes = Math.max(totalBytes, after);
            }
            if (lost && ++tries < CHUNK_TRIES) {
                // The old app went away in the middle and is back now: ask for the rest of this chunk again.
                wanted.removeAll(chunk.stream().filter(image -> cache.has(image.id(), image.size())).toList());
                from -= CHUNK;
            } else {
                tries = 0;
                // Everything it sent was new to it as well. (Its counter also jumps while it counts its files at start.)
                long fresh = after - before;
                empty = got == 0 || fresh >= got * 9 / 10 && fresh <= got * 11 / 10 ? empty + 1 : 0;
            }
            before = after;
        }
        return true;
    }

    /** The bytes copied; 0 for an image the old app does not have and cannot get. Throws when it does not answer. */
    private long copyOne(Image image) throws IOException {
        if (cache.has(image.id(), image.size())) {
            return 0;
        }
        HttpURLConnection connection = open("/api/cards/" + URLEncoder.encode(image.id(), "UTF-8") + "/image?size="
                + image.size(), 45_000);
        if (connection.getResponseCode() != 200) {
            try (InputStream error = connection.getErrorStream()) {
                if (error != null) {
                    Io.readAll(error);
                }
            }
            return 0;
        }
        byte[] body;
        try (InputStream in = connection.getInputStream()) {
            body = Io.readAll(in);
        }
        // Any app could answer on that port: take pictures only.
        boolean jpeg = body.length > 3 && body.length <= LARGEST_IMAGE
                && (body[0] & 0xff) == 0xff && (body[1] & 0xff) == 0xd8;
        if (!jpeg) {
            return 0;
        }
        cache.store(image.id(), image.size(), body);
        synchronized (this) {
            images++;
            bytes += body.length;
        }
        return body.length;
    }

    /** What the old app says it holds. Waits while it does not answer: Android stops it when it is not on screen. */
    private long cachedBytes() throws InterruptedException, Problem {
        long deadline = System.nanoTime() + patienceMillis * 1_000_000;
        while (true) {
            synchronized (this) {
                if (stop) {
                    throw new InterruptedException();
                }
            }
            try {
                HttpURLConnection connection = open("/api/mobile/status", 15_000);
                if (connection.getResponseCode() == 200) {
                    try (InputStream in = connection.getInputStream()) {
                        JsonObject status = JsonParser.parseString(Io.readText(in)).getAsJsonObject();
                        long held = status.getAsJsonObject("images").get("cached_bytes").getAsLong();
                        synchronized (this) {
                            state = "running";
                        }
                        return held;
                    }
                }
            } catch (IOException | RuntimeException e) {
                // Not started yet, or put to sleep by Android: ask again below.
            }
            if (System.nanoTime() > deadline) {
                throw new Problem("The old app did not answer. Open it, leave it on the screen and try again.");
            }
            synchronized (this) {
                state = "waiting";
                wait(retryMillis);
            }
        }
    }

    private HttpURLConnection open(String path, int readTimeout) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(oldApp + path).openConnection();
        connection.setConnectTimeout(3_000);
        connection.setReadTimeout(readTimeout);
        // The old app's server holds the end of an answer back for 40 ms while it keeps the connection open.
        connection.setRequestProperty("Connection", "close");
        return connection;
    }
}
