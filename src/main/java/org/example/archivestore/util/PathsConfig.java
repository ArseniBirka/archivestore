package org.example.archivestore.util;

import java.nio.file.Path;

public final class PathsConfig {
    private PathsConfig() {}

    public static Path baseDir() {
        return Path.of(System.getProperty("user.home"), ".archivestore");
    }

    public static Path dbPath() {
        return baseDir().resolve("data").resolve("app.db");
    }

    public static Path storageZipDir() {
        return baseDir().resolve("storage").resolve("zip");
    }
}