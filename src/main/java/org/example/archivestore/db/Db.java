package org.example.archivestore.db;

import org.example.archivestore.util.PathsConfig;

import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public final class Db {
    private Db() {}

    public static Connection connect() throws SQLException {
        try {
            Files.createDirectories(PathsConfig.dbPath().getParent());
        } catch (Exception e) {
            throw new RuntimeException("Cannot create DB folder", e);
        }
        String url = "jdbc:sqlite:" + PathsConfig.dbPath();
        return DriverManager.getConnection(url);
    }
}