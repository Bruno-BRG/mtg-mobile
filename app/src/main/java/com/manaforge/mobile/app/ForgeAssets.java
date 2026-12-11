package com.manaforge.mobile.app;

import android.content.Context;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Puts Forge's rules (forge-res.zip in the APK) on disk, where Forge reads them. Runs on the first start and again
 * when an update brings a different pack; otherwise it only compares two short version strings.
 * The result is files/forge/res/..., and files/forge is the folder the engine is given.
 */
final class ForgeAssets {

    private ForgeAssets() {}

    /** Extracts the pack if needed and returns the Forge folder. Blocking: call it off the main thread. */
    static File ensure(Context context, java.util.function.Consumer<String> progress) throws IOException {
        File forgeDir = new File(context.getFilesDir(), "forge");
        File marker = new File(forgeDir, "res.version");
        String wanted = readAsset(context, "forge-res.version");
        if (marker.isFile() && wanted.equals(read(marker))) {
            return forgeDir;
        }
        progress.accept("Preparing Forge's rules…");
        File staging = new File(context.getFilesDir(), "forge.staging");
        deleteTree(staging);
        long began = System.nanoTime();
        int files = 0;
        try (ZipInputStream zip = new ZipInputStream(context.getAssets().open("forge-res.zip"))) {
            byte[] buffer = new byte[1 << 16];
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                File target = new File(staging, entry.getName());
                if (!target.getCanonicalPath().startsWith(staging.getCanonicalPath() + File.separator)) {
                    throw new IOException("Bad entry " + entry.getName());
                }
                if (entry.isDirectory()) {
                    target.mkdirs();
                    continue;
                }
                target.getParentFile().mkdirs();
                try (OutputStream out = new BufferedOutputStream(new FileOutputStream(target), 1 << 16)) {
                    for (int read; (read = zip.read(buffer)) > 0; ) {
                        out.write(buffer, 0, read);
                    }
                }
                files++;
            }
        }
        // Swap in the new pack only once it is complete, so a crash mid-extraction never leaves half a rule set.
        // Forge writes its preferences to forge/data; they are kept.
        File oldRes = new File(forgeDir, "res");
        deleteTree(oldRes);
        forgeDir.mkdirs();
        if (!new File(staging, "res").renameTo(oldRes)) {
            throw new IOException("Could not move the Forge rules into place.");
        }
        deleteTree(staging);
        write(marker, wanted);
        progress.accept("Forge's rules ready: " + files + " files in "
                + (System.nanoTime() - began) / 1_000_000 + " ms");
        return forgeDir;
    }

    static String readAsset(Context context, String name) throws IOException {
        try (InputStream in = context.getAssets().open(name)) {
            return com.manaforge.mobile.util.Io.readText(in).trim();
        }
    }

    private static String read(File file) throws IOException {
        return new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim();
    }

    private static void write(File file, String text) throws IOException {
        java.nio.file.Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    static void deleteTree(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }
}
