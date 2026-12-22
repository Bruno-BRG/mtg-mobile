package com.manaforge.mobile.images;

import com.manaforge.mobile.store.Catalog;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Downloads many card images in the background for the "Baixar imagens" button, with progress the UI polls.
 * Two workers share the cache's rate limit of eight requests a second, under Scryfall's ten. Pausing keeps the queue;
 * a new start after a pause resumes it. Images already on the phone are skipped, so a run that stopped half way
 * restarts where it left off. A card is done once both of its sizes (the table's normal and the covers' art_crop)
 * are on the phone.
 */
public final class ImageDownloader {

    /** What the progress bar shows. bytes counts what was downloaded in this run, both sizes together. */
    public record Progress(String state, String scope, int total, int done, int failed, long bytes, long startedAt,
            String lastError) {}

    private static final int WORKERS = 2;

    private final ImageCache cache;
    /** The printings the table shows in another language, by the id of the one they stand for. */
    private final Supplier<Map<String, String>> translated;
    /** Of the queued cards, the printing to fetch the normal image of where it is another one. */
    private final Map<String, String> shown = new ConcurrentHashMap<>();
    private final ArrayDeque<String> queue = new ArrayDeque<>();
    private final Map<String, Integer> missingCache = new ConcurrentHashMap<>();
    private String state = "idle";
    private String scope = "";
    private int total;
    private int done;
    private int failed;
    private long bytes;
    private long startedAt;
    private String lastError;
    private int running;

    public ImageDownloader(ImageCache cache) {
        this(cache, Map::of);
    }

    public ImageDownloader(ImageCache cache, Supplier<Map<String, String>> translated) {
        this.cache = cache;
        this.translated = translated;
    }

    /**
     * Ids among these still missing at least one size, the normal one the table uses and the art_crop of the covers.
     * Script-only catalog rows (no Scryfall printing, so no picture) are left out.
     */
    public LinkedHashSet<String> missing(Collection<String> scryfallIds) {
        return missing(scryfallIds, translated.get());
    }

    private LinkedHashSet<String> missing(Collection<String> scryfallIds, Map<String, String> printings) {
        var missing = new LinkedHashSet<String>();
        for (String id : scryfallIds) {
            if (id == null || id.isBlank() || Catalog.isScriptOnly(id)) {
                continue;
            }
            for (String size : ImageCache.SIZES) {
                if (!cache.has(imageId(id, size, printings), size)) {
                    missing.add(id);
                    break;
                }
            }
        }
        return missing;
    }

    /** Whose picture of this size the card needs. The art has no text, so only the whole card is translated. */
    private static String imageId(String id, String size, Map<String, String> printings) {
        return "normal".equals(size) ? printings.getOrDefault(id, id) : id;
    }

    /**
     * The missing count for a named set, computed once and kept until a download batch finishes or the set changes
     * (sync calls {@link #invalidateMissing()}). The status endpoint polls this every few seconds.
     */
    public int cachedMissing(String key, Supplier<Collection<String>> ids) {
        return missingCache.computeIfAbsent(key, ignored -> missing(ids.get()).size());
    }

    /** Forgets the cached missing counts: the decks or the catalog changed, so they must be counted again. */
    public void invalidateMissing() {
        missingCache.clear();
    }

    /** Starts (or resumes) downloading what ids() lists that is still missing. */
    public synchronized Progress start(String newScope, Supplier<Collection<String>> ids) {
        if ("running".equals(state)) {
            return progress();
        }
        if (!"paused".equals(state) || !newScope.equals(scope)) {
            queue.clear();
            missingCache.clear();
            shown.clear();
            Map<String, String> printings = translated.get();
            for (String id : missing(ids.get(), printings)) {
                queue.add(id);
                if (printings.containsKey(id)) {
                    shown.put(id, printings.get(id));
                }
            }
            scope = newScope;
            total = queue.size();
            done = 0;
            failed = 0;
            bytes = 0;
            lastError = null;
            startedAt = System.currentTimeMillis();
        }
        state = queue.isEmpty() ? "done" : "running";
        if (queue.isEmpty()) {
            invalidateMissing();
        }
        for (int i = 0; i < WORKERS && !queue.isEmpty(); i++) {
            running++;
            Thread worker = new Thread(this::work, "images-" + i);
            worker.setDaemon(true);
            worker.start();
        }
        return progress();
    }

    public synchronized Progress pause() {
        if ("running".equals(state)) {
            state = "paused";
        }
        return progress();
    }

    public synchronized Progress progress() {
        return new Progress(state, scope, total, done, failed, bytes, startedAt, lastError);
    }

    private void work() {
        try {
            while (true) {
                String id;
                synchronized (this) {
                    if (!"running".equals(state) || queue.isEmpty()) {
                        return;
                    }
                    id = queue.poll();
                }
                long downloaded = 0;
                boolean incomplete = false;
                for (String size : ImageCache.SIZES) {
                    String image = imageId(id, size, shown);
                    if (cache.has(image, size)) {
                        continue;
                    }
                    try {
                        downloaded += cache.download(image, size).length;
                    } catch (FileNotFoundException e) {
                        incomplete = true;
                    } catch (IOException e) {
                        incomplete = true;
                        synchronized (this) {
                            lastError = e.getMessage();
                        }
                    }
                }
                synchronized (this) {
                    done++;
                    bytes += downloaded;
                    if (incomplete) {
                        failed++;
                    }
                }
            }
        } finally {
            synchronized (this) {
                running--;
                if (running == 0 && "running".equals(state)) {
                    state = "done";
                    missingCache.clear();
                }
            }
        }
    }

    /** The progress as the API sends it. */
    public Map<String, Object> view(int missingNow) {
        Progress p = progress();
        return Map.of("state", p.state(), "scope", p.scope(), "total", p.total(), "done", p.done(), "failed",
                p.failed(), "bytes", p.bytes(), "missing", missingNow,
                "last_error", p.lastError() == null ? "" : p.lastError());
    }
}
