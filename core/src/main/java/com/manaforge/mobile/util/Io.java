package com.manaforge.mobile.util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** Stream helpers. InputStream.readAllBytes and transferTo only exist from Android 13, and this runs on older phones. */
public final class Io {

    private Io() {}

    public static byte[] readAll(InputStream in) throws IOException {
        var out = new ByteArrayOutputStream();
        copy(in, out);
        return out.toByteArray();
    }

    public static String readText(InputStream in) throws IOException {
        return new String(readAll(in), StandardCharsets.UTF_8);
    }

    public static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[1 << 16];
        long total = 0;
        for (int read; (read = in.read(buffer)) > 0; ) {
            out.write(buffer, 0, read);
            total += read;
        }
        return total;
    }
}
