package org.example.archivestore.util;

import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

public final class HashUtil {
    private HashUtil() {}

    /** SHA-256 для одного файла */
    public static String sha256(Path file) {
        return toHex(sha256BytesFile(file));
    }

    /**
     * SHA-256 для папки (исследования) по содержимому:
     * - берём все файлы рекурсивно
     * - сортируем по относительному пути
     * - для каждого файла добавляем в digest: relativePath + 0x00 + size(8 bytes) + sha256(file bytes)
     *
     * Это даёт стабильный “отпечаток” исследования (не зависит от имени zip/времени упаковки).
     */
    public static String sha256Directory(Path dir) {
        try {
            if (!Files.isDirectory(dir)) {
                throw new IllegalArgumentException("Not a directory: " + dir);
            }

            Path base = dir.toAbsolutePath().normalize();

            List<Path> files = Files.walk(base)
                    .filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(p -> base.relativize(p).toString()))
                    .collect(Collectors.toList());

            MessageDigest md = MessageDigest.getInstance("SHA-256");

            for (Path f : files) {
                Path rel = base.relativize(f.toAbsolutePath().normalize());
                String relStr = rel.toString().replace("\\", "/");

                // relative path
                md.update(relStr.getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0); // разделитель

                // size (8 bytes)
                long size = Files.size(f);
                md.update(longToBytes(size));

                // file digest bytes (32 bytes)
                md.update(sha256BytesFile(f));
            }

            return toHex(md.digest());
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 directory failed for " + dir, e);
        }
    }

    private static byte[] sha256BytesFile(Path file) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(file)) {
                byte[] buf = new byte[8192];
                int r;
                while ((r = in.read(buf)) != -1) {
                    md.update(buf, 0, r);
                }
            }
            return md.digest();
        } catch (Exception e) {
            throw new RuntimeException("SHA-256 file failed for " + file, e);
        }
    }

    private static byte[] longToBytes(long v) {
        return ByteBuffer.allocate(Long.BYTES).putLong(v).array();
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}