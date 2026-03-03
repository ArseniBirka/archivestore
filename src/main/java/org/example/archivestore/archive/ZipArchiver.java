package org.example.archivestore.archive;

import java.io.IOException;
import java.nio.file.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class ZipArchiver {

    // ===== ZIP ONE FILE =====
    public void zipSingle(Path sourceFile, Path targetZip) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(targetZip))) {
            ZipEntry entry = new ZipEntry(sourceFile.getFileName().toString());
            zos.putNextEntry(entry);
            Files.copy(sourceFile, zos);
            zos.closeEntry();
        }
    }

    // ===== ZIP DIRECTORY =====
    public void zipDirectory(Path sourceDir, Path targetZip) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(targetZip))) {
            Files.walk(sourceDir).forEach(path -> {
                try {
                    if (Files.isDirectory(path)) return;

                    String entryName = sourceDir.relativize(path).toString();
                    ZipEntry entry = new ZipEntry(entryName);
                    zos.putNextEntry(entry);
                    Files.copy(path, zos);
                    zos.closeEntry();

                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }

    // ===== UNZIP =====
    public void unzip(Path zipFile, Path targetDir) throws IOException {
        Files.createDirectories(targetDir);

        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(zipFile))) {
            ZipEntry entry;

            while ((entry = zis.getNextEntry()) != null) {
                Path out = targetDir.resolve(entry.getName()).normalize();

                if (entry.isDirectory()) {
                    Files.createDirectories(out);
                } else {
                    Files.createDirectories(out.getParent());
                    Files.copy(zis, out, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }
}