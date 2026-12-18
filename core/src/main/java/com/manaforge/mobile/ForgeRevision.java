package com.manaforge.mobile;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * The pinned Forge commit this build was made with. The value is written to /manaforge-build.properties by the
 * :core build from the manaforge.forgeRevision property in gradle.properties.
 */
public final class ForgeRevision {

    private static final String RESOURCE = "/manaforge-build.properties";

    private ForgeRevision() {}

    public static String current() {
        try (InputStream in = ForgeRevision.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException(RESOURCE + " is missing from the classpath; build :core with Gradle");
            }
            var properties = new Properties();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            String revision = properties.getProperty("forge.revision");
            if (revision == null || revision.isBlank()) {
                throw new IllegalStateException("forge.revision is missing from " + RESOURCE);
            }
            return revision.strip();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read " + RESOURCE, e);
        }
    }
}
