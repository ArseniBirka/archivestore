package org.example.archivestore.domain;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record StoredItem(
        UUID id,
        String originalName,
        Path archivePath,
        Instant addedAt,
        long sizeBytes,
        String description,
        String sha256,
        Set<String> tags,
        Set<String> categories
) {}