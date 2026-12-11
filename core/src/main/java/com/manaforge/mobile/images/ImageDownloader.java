package com.manaforge.mobile.images;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Downloads many card images in the background for the "Baixar imagens" button, with progress the UI polls.
 * Two workers share a rate limit of eight requests a second, under Scryfall's ten. Pausing keeps the queue; a new
 * start after a pause resumes it. Images already on the phone are skipped, so a run that stopped half way restarts
 * where it left off.
 */
public final class ImageDownloader {

    /** What the progress bar shows. bytes counts what was downloaded in this run. */
    public record Progress(String state, String scope, int total, int done, int failed, long bytes, long startedAt,
            String lastError) {}

    private static final int WORKERS = 2;
    private static final long MIN_GAP_NANOS = 125_000_000L;

    private final ImageCache cache;
    private final ArrayDeque<String> queue = new ArrayDeque<>();
    private String state = "idle";
    private String scope = "";
    private int total;
    private int done;
    private int failed;
    private long bytes;
    private long startedAt;
    private String lastError;
    private long nextSlot;
    private int running;

    public ImageDownloader(ImageCache cache) {
        this.cache = cache;
    }

    /** Ids among these that are not on the phone yet, in the normal size the table uses. */
    public LinkedHashSet<String> missing(Collection<String> scryfallIds) {
        var missing = new LinkedHashSet<String>();
        for (String id : scryfallIds) {
            if (id != null && !id.isBlank() && !cache.has(id, "normal")) {
                missing.add(id);
            }
        }
        return missing;
    }

    /** Starts (or resumes) downloading what ids() lists that is still missing. */
    public synchronized Progress start(String newScope, Supplier<Collection<String>> ids) {
        if ("running".equals(state)) {
            return progress();
        }
        if (!"paused".equals(state) || !newScope.equals(scope)) {
            queue.clear();
            queue.addAll(missing(ids.get()));
            scope = newScope;
            total = queue.size();
            done = 0;
            failed = 0;
            bytes = 0;
            lastError = null;
            startedAt = System.currentTimeMillis();
        }
        state = queue.isEmpty() ? "done" : "running";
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
                long wait;
                synchronized (this) {
                    if (!"running".equals(state) || queue.isEmpty()) {
                        return;
                    }
                    id = queue.poll();
                    long now = System.nanoTime();
                    wait = Math.max(0, nextSlot - now);
                    nextSlot = Math.max(now, nextSlot) + MIN_GAP_NANOS;
                }
                if (wait > 0) {
                    Thread.sleep(wait / 1_000_000, (int) (wait % 1_000_000));
                }
                try {
                    int size = cache.has(id, "normal") ? 0 : cache.download(id, "normal").length;
                    synchronized (this) {
                        done++;
                        bytes += size;
                    }
                } catch (FileNotFoundException e) {
                    synchronized (this) {
                        done++;
                        failed++;
                    }
                } catch (IOException e) {
                    synchronized (this) {
                        failed++;
                        done++;
                        lastError = e.getMessage();
                    }
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            synchronized (this) {
                running--;
                if (running == 0 && "running".equals(state)) {
                    state = "done";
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
