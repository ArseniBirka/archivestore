package org.example.archivestore.db;

import org.example.archivestore.domain.StoredItem;

import java.nio.file.Path;
import java.sql.*;
import java.time.Instant;
import java.util.*;

public class ItemRepository {
    private final Connection c;

    public ItemRepository(Connection c) {
        this.c = c;
    }

    // ===== маленькие DTO для stats/dupes =====
    public record NameCount(String name, long count) {}
    public record NameCountBytes(String name, long count, long bytes) {}
    public record DupeEntry(UUID id, String name, Path archivePath, Instant addedAt) {}
    public record DupeGroup(String sha256, long count, List<DupeEntry> entries) {}

    // ===== CRUD =====

    public Optional<StoredItem> findBySha256(String sha256) {
        String sql = """
            SELECT id, original_name, archive_path, added_at, size_bytes, description, sha256
            FROM items
            WHERE sha256 = ?
            LIMIT 1
            """;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sha256);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                UUID id = UUID.fromString(rs.getString("id"));
                return Optional.of(new StoredItem(
                        id,
                        rs.getString("original_name"),
                        Path.of(rs.getString("archive_path")),
                        Instant.ofEpochMilli(rs.getLong("added_at")),
                        rs.getLong("size_bytes"),
                        rs.getString("description"),
                        rs.getString("sha256"),
                        loadTags(id),
                        loadCategories(id)
                ));
            }
        } catch (Exception e) {
            throw new RuntimeException("findBySha256 failed", e);
        }
    }

    public Optional<StoredItem> findById(UUID id) {
        String sql = """
            SELECT id, original_name, archive_path, added_at, size_bytes, description, sha256
            FROM items
            WHERE id = ?
            """;

        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();

                return Optional.of(new StoredItem(
                        UUID.fromString(rs.getString("id")),
                        rs.getString("original_name"),
                        Path.of(rs.getString("archive_path")),
                        Instant.ofEpochMilli(rs.getLong("added_at")),
                        rs.getLong("size_bytes"),
                        rs.getString("description"),
                        rs.getString("sha256"),
                        loadTags(id),
                        loadCategories(id)
                ));
            }
        } catch (Exception e) {
            throw new RuntimeException("findById failed", e);
        }
    }

    public void deleteById(UUID id) {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM items WHERE id = ?")) {
            ps.setString(1, id.toString());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException("Delete failed", e);
        }
    }

    public List<StoredItem> listWhereShaIsNull() {
        String sql = """
            SELECT id, original_name, archive_path, added_at, size_bytes, description, sha256
            FROM items
            WHERE sha256 IS NULL OR TRIM(sha256) = ''
            ORDER BY added_at ASC
            """;
        try (PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {

            List<StoredItem> out = new ArrayList<>();
            while (rs.next()) {
                UUID id = UUID.fromString(rs.getString("id"));
                out.add(new StoredItem(
                        id,
                        rs.getString("original_name"),
                        Path.of(rs.getString("archive_path")),
                        Instant.ofEpochMilli(rs.getLong("added_at")),
                        rs.getLong("size_bytes"),
                        rs.getString("description"),
                        rs.getString("sha256"),
                        loadTags(id),
                        loadCategories(id)
                ));
            }
            return out;
        } catch (Exception e) {
            throw new RuntimeException("listWhereShaIsNull failed", e);
        }
    }

    public void updateSha256(UUID id, String sha256) {
        try (PreparedStatement ps = c.prepareStatement("UPDATE items SET sha256 = ? WHERE id = ?")) {
            ps.setString(1, sha256);
            ps.setString(2, id.toString());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException("updateSha256 failed", e);
        }
    }
    public void updateDescription(UUID id, String description) {
        try (PreparedStatement ps = c.prepareStatement("UPDATE items SET description = ? WHERE id = ?")) {
            ps.setString(1, description);
            ps.setString(2, id.toString());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException("updateDescription failed", e);
        }
    }

    public void insert(StoredItem item) {
        try {
            c.setAutoCommit(false);

            try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO items(id, original_name, archive_path, added_at, size_bytes, description, sha256)
                VALUES(?,?,?,?,?,?,?)
                """)) {
                ps.setString(1, item.id().toString());
                ps.setString(2, item.originalName());
                ps.setString(3, item.archivePath().toString());
                ps.setLong(4, item.addedAt().toEpochMilli());
                ps.setLong(5, item.sizeBytes());
                ps.setString(6, item.description());
                ps.setString(7, item.sha256());
                ps.executeUpdate();
            }

            upsertTags(item.id(), item.tags());
            upsertCategories(item.id(), item.categories());

            c.commit();
        } catch (Exception e) {
            try { c.rollback(); } catch (Exception ignored) {}
            throw new RuntimeException("Insert failed", e);
        } finally {
            try { c.setAutoCommit(true); } catch (Exception ignored) {}
        }
    }

    private void upsertTags(UUID id, Set<String> tags) throws SQLException {
        if (tags == null) return;
        try (PreparedStatement ps = c.prepareStatement("""
            INSERT OR IGNORE INTO item_tags(item_id, tag) VALUES(?,?)
            """)) {
            for (String t : tags) {
                String tag = norm(t);
                if (tag.isEmpty()) continue;
                ps.setString(1, id.toString());
                ps.setString(2, tag);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void upsertCategories(UUID id, Set<String> cats) throws SQLException {
        if (cats == null) return;
        try (PreparedStatement ps = c.prepareStatement("""
            INSERT OR IGNORE INTO item_categories(item_id, category) VALUES(?,?)
            """)) {
            for (String v : cats) {
                String cat = norm(v);
                if (cat.isEmpty()) continue;
                ps.setString(1, id.toString());
                ps.setString(2, cat);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    // q: keyword; from/to: epoch millis (nullable); category: exact match or null
    // sort: date_desc, date_asc, name_asc, name_desc, size_asc, size_desc
    public List<StoredItem> search(String q, Long from, Long to, String category, String sort) {
        String orderBy = switch (sort == null ? "date_desc" : sort) {
            case "date_asc" -> "i.added_at ASC";
            case "name_asc" -> "i.original_name COLLATE NOCASE ASC";
            case "name_desc" -> "i.original_name COLLATE NOCASE DESC";
            case "size_asc" -> "i.size_bytes ASC";
            case "size_desc" -> "i.size_bytes DESC";
            default -> "i.added_at DESC";
        };

        String base = """
            SELECT DISTINCT i.id, i.original_name, i.archive_path, i.added_at, i.size_bytes, i.description, i.sha256
            FROM items i
            LEFT JOIN item_tags t ON t.item_id = i.id
            LEFT JOIN item_categories ic ON ic.item_id = i.id
            LEFT JOIN item_fields iv ON iv.item_id = i.id
            LEFT JOIN fields f ON f.name = iv.field_name
            WHERE 1=1
            """;

        List<Object> params = new ArrayList<>();
        StringBuilder where = new StringBuilder();

        if (q != null && !q.isBlank()) {
            where.append("""
                AND (
                    i.original_name LIKE ?
                    OR COALESCE(i.description,'') LIKE ?
                    OR COALESCE(t.tag,'') LIKE ?
                    OR COALESCE(ic.category,'') LIKE ?
                    OR COALESCE(iv.value,'') LIKE ?
                    OR COALESCE(f.display_name,'') LIKE ?
                )
                """);
            String like = "%" + q.trim() + "%";
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
            params.add(like);
        }
        if (from != null) {
            where.append(" AND i.added_at >= ?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND i.added_at <= ?");
            params.add(to);
        }
        if (category != null && !category.isBlank()) {
            where.append(" AND EXISTS (SELECT 1 FROM item_categories ic2 WHERE ic2.item_id = i.id AND ic2.category = ?)");
            params.add(norm(category));
        }

        String sql = base + where + " ORDER BY " + orderBy;

        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.size(); i++) {
                Object p = params.get(i);
                if (p instanceof Long l) ps.setLong(i + 1, l);
                else ps.setString(i + 1, p.toString());
            }

            List<StoredItem> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString("id"));
                    out.add(new StoredItem(
                            id,
                            rs.getString("original_name"),
                            Path.of(rs.getString("archive_path")),
                            Instant.ofEpochMilli(rs.getLong("added_at")),
                            rs.getLong("size_bytes"),
                            rs.getString("description"),
                            rs.getString("sha256"),
                            loadTags(id),
                            loadCategories(id)
                    ));
                }
            }
            return out;
        } catch (Exception e) {
            throw new RuntimeException("Search failed", e);
        }
    }

    public List<StoredItem> searchByField(String fieldDisplayOrKey, String valueQ, Long from, Long to, String category, String sort) {
        String fieldKey = norm(fieldDisplayOrKey);
        if (fieldKey.isBlank()) throw new IllegalArgumentException("field is empty");

        String orderBy = switch (sort == null ? "date_desc" : sort) {
            case "date_asc" -> "i.added_at ASC";
            case "name_asc" -> "i.original_name COLLATE NOCASE ASC";
            case "name_desc" -> "i.original_name COLLATE NOCASE DESC";
            case "size_asc" -> "i.size_bytes ASC";
            case "size_desc" -> "i.size_bytes DESC";
            default -> "i.added_at DESC";
        };

        String base = """
        SELECT DISTINCT i.id, i.original_name, i.archive_path, i.added_at, i.size_bytes, i.description, i.sha256
        FROM items i
        JOIN item_fields iv ON iv.item_id = i.id
        WHERE iv.field_name = ?
        """;

        List<Object> params = new ArrayList<>();
        params.add(fieldKey);

        StringBuilder where = new StringBuilder();

        if (valueQ != null && !valueQ.isBlank()) {
            where.append(" AND iv.value LIKE ?");
            params.add("%" + valueQ.trim() + "%");
        }

        if (from != null) {
            where.append(" AND i.added_at >= ?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND i.added_at <= ?");
            params.add(to);
        }
        if (category != null && !category.isBlank()) {
            where.append(" AND EXISTS (SELECT 1 FROM item_categories ic2 WHERE ic2.item_id = i.id AND ic2.category = ?)");
            params.add(norm(category));
        }

        String sql = base + where + " ORDER BY " + orderBy;

        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.size(); i++) {
                Object p = params.get(i);
                if (p instanceof Long l) ps.setLong(i + 1, l);
                else ps.setString(i + 1, p.toString());
            }

            List<StoredItem> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString("id"));
                    out.add(new StoredItem(
                            id,
                            rs.getString("original_name"),
                            Path.of(rs.getString("archive_path")),
                            Instant.ofEpochMilli(rs.getLong("added_at")),
                            rs.getLong("size_bytes"),
                            rs.getString("description"),
                            rs.getString("sha256"),
                            loadTags(id),
                            loadCategories(id)
                    ));
                }
            }
            return out;
        } catch (Exception e) {
            throw new RuntimeException("searchByField failed", e);
        }
    }

    private Set<String> loadTags(UUID id) throws SQLException {
        Set<String> s = new LinkedHashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT tag FROM item_tags WHERE item_id = ? ORDER BY tag")) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) s.add(rs.getString(1));
            }
        }
        return s;
    }

    private Set<String> loadCategories(UUID id) throws SQLException {
        Set<String> s = new LinkedHashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT category FROM item_categories WHERE item_id = ? ORDER BY category")) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) s.add(rs.getString(1));
            }
        }
        return s;
    }

    private static String norm(String x) {
        return x == null ? "" : x.trim().toLowerCase();
    }

    // ===== STATS =====

    public long countItems() {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM items");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (Exception e) {
            throw new RuntimeException("countItems failed", e);
        }
    }

    public long sumArchiveBytes() {
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(SUM(size_bytes),0) FROM items");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (Exception e) {
            throw new RuntimeException("sumArchiveBytes failed", e);
        }
    }

    public List<NameCount> categoryCounts() {
        String sql = """
            SELECT category, COUNT(*) AS cnt
            FROM item_categories
            GROUP BY category
            ORDER BY cnt DESC, category ASC
            """;
        try (PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<NameCount> out = new ArrayList<>();
            while (rs.next()) out.add(new NameCount(rs.getString("category"), rs.getLong("cnt")));
            return out;
        } catch (Exception e) {
            throw new RuntimeException("categoryCounts failed", e);
        }
    }

    public List<NameCountBytes> categorySizeStats() {
        String sql = """
            SELECT ic.category AS category,
                   COUNT(DISTINCT i.id) AS cnt,
                   COALESCE(SUM(i.size_bytes),0) AS bytes
            FROM item_categories ic
            JOIN items i ON i.id = ic.item_id
            GROUP BY ic.category
            ORDER BY bytes DESC, category ASC
            """;
        try (PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {

            List<NameCountBytes> out = new ArrayList<>();
            while (rs.next()) {
                out.add(new NameCountBytes(
                        rs.getString("category"),
                        rs.getLong("cnt"),
                        rs.getLong("bytes")
                ));
            }
            return out;
        } catch (Exception e) {
            throw new RuntimeException("categorySizeStats failed", e);
        }
    }

    public List<NameCount> tagCounts() {
        String sql = """
            SELECT tag, COUNT(*) AS cnt
            FROM item_tags
            GROUP BY tag
            ORDER BY cnt DESC, tag ASC
            """;
        try (PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            List<NameCount> out = new ArrayList<>();
            while (rs.next()) out.add(new NameCount(rs.getString("tag"), rs.getLong("cnt")));
            return out;
        } catch (Exception e) {
            throw new RuntimeException("tagCounts failed", e);
        }
    }

    // ===== DUPES =====

    public List<DupeGroup> duplicateShaGroups() {
        String sql = """
            SELECT sha256, COUNT(*) AS cnt
            FROM items
            WHERE sha256 IS NOT NULL AND TRIM(sha256) <> ''
            GROUP BY sha256
            HAVING cnt > 1
            ORDER BY cnt DESC
            """;
        try (PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {

            List<DupeGroup> groups = new ArrayList<>();
            while (rs.next()) {
                String sha = rs.getString("sha256");
                long cnt = rs.getLong("cnt");
                groups.add(new DupeGroup(sha, cnt, loadDupeEntries(sha)));
            }
            return groups;
        } catch (Exception e) {
            throw new RuntimeException("duplicateShaGroups failed", e);
        }
    }

    private List<DupeEntry> loadDupeEntries(String sha256) throws SQLException {
        String sql = """
            SELECT id, original_name, archive_path, added_at
            FROM items
            WHERE sha256 = ?
            ORDER BY added_at ASC
            """;
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, sha256);
            try (ResultSet rs = ps.executeQuery()) {
                List<DupeEntry> out = new ArrayList<>();
                while (rs.next()) {
                    out.add(new DupeEntry(
                            UUID.fromString(rs.getString("id")),
                            rs.getString("original_name"),
                            Path.of(rs.getString("archive_path")),
                            Instant.ofEpochMilli(rs.getLong("added_at"))
                    ));
                }
                return out;
            }
        }
    }
    public List<StoredItem> searchByFieldAdvanced(
            String fieldDisplayOrKey,
            String likeQ,
            String eqQ,
            String notQ,
            Long from,
            Long to,
            String category,
            String sort
    ) {
        String fieldKey = norm(fieldDisplayOrKey);
        if (fieldKey.isBlank()) throw new IllegalArgumentException("field is empty");

        String orderBy = switch (sort == null ? "date_desc" : sort) {
            case "date_asc" -> "i.added_at ASC";
            case "name_asc" -> "i.original_name COLLATE NOCASE ASC";
            case "name_desc" -> "i.original_name COLLATE NOCASE DESC";
            case "size_asc" -> "i.size_bytes ASC";
            case "size_desc" -> "i.size_bytes DESC";
            default -> "i.added_at DESC";
        };

        String base = """
        SELECT DISTINCT i.id, i.original_name, i.archive_path, i.added_at,
               i.size_bytes, i.description, i.sha256
        FROM items i
        JOIN item_fields iv ON iv.item_id = i.id
        WHERE iv.field_name = ?
        """;

        List<Object> params = new ArrayList<>();
        params.add(fieldKey);

        StringBuilder where = new StringBuilder();

        if (eqQ != null) {
            where.append(" AND iv.value = ?");
            params.add(eqQ.trim());
        } else if (likeQ != null) {
            where.append(" AND iv.value LIKE ?");
            params.add("%" + likeQ.trim() + "%");
        }

        if (notQ != null) {
            where.append(" AND iv.value NOT LIKE ?");
            params.add("%" + notQ.trim() + "%");
        }

        if (from != null) {
            where.append(" AND i.added_at >= ?");
            params.add(from);
        }
        if (to != null) {
            where.append(" AND i.added_at <= ?");
            params.add(to);
        }
        if (category != null && !category.isBlank()) {
            where.append(" AND EXISTS (SELECT 1 FROM item_categories ic2 WHERE ic2.item_id = i.id AND ic2.category = ?)");
            params.add(norm(category));
        }

        String sql = base + where + " ORDER BY " + orderBy;

        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.size(); i++) {
                Object p = params.get(i);
                if (p instanceof Long l) ps.setLong(i + 1, l);
                else ps.setString(i + 1, p.toString());
            }

            List<StoredItem> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString("id"));
                    out.add(new StoredItem(
                            id,
                            rs.getString("original_name"),
                            Path.of(rs.getString("archive_path")),
                            Instant.ofEpochMilli(rs.getLong("added_at")),
                            rs.getLong("size_bytes"),
                            rs.getString("description"),
                            rs.getString("sha256"),
                            loadTags(id),
                            loadCategories(id)
                    ));
                }
            }
            return out;
        } catch (Exception e) {
            throw new RuntimeException("searchByFieldAdvanced failed", e);
        }
    }

    public List<StoredItem> searchInWorkspace(String workspaceId,
                                              String q,
                                              Long from,
                                              Long to,
                                              String category,
                                              String sort) {

        String ws = (workspaceId == null || workspaceId.isBlank())
                ? Schema.DEFAULT_WORKSPACE_ID
                : workspaceId;

        String orderBy = switch (sort == null ? "date_desc" : sort) {
            case "date_asc" -> "i.added_at ASC";
            case "name_asc" -> "i.original_name COLLATE NOCASE ASC";
            case "name_desc" -> "i.original_name COLLATE NOCASE DESC";
            case "size_asc" -> "i.size_bytes ASC";
            case "size_desc" -> "i.size_bytes DESC";
            default -> "i.added_at DESC";
        };

        String sql = """
        SELECT DISTINCT i.id, i.original_name, i.archive_path,
                        i.added_at, i.size_bytes, i.description, i.sha256
        FROM items i
        LEFT JOIN item_tags t ON t.item_id = i.id
        LEFT JOIN item_categories ic ON ic.item_id = i.id
        WHERE i.workspace_id = ?
        """ + (q != null && !q.isBlank()
                ? " AND (i.original_name LIKE ? OR COALESCE(i.description,'') LIKE ?)"
                : "")
                + " ORDER BY " + orderBy;

        try (PreparedStatement ps = c.prepareStatement(sql)) {

            ps.setString(1, ws);

            if (q != null && !q.isBlank()) {
                String like = "%" + q + "%";
                ps.setString(2, like);
                ps.setString(3, like);
            }

            List<StoredItem> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString("id"));
                    out.add(new StoredItem(
                            id,
                            rs.getString("original_name"),
                            Path.of(rs.getString("archive_path")),
                            Instant.ofEpochMilli(rs.getLong("added_at")),
                            rs.getLong("size_bytes"),
                            rs.getString("description"),
                            rs.getString("sha256"),
                            loadTags(id),
                            loadCategories(id)
                    ));
                }
            }
            return out;

        } catch (Exception e) {
            throw new RuntimeException("searchInWorkspace failed", e);
        }
    }
    public void insert(StoredItem item, String workspaceId) {
        // 1) Сохраняем как раньше
        insert(item);

        // 2) Проставляем workspace_id отдельным UPDATE
        String ws = (workspaceId == null || workspaceId.isBlank())
                ? Schema.DEFAULT_WORKSPACE_ID
                : workspaceId.trim();

        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE items SET workspace_id = ? WHERE id = ?"
        )) {
            ps.setString(1, ws);
            ps.setString(2, item.id().toString());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException("set workspace_id failed", e);
        }
    }
    public void moveToWorkspace(UUID id, String workspaceId) {
        String ws = (workspaceId == null || workspaceId.isBlank())
                ? Schema.DEFAULT_WORKSPACE_ID
                : workspaceId.trim();

        try (PreparedStatement ps = c.prepareStatement("UPDATE items SET workspace_id = ? WHERE id = ?")) {
            ps.setString(1, ws);
            ps.setString(2, id.toString());
            ps.executeUpdate();
        } catch (Exception e) {
            throw new RuntimeException("moveToWorkspace failed", e);
        }
    }
}