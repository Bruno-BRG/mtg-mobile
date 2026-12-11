package com.manaforge.mobile.images;

import com.manaforge.mobile.store.Catalog;
import com.manaforge.mobile.util.Io;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.util.Optional;
import java.util.Set;

/**
 * Card images on the phone, one file per Scryfall id and size under files/images. The app never ships or hosts
 * images: a missing one comes straight from Scryfall to the phone. Scryfall asks clients for a User-Agent of their own
 * and at most about ten requests a second; ImageDownloader keeps to that for bulk downloads.
 */
public final class ImageCache {

    public static final Set<String> SIZES = Set.of("normal", "art_crop");
    static final String USER_AGENT = "ManaForgeMobile/0.1 (+https://github.com/manaforge)";

    /** Thrown when Scryfall cannot be reached or answers with an error; the API maps it to 502. */
    public static final class Unreachable extends IOException {
        Unreachable(String message) {
            super(message);
        }
    }

    private final File root;
    private final Catalog catalog;

    public ImageCache(File root, Catalog catalog) {
        this.root = root;
        this.catalog = catalog;
        root.mkdirs();
    }

    public File file(String scryfallId, String size) {
        String safe = scryfallId.replaceAll("[^a-zA-Z0-9-]", "");
        String prefix = safe.length() >= 2 ? safe.substring(0, 2) : "_";
        return new File(root, size + File.separator + prefix + File.separator + safe + ".jpg");
    }

    public boolean has(String scryfallId, String size) {
        return file(scryfallId, size).isFile();
    }

    /** The image bytes from the cache, or empty when the phone does not have it. */
    public Optional<byte[]> cached(String scryfallId, String size) throws IOException {
        File file = file(scryfallId, size);
        return file.isFile() ? Optional.of(Files.readAllBytes(file.toPath())) : Optional.empty();
    }

    /** The image, downloading it from Scryfall first if the phone does not have it. */
    public byte[] get(String scryfallId, String size) throws IOException {
        Optional<byte[]> cached = cached(scryfallId, size);
        return cached.isPresent() ? cached.get() : download(scryfallId, size);
    }

    /** Downloads one image into the cache and answers its bytes. */
    public byte[] download(String scryfallId, String size) throws IOException {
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
            throw new java.io.FileNotFoundException(scryfallId);
        }
        if (status != 200) {
            connection.disconnect();
            throw new Unreachable("Scryfall answered " + status);
        }
        byte[] bytes;
        try (InputStream in = connection.getInputStream()) {
            bytes = Io.readAll(in);
        }
        File file = file(scryfallId, size);
        file.getParentFile().mkdirs();
        File partial = new File(file.getPath() + ".part");
        try (OutputStream out = new FileOutputStream(partial)) {
            out.write(bytes);
        }
        if (!partial.renameTo(file)) {
            partial.delete();
        }
        return bytes;
    }

    /** Bytes on disk for all cached images. */
    public long bytesOnDisk() {
        return sizeOf(root);
    }

    private static long sizeOf(File file) {
        File[] children = file.listFiles();
        if (children == null) {
            return file.isFile() ? file.length() : 0;
        }
        long total = 0;
        for (File child : children) {
            total += sizeOf(child);
        }
        return total;
    }
}
