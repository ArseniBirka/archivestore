package org.example.archivestore.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.*;

public class ItemFieldRepository {
    private final Connection c;

    public ItemFieldRepository(Connection c) {
        this.c = c;
    }

    public record FieldValue(String displayName, String key, String value) {}

    public void setValue(UUID itemId, String fieldDisplayOrKey, String value) {
        String key = norm(fieldDisplayOrKey);
        if (key.isBlank()) throw new IllegalArgumentException("Field name is empty");
        if (value == null) throw new IllegalArgumentException("Value is null");

        // Проверим что поле существует
        if (!fieldExists(key)) {
            throw new IllegalArgumentException("Field not found: " + fieldDisplayOrKey + " (create it with: field add \"...\")");
        }

        try (PreparedStatement ps = c.prepareStatement("""
            INSERT INTO item_fields(item_id, field_name, value)
            VALUES(?,?,?)
            ON CONFLICT(item_id, field_name) DO UPDATE SET value = excluded.value
            """)) {
            ps.setString(1, itemId.toString());
            ps.setString(2, key);
            ps.setString(3, value.trim());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException("setValue failed", e);
        }
    }

    public List<FieldValue> listValues(UUID itemId) {
        String sql = """
            SELECT f.display_name, f.name, v.value
            FROM item_fields v
            JOIN fields f ON f.name = v.field_name
            WHERE v.item_id = ?
            ORDER BY f.display_name COLLATE NOCASE ASC
            """;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, itemId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                List<FieldValue> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(new FieldValue(
                            rs.getString(1),
                            rs.getString(2),
                            rs.getString(3)
                    ));
                }
                return out;
            }
        } catch (Exception e) {
            throw new RuntimeException("listValues failed", e);
        }
    }

    private boolean fieldExists(String key) {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM fields WHERE name = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (Exception e) {
            throw new RuntimeException("fieldExists failed", e);
        }
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase();
    }
}