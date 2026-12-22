package com.manaforge.mobile.images;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.FileNotFoundException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The bulk downloader counts only cards that have a Scryfall picture; script-only catalog rows are skipped. */
class ImageDownloaderTest {

    @TempDir
    Path dir;

    @Test
    void missingAndDownloadSkipScriptOnlyCards() throws Exception {
        String real = "85b7aef6-33fd-45ff-bbe7-1e943e43bb19";
        String scriptOnly = "3b7d217f-0d20-34fe-b201-eb0cb6d03beb";
        List<String> fetched = new CopyOnWriteArrayList<>();
        ImageCache cache = new ImageCache(new File(dir.toFile(), "images"), null, (id, size) -> {
            fetched.add(id + "/" + size);
            return new byte[] {1, 2, 3, 4};
        });
        assertTrue(cache.awaitCounters(5_000));

        ImageDownloader downloader = new ImageDownloader(cache);
        assertEquals(Set.of(real), downloader.missing(List.of(real, scriptOnly, scriptOnly)));
        assertEquals(0, downloader.missing(List.of(scriptOnly)).size(), "no picture to download is not missing");

        downloader.start("all", () -> List.of(real, scriptOnly));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!"done".equals(downloader.progress().state()) && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        ImageDownloader.Progress progress = downloader.progress();
        assertEquals("done", progress.state());
        assertEquals(1, progress.total(), "the script-only card is not queued");
        assertEquals(1, progress.done());
        assertEquals(0, progress.failed(), "nothing failed: the script-only card was never asked of Scryfall");
        assertEquals(8, progress.bytes());
        assertEquals(Set.of(real + "/normal", real + "/art_crop"), Set.copyOf(fetched));
    }

    @Test
    void theWholeCardComesInItsTranslatedPrintingAndTheArtInItsOwn() throws Exception {
        String english = "85b7aef6-33fd-45ff-bbe7-1e943e43bb19";
        String portuguese = "c0c88ac1-4141-4100-88e5-99721f59d3f9";
        List<String> fetched = new CopyOnWriteArrayList<>();
        ImageCache cache = new ImageCache(new File(dir.toFile(), "images"), null, (id, size) -> {
            fetched.add(id + "/" + size);
            return new byte[] {1};
        });
        ImageDownloader downloader = new ImageDownloader(cache, () -> Map.of(english, portuguese));

        downloader.start("decks", () -> List.of(english));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!"done".equals(downloader.progress().state()) && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(Set.of(portuguese + "/normal", english + "/art_crop"), Set.copyOf(fetched));
        assertEquals(0, downloader.missing(List.of(english)).size());
    }

    @Test
    void aScriptOnlyIdIsNotFoundWithoutAskingScryfall() throws Exception {
        String scriptOnly = "3b7d217f-0d20-34fe-b201-eb0cb6d03beb";
        List<String> fetched = new CopyOnWriteArrayList<>();
        ImageCache cache = new ImageCache(new File(dir.toFile(), "images"), null, (id, size) -> {
            fetched.add(id);
            return new byte[] {1};
        });
        assertTrue(cache.awaitCounters(5_000));

        assertThrows(FileNotFoundException.class, () -> cache.get(scriptOnly, "normal"));
        assertTrue(fetched.isEmpty(), "Scryfall is never asked for a script-only id");
    }
}
