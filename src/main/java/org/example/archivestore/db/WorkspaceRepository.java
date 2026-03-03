package org.example.archivestore.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

public class WorkspaceRepository {
    private final Connection c;

    public WorkspaceRepository(Connection c) {
        this.c = c;
    }

    public record Workspace(String id, String name) {
        @Override
        public String toString() {
            return name;
        }
    }

    public List<Workspace> list() {
        String sql = "SELECT id, name FROM workspaces ORDER BY (id = ?) DESC, name COLLATE NOCASE ASC";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, Schema.DEFAULT_WORKSPACE_ID);
            try (ResultSet rs = ps.executeQuery()) {
                List<Workspace> out = new ArrayList<>();
                while (rs.next()) out.add(new Workspace(rs.getString(1), rs.getString(2)));
                return out;
            }
        } catch (Exception e) {
            throw new RuntimeException("workspaces list failed", e);
        }
    }

    public String create(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isBlank()) throw new IllegalArgumentException("Workspace name is empty");

        String id = "ws_" + System.currentTimeMillis();
        try (PreparedStatement ps = c.prepareStatement("""
            INSERT INTO workspaces(id, name, created_at) VALUES(?,?,?)
            """)) {
            ps.setString(1, id);
            ps.setString(2, n);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
            return id;
        } catch (Exception e) {
            throw new RuntimeException("workspace create failed", e);
        }
    }

    public void rename(String id, String newName) {
        String n = newName == null ? "" : newName.trim();
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Bad id");
        if (n.isBlank()) throw new IllegalArgumentException("New name is empty");
        if (Schema.DEFAULT_WORKSPACE_ID.equals(id)) throw new IllegalArgumentException("Нельзя переименовать 'Общее'");

        try (PreparedStatement ps = c.prepareStatement("UPDATE workspaces SET name = ? WHERE id = ?")) {
            ps.setString(1, n);
            ps.setString(2, id);
            int updated = ps.executeUpdate();
            if (updated == 0) throw new IllegalArgumentException("Workspace not found: " + id);
        } catch (Exception e) {
            throw new RuntimeException("workspace rename failed", e);
        }
    }

    /**
     * Удаление workspace:
     * чтобы было просто и безопасно — все items из него переносим в DEFAULT ("Общее"),
     * потом удаляем workspace.
     */
    public void delete(String id) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Bad id");
        if (Schema.DEFAULT_WORKSPACE_ID.equals(id)) throw new IllegalArgumentException("Нельзя удалить 'Общее'");

        try {
            c.setAutoCommit(false);

            try (PreparedStatement move = c.prepareStatement("""
                UPDATE items SET workspace_id = ? WHERE workspace_id = ?
                """)) {
                move.setString(1, Schema.DEFAULT_WORKSPACE_ID);
                move.setString(2, id);
                move.executeUpdate();
            }

            try (PreparedStatement ps = c.prepareStatement("DELETE FROM workspaces WHERE id = ?")) {
                ps.setString(1, id);
                int n = ps.executeUpdate();
                if (n == 0) throw new IllegalArgumentException("Workspace not found: " + id);
            }

            c.commit();
        } catch (Exception e) {
            try { c.rollback(); } catch (Exception ignored) {}
            throw new RuntimeException("workspace delete failed", e);
        } finally {
            try { c.setAutoCommit(true); } catch (Exception ignored) {}
        }
    }
}