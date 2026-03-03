package org.example.archivestore.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

public class FieldRepository {
    private final Connection c;

    public FieldRepository(Connection c) {
        this.c = c;
    }

    public record Field(String name, String displayName) {}

    public List<Field> list() {
        String sql = "SELECT name, display_name FROM fields ORDER BY display_name COLLATE NOCASE ASC";
        try (PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<Field> out = new ArrayList<>();
            while (rs.next()) {
                out.add(new Field(rs.getString("name"), rs.getString("display_name")));
            }
            return out;
        } catch (Exception e) {
            throw new RuntimeException("field list failed", e);
        }
    }

    public void add(String displayName) {
        String key = norm(displayName);
        if (key.isBlank()) throw new IllegalArgumentException("Field name is empty");

        try (PreparedStatement ps = c.prepareStatement("""
            INSERT INTO fields(name, display_name) VALUES(?,?)
            """)) {
            ps.setString(1, key);
            ps.setString(2, displayName.trim());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException("field add failed (maybe already exists): " + displayName, e);
        }
    }

    public void rename(String oldDisplayOrKey, String newDisplayName) {
        String oldKey = norm(oldDisplayOrKey);
        String newKey = norm(newDisplayName);
        if (oldKey.isBlank() || newKey.isBlank()) throw new IllegalArgumentException("Bad field names");

        try (PreparedStatement ps = c.prepareStatement("""
            UPDATE fields SET name = ?, display_name = ? WHERE name = ?
            """)) {
            ps.setString(1, newKey);
            ps.setString(2, newDisplayName.trim());
            ps.setString(3, oldKey);
            int n = ps.executeUpdate();
            if (n == 0) throw new IllegalArgumentException("Field not found: " + oldDisplayOrKey);
        } catch (Exception e) {
            throw new RuntimeException("field rename failed", e);
        }
    }

    public void delete(String displayOrKey) {
        String key = norm(displayOrKey);
        if (key.isBlank()) throw new IllegalArgumentException("Bad field name");

        try (PreparedStatement ps = c.prepareStatement("DELETE FROM fields WHERE name = ?")) {
            ps.setString(1, key);
            int n = ps.executeUpdate();
            if (n == 0) throw new IllegalArgumentException("Field not found: " + displayOrKey);
        } catch (Exception e) {
            throw new RuntimeException("field delete failed", e);
        }
    }

    private static String norm(String s) {
        return s == null ? "" : s.trim().toLowerCase();
    }
}