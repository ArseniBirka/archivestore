package org.example.archivestore.db;

import java.sql.Connection;
import java.sql.Statement;

public final class Schema {
    private Schema() {}

    public static final String DEFAULT_WORKSPACE_ID = "default";
    public static final String DEFAULT_WORKSPACE_NAME = "Общее";

    public static void init(Connection c) {
        try (Statement st = c.createStatement()) {
            st.executeUpdate("PRAGMA foreign_keys = ON;");

            // ===== items =====
            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS items (
                  id TEXT PRIMARY KEY,
                  original_name TEXT NOT NULL,
                  archive_path TEXT NOT NULL,
                  added_at INTEGER NOT NULL,
                  size_bytes INTEGER NOT NULL,
                  description TEXT
                );
                """);

            // sha256 миграция
            try { st.executeUpdate("ALTER TABLE items ADD COLUMN sha256 TEXT;"); } catch (Exception ignored) {}

            st.executeUpdate("""
                CREATE UNIQUE INDEX IF NOT EXISTS idx_items_sha256_unique
                ON items(sha256);
                """);

            // tags / categories
            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS item_tags (
                  item_id TEXT NOT NULL,
                  tag TEXT NOT NULL,
                  PRIMARY KEY (item_id, tag),
                  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE
                );

                CREATE TABLE IF NOT EXISTS item_categories (
                  item_id TEXT NOT NULL,
                  category TEXT NOT NULL,
                  PRIMARY KEY (item_id, category),
                  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE
                );
                """);

            // ===== пользовательские поля =====
            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS fields (
                  name TEXT PRIMARY KEY,
                  display_name TEXT NOT NULL
                );
                """);

            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS item_fields (
                  item_id TEXT NOT NULL,
                  field_name TEXT NOT NULL,
                  value TEXT NOT NULL,
                  PRIMARY KEY (item_id, field_name),
                  FOREIGN KEY (item_id) REFERENCES items(id) ON DELETE CASCADE,
                  FOREIGN KEY (field_name) REFERENCES fields(name) ON DELETE CASCADE ON UPDATE CASCADE
                );
                """);

            // ===== НОВОЕ: workspaces (таблицы/разделы) =====
            st.executeUpdate("""
                CREATE TABLE IF NOT EXISTS workspaces (
                  id TEXT PRIMARY KEY,
                  name TEXT NOT NULL,
                  created_at INTEGER NOT NULL
                );
                """);

            // Создадим дефолтный workspace "Общее"
            st.executeUpdate("""
                INSERT OR IGNORE INTO workspaces(id, name, created_at)
                VALUES('%s','%s', strftime('%%s','now')*1000);
                """.formatted(DEFAULT_WORKSPACE_ID, DEFAULT_WORKSPACE_NAME));

            // Миграция: workspace_id в items
            try { st.executeUpdate("ALTER TABLE items ADD COLUMN workspace_id TEXT;"); } catch (Exception ignored) {}

            // Проставим существующим записям workspace_id = default
            st.executeUpdate("""
                UPDATE items
                SET workspace_id = '%s'
                WHERE workspace_id IS NULL OR TRIM(workspace_id) = '';
                """.formatted(DEFAULT_WORKSPACE_ID));

            st.executeUpdate("""
                CREATE INDEX IF NOT EXISTS idx_items_workspace
                ON items(workspace_id);
                """);

        } catch (Exception e) {
            throw new RuntimeException("DB schema init failed", e);
        }
    }
}