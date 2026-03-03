package org.example.archivestore.service;

import org.example.archivestore.archive.ZipArchiver;
import org.example.archivestore.db.ItemRepository;
import org.example.archivestore.db.Schema;
import org.example.archivestore.domain.StoredItem;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class StorageService {

    private final ItemRepository repo;
    private final ZipArchiver archiver;

    private final Path root = Path.of(System.getProperty("user.home"), ".archivestore").toAbsolutePath().normalize();
    private final Path zipDir = root.resolve("storage").resolve("zip");

    public StorageService(ItemRepository repo, ZipArchiver archiver) {
        this.repo = repo;
        this.archiver = archiver;
        try {
            Files.createDirectories(zipDir);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    // ===== ADD FILE =====
    public StoredItem add(Path file, String desc, Set<String> tags, Set<String> cats) throws IOException {
        return add(file, desc, tags, cats, Schema.DEFAULT_WORKSPACE_ID);
    }

    public StoredItem add(Path file, String desc, Set<String> tags, Set<String> cats, String workspaceId) throws IOException {
        if (!Files.exists(file) || Files.isDirectory(file)) {
            throw new IllegalArgumentException("File not found: " + file);
        }

        UUID id = UUID.randomUUID();
        String zipName = id + "_" + file.getFileName() + ".zip";
        Path target = zipDir.resolve(zipName);

        archiver.zipSingle(file, target);

        String sha = sha256Hex(target);

        StoredItem item = new StoredItem(
                id,
                file.getFileName().toString(),
                target,
                Instant.now(),
                Files.size(target),
                desc,
                sha,
                tags,
                cats
        );

        repo.insert(item, workspaceId);
        return item;
    }

    // ===== ADD DIR =====
    public StoredItem addDir(Path dir, String desc, Set<String> tags, Set<String> cats) throws IOException {
        return addDir(dir, desc, tags, cats, Schema.DEFAULT_WORKSPACE_ID);
    }

    public StoredItem addDir(Path dir, String desc, Set<String> tags, Set<String> cats, String workspaceId) throws IOException {
        if (!Files.isDirectory(dir)) {
            throw new IllegalArgumentException("Not a directory: " + dir);
        }

        UUID id = UUID.randomUUID();
        String zipName = id + "_" + dir.getFileName() + ".zip";
        Path target = zipDir.resolve(zipName);

        archiver.zipDirectory(dir, target);

        String sha = sha256Hex(target);

        StoredItem item = new StoredItem(
                id,
                dir.getFileName().toString(),
                target,
                Instant.now(),
                Files.size(target),
                desc,
                sha,
                tags,
                cats
        );

        repo.insert(item, workspaceId);
        return item;
    }

    // ===== EXPORT (распаковать) =====
    public Path exportTo(UUID id, Path destFolder) throws IOException {
        StoredItem item = repo.findById(id).orElseThrow(() -> new IllegalArgumentException("Item not found: " + id));
        Files.createDirectories(destFolder);

        Path outDir = destFolder.resolve(item.originalName());
        archiver.unzip(item.archivePath(), outDir);
        return outDir;
    }

    // ===== EXPORT ZIP =====
    public Path exportZip(UUID id, Path destFolder) throws IOException {
        StoredItem item = repo.findById(id).orElseThrow(() -> new IllegalArgumentException("Item not found: " + id));
        Files.createDirectories(destFolder);

        Path out = destFolder.resolve(item.archivePath().getFileName());
        Files.copy(item.archivePath(), out, StandardCopyOption.REPLACE_EXISTING);
        return out;
    }

    // ===== DELETE =====
    public void delete(UUID id) throws IOException {
        StoredItem item = repo.findById(id).orElseThrow(() -> new IllegalArgumentException("Item not found: " + id));
        Files.deleteIfExists(item.archivePath());
        repo.deleteById(id);
    }

    // ===== VERIFY =====
    public boolean verify(UUID id) throws IOException {
        StoredItem item = repo.findById(id).orElseThrow(() -> new IllegalArgumentException("Item not found: " + id));
        if (!Files.exists(item.archivePath())) return false;

        if (item.sha256() == null) {
            throw new IllegalArgumentException("Cannot verify: sha256 is null for this item (old record).");
        }
        String now = sha256Hex(item.archivePath());
        return item.sha256().equalsIgnoreCase(now);
    }

    // ===== REHASH =====
    public void rehash() throws IOException {
        var all = repo.search(null, null, null, null, "date_desc");

        int ok = 0;
        int skipped = 0;

        for (StoredItem item : all) {
            if (item.sha256() != null && !item.sha256().isBlank()) {
                skipped++;
                continue;
            }
            if (!Files.exists(item.archivePath())) {
                skipped++;
                continue;
            }

            try {
                String sha = sha256Hex(item.archivePath());
                repo.updateSha256(item.id(), sha);
                ok++;
            } catch (Exception e) {
                System.out.println("REHASH ❌ " + item.id() + ": updateSha256 failed");
            }
        }

        System.out.println("REHASH done ✅ ok=" + ok + " skipped=" + skipped);
    }

    // ===== BACKUP =====
    public Path backup(Path destZip) throws IOException {
        Files.createDirectories(destZip.getParent());

        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(destZip))) {
            Files.walk(root).forEach(p -> {
                try {
                    if (Files.isDirectory(p)) return;
                    ZipEntry entry = new ZipEntry(root.relativize(p).toString().replace("\\", "/"));
                    zos.putNextEntry(entry);
                    Files.copy(p, zos);
                    zos.closeEntry();
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        }
        return destZip;
    }

    // ===== RESTORE (safe + temp) =====
    public void restore(Path zipFile) throws IOException {
        if (!Files.exists(zipFile)) throw new IllegalArgumentException("Backup zip not found: " + zipFile);

        // temp
        Path tempDir = Files.createTempDirectory("archivestore_restore_");
        Path extractedRoot = tempDir.resolve(".archivestore");

        // unzip with zip-slip protection
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zipFile))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;

                Path normalized = Path.of(entry.getName()).normalize();
                if (normalized.isAbsolute() || normalized.startsWith("..")) {
                    throw new IOException("Unsafe zip entry: " + entry.getName());
                }

                Path out = extractedRoot.resolve(normalized).toAbsolutePath().normalize();
                if (!out.startsWith(extractedRoot.toAbsolutePath().normalize())) {
                    throw new IOException("Zip slip detected: " + entry.getName());
                }

                Files.createDirectories(out.getParent());
                Files.copy(zis, out, StandardCopyOption.REPLACE_EXISTING);
            }
        }

        // auto-backup current (optional)
        if (Files.exists(root)) {
            String ts = String.valueOf(System.currentTimeMillis());
            Path autoBackup = Path.of(System.getProperty("user.home"), "Desktop",
                    "archivestore_autobackup_" + ts + ".zip");
            try {
                backup(autoBackup);
                System.out.println("AUTO-BACKUP ✅ " + autoBackup);
            } catch (Exception e) {
                System.out.println("AUTO-BACKUP ⚠️ failed: " + e.getMessage());
            }
        }

        // replace
        if (Files.exists(root)) deleteRecursive(root);
        Files.createDirectories(root.getParent());
        Files.move(extractedRoot, root, StandardCopyOption.REPLACE_EXISTING);

        deleteRecursive(tempDir);
    }

    private static void deleteRecursive(Path p) throws IOException {
        if (!Files.exists(p)) return;
        Files.walk(p)
                .sorted((a, b) -> b.compareTo(a)) // delete children first
                .forEach(x -> {
                    try { Files.deleteIfExists(x); }
                    catch (IOException e) { throw new RuntimeException(e); }
                });
    }

    private static String sha256Hex(Path file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) != -1) md.update(buf, 0, r);
            }
            byte[] hash = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IOException("sha256 failed", e);
        }
    }
}