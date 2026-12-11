package com.manaforge.mobile.sync;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Asks the server which app version is current. The manifest (GET /api/mobile/manifest, see docs/SYNC.md) names the
 * newest APK with its version code, address, SHA-256 and notes. A newer version code means an update; the app file
 * is downloaded, checked against the SHA-256, and handed to the platform to install.
 */
public final class UpdateChecker {

    /** One check's answer. message explains a check that could not tell. */
    public record Check(boolean available, String version, int versionCode, String notes, String apkUrl,
            String sha256, boolean required, String message) {

        static Check none(String message) {
            return new Check(false, null, 0, null, null, null, false, message);
        }
    }

    private final RemoteClient remote;
    private final int installedVersionCode;
    private volatile Check last = Check.none(null);

    public UpdateChecker(RemoteClient remote, int installedVersionCode) {
        this.remote = remote;
        this.installedVersionCode = installedVersionCode;
    }

    public Check last() {
        return last;
    }

    public Check check() throws IOException {
        JsonElement manifest;
        try {
            manifest = remote.getJson("/api/mobile/manifest");
        } catch (RemoteClient.Status e) {
            last = Check.none(e.code == 404 ? "The server does not publish app updates yet." : e.getMessage());
            return last;
        }
        JsonObject app = manifest.getAsJsonObject().getAsJsonObject("app");
        int code = app.get("version_code").getAsInt();
        String version = app.get("version_name").getAsString();
        boolean newer = code > installedVersionCode;
        int minimum = app.has("min_version_code") ? app.get("min_version_code").getAsInt() : 0;
        last = new Check(newer, version, code, app.has("notes") ? app.get("notes").getAsString() : "",
                app.get("apk_url").getAsString(), app.get("sha256").getAsString().toLowerCase(java.util.Locale.ROOT),
                installedVersionCode < minimum, newer ? null : "This is the newest version.");
        return last;
    }

    /** Downloads the update to target and checks its SHA-256. Throws, and deletes the file, when it does not match. */
    public File download(Check check, File target) throws IOException {
        HttpURLConnection connection = remote.open(check.apkUrl());
        connection.setRequestProperty("Accept", "application/vnd.android.package-archive,*/*");
        if (connection.getResponseCode() != 200) {
            throw new IOException("The update download failed: " + connection.getResponseCode());
        }
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        target.getParentFile().mkdirs();
        try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(target)) {
            byte[] buffer = new byte[1 << 16];
            for (int read; (read = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, read);
                out.write(buffer, 0, read);
            }
        }
        String actual = hex(digest.digest());
        if (!actual.equals(check.sha256())) {
            target.delete();
            throw new IOException("The downloaded update does not match its SHA-256. Nothing was installed.");
        }
        return target;
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder();
        for (byte b : bytes) {
            out.append(String.format("%02x", b));
        }
        return out.toString();
    }
}
