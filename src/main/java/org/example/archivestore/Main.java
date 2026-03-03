package org.example.archivestore;

import org.example.archivestore.archive.ZipArchiver;
import org.example.archivestore.db.Db;
import org.example.archivestore.db.FieldRepository;
import org.example.archivestore.db.ItemFieldRepository;
import org.example.archivestore.db.ItemRepository;
import org.example.archivestore.db.Schema;
import org.example.archivestore.domain.StoredItem;
import org.example.archivestore.service.StorageService;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;

public class Main {

    // Примеры:
    // archivestore add "/Users/remont/Desktop/test.txt" --tags=java,school --cat=docs --desc="проверка"
    // archivestore add-dir "/Users/remont/Desktop/study1" --cat=mri --tags=dog,spine --desc="demo study"
    // archivestore list --sort=name_asc
    // archivestore search --q=test --from=2026-02-01 --to=2026-02-27 --cat=docs --sort=date_desc
    // archivestore search --field="Пациент" --q="Барсик"
    // archivestore search --field="Пациент" --eq="Барсик"
    // archivestore search --field="Клиника/Врач" --not="VetLab"
    // archivestore delete <uuid>
    // archivestore verify <uuid>
    // archivestore rehash
    // archivestore export <uuid> <dest_folder_or_path>
    // archivestore export-zip <uuid> <dest_folder>
    // archivestore backup <zip_file>
    // archivestore restore <zip_file>
    // archivestore stats
    // archivestore dupes
    // archivestore set <uuid> "Field" "Value"
    // archivestore show <uuid>
    // archivestore field list
    // archivestore field add "Пациент"
    // archivestore field rename "Клиника" "Клиника/Врач"
    // archivestore field delete "Пациент"
    public static void main(String[] args) throws Exception {
        try (Connection c = Db.connect()) {
            Schema.init(c);

            ItemRepository repo = new ItemRepository(c);
            FieldRepository fields = new FieldRepository(c);
            ItemFieldRepository itemFields = new ItemFieldRepository(c);
            StorageService storage = new StorageService(repo, new ZipArchiver());

            if (args.length == 0) {
                help();
                return;
            }

            String cmd = args[0].toLowerCase();
            Map<String, String> opts = parseOpts(args);

            switch (cmd) {

                case "add" -> {
                    if (args.length < 2) {
                        System.out.println("Usage: add <path> [--tags=a,b] [--cat=x,y] [--desc=text]");
                        return;
                    }
                    Path p = Path.of(stripQuotes(args[1]));
                    Set<String> tags = splitSet(opts.get("tags"));
                    Set<String> cats = splitSet(opts.get("cat"));
                    String desc = opts.getOrDefault("desc", null);

                    StoredItem item = storage.add(p, desc, tags, cats);
                    System.out.println("Added ✅ " + item.id());
                    System.out.println("Archive: " + item.archivePath());
                }

                case "add-dir" -> {
                    if (args.length < 2) {
                        System.out.println("Usage: add-dir <directory> [--tags=a,b] [--cat=x,y] [--desc=text]");
                        return;
                    }
                    Path dir = Path.of(stripQuotes(args[1]));
                    Set<String> tags = splitSet(opts.get("tags"));
                    Set<String> cats = splitSet(opts.get("cat"));
                    String desc = opts.getOrDefault("desc", null);

                    StoredItem item = storage.addDir(dir, desc, tags, cats);
                    System.out.println("Added DIR ✅ " + item.id());
                    System.out.println("Archive: " + item.archivePath());
                }

                case "list" -> {
                    String sort = opts.getOrDefault("sort", "date_desc");
                    var all = repo.search(null, null, null, null, sort);
                    print(all);
                }

                case "search" -> {
                    // общий поиск:
                    //   archivestore search --q=... [--from=] [--to=] [--cat=] [--sort=]
                    // точный по полю:
                    //   archivestore search --field="Пациент" --q=...
                    // расширенный по полю:
                    //   --eq= (точное совпадение) / --not= (исключить)
                    String q = opts.get("q");
                    String eq = opts.get("eq");
                    String not = opts.get("not");

                    Long from = parseDateToMillis(opts.get("from"));
                    Long to = parseDateToMillisEndOfDay(opts.get("to"));

                    String cat = null;
                    if (opts.get("cat") != null && !opts.get("cat").isBlank()) {
                        cat = opts.get("cat").split(",")[0].trim();
                    }

                    String sort = opts.getOrDefault("sort", "date_desc");
                    String field = opts.get("field");

                    List<StoredItem> found;
                    if (field != null && !field.isBlank()) {
                        // advanced по конкретному полю
                        found = repo.searchByFieldAdvanced(field, q, eq, not, from, to, cat, sort);
                    } else {
                        // общий поиск по всем текстам
                        found = repo.search(q, from, to, cat, sort);
                    }

                    print(found);
                }

                case "set" -> {
                    if (args.length < 4) {
                        System.out.println("Usage: set <uuid> \"Field\" \"Value\"");
                        return;
                    }
                    UUID id = UUID.fromString(args[1]);
                    String field = stripQuotes(args[2]);
                    String value = stripQuotes(args[3]);

                    try {
                        itemFields.setValue(id, field, value);
                        System.out.println("SET ✅ " + field + " = " + value);
                    } catch (Exception e) {
                        System.out.println("SET ❌ " + e.getMessage());
                    }
                }

                case "show" -> {
                    if (args.length < 2) {
                        System.out.println("Usage: show <uuid>");
                        return;
                    }
                    UUID id = UUID.fromString(args[1]);

                    var itemOpt = repo.findById(id);
                    if (itemOpt.isEmpty()) {
                        System.out.println("SHOW ❌ Item not found: " + id);
                        return;
                    }

                    var item = itemOpt.get();
                    System.out.println("--------------------------------------------------");
                    System.out.println("ID: " + item.id());
                    System.out.println("Name: " + item.originalName());
                    System.out.println("Added: " + item.addedAt());
                    System.out.println("Size: " + item.sizeBytes() + " bytes");
                    System.out.println("SHA-256: " + item.sha256());
                    System.out.println("Archive: " + item.archivePath());
                    if (item.description() != null) System.out.println("Desc: " + item.description());
                    if (!item.tags().isEmpty()) System.out.println("Tags: " + item.tags());
                    if (!item.categories().isEmpty()) System.out.println("Categories: " + item.categories());

                    var values = itemFields.listValues(id);
                    System.out.println();
                    System.out.println("Fields:");
                    if (values.isEmpty()) {
                        System.out.println("(none)");
                    } else {
                        for (var fv : values) {
                            System.out.println("- " + fv.displayName() + ": " + fv.value());
                        }
                    }
                }

                case "delete" -> {
                    if (args.length < 2) {
                        System.out.println("Usage: delete <uuid>");
                        return;
                    }
                    UUID id = UUID.fromString(args[1]);
                    try {
                        storage.delete(id);
                        System.out.println("Deleted ✅ " + id);
                    } catch (Exception e) {
                        System.out.println("DELETE ❌ " + e.getMessage());
                    }
                }

                case "verify" -> {
                    if (args.length < 2) {
                        System.out.println("Usage: verify <uuid>");
                        return;
                    }
                    UUID id = UUID.fromString(args[1]);
                    try {
                        boolean ok = storage.verify(id);
                        System.out.println(ok ? "VERIFY ✅ OK" : "VERIFY ❌ FAILED");
                    } catch (Exception e) {
                        System.out.println("VERIFY ❌ " + e.getMessage());
                    }
                }

                case "rehash" -> {
                    try {
                        storage.rehash();
                    } catch (Exception e) {
                        System.out.println("REHASH ❌ " + e.getMessage());
                    }
                }

                case "export" -> {
                    if (args.length < 3) {
                        System.out.println("Usage: export <uuid> <destination_path_or_folder>");
                        return;
                    }
                    UUID id = UUID.fromString(args[1]);
                    Path dest = Path.of(stripQuotes(args[2]));
                    try {
                        Path out = storage.exportTo(id, dest);
                        System.out.println("EXPORTED ✅ " + out);
                    } catch (Exception e) {
                        System.out.println("EXPORT ❌ " + e.getMessage());
                    }
                }

                case "export-zip" -> {
                    if (args.length < 3) {
                        System.out.println("Usage: export-zip <uuid> <dest_folder>");
                        return;
                    }
                    UUID id = UUID.fromString(args[1]);
                    Path dest = Path.of(stripQuotes(args[2]));
                    try {
                        Path out = storage.exportZip(id, dest);
                        System.out.println("ZIP EXPORTED ✅ " + out);
                    } catch (Exception e) {
                        System.out.println("EXPORT-ZIP ❌ " + e.getMessage());
                    }
                }

                case "backup" -> {
                    try {
                        Path p;
                        if (args.length >= 2) {
                            p = Path.of(stripQuotes(args[1]));
                        } else {
                            // backup по умолчанию на Desktop с датой/временем
                            var now = java.time.LocalDateTime.now();
                            String name = String.format(
                                    java.util.Locale.US,
                                    "archivestore_backup_%04d-%02d-%02d_%02d-%02d.zip",
                                    now.getYear(), now.getMonthValue(), now.getDayOfMonth(),
                                    now.getHour(), now.getMinute()
                            );
                            p = Path.of(System.getProperty("user.home"), "Desktop", name);
                        }

                        Path out = storage.backup(p);
                        System.out.println("BACKUP CREATED ✅ " + out);
                    } catch (Exception e) {
                        System.out.println("BACKUP ❌ " + e.getMessage());
                    }
                }

                case "restore" -> {
                    if (args.length < 2) {
                        System.out.println("Usage: restore <zip_file>");
                        return;
                    }
                    Path p = Path.of(stripQuotes(args[1]));
                    try {
                        storage.restore(p);
                        System.out.println("RESTORE COMPLETED ✅");
                    } catch (Exception e) {
                        System.out.println("RESTORE ❌ " + e.getMessage());
                    }
                }

                case "stats" -> {
                    long total = repo.countItems();
                    long bytes = repo.sumArchiveBytes();

                    System.out.println("STATS");
                    System.out.println("Items: " + total);
                    System.out.println("Total archive size: " + formatBytes(bytes) + " (" + bytes + " bytes)");
                    System.out.println();

                    var cats = repo.categoryCounts();
                    System.out.println("Categories (count):");
                    if (cats.isEmpty()) System.out.println("(none)");
                    for (var nc : cats) System.out.println("- " + nc.name() + ": " + nc.count());
                    System.out.println();

                    var catSize = repo.categorySizeStats();
                    System.out.println("Categories (archive size):");
                    if (catSize.isEmpty()) System.out.println("(none)");
                    for (var x : catSize) {
                        System.out.println("- " + x.name() + ": " + x.count() + " item(s), " + formatBytes(x.bytes()));
                    }
                    System.out.println();

                    var tags = repo.tagCounts();
                    System.out.println("Tags:");
                    if (tags.isEmpty()) System.out.println("(none)");
                    for (var nc : tags) System.out.println("- " + nc.name() + ": " + nc.count());
                }

                case "dupes" -> {
                    var groups = repo.duplicateShaGroups();
                    if (groups.isEmpty()) {
                        System.out.println("DUPES: no duplicates ✅");
                        return;
                    }

                    System.out.println("DUPES (same SHA-256): " + groups.size());
                    for (var g : groups) {
                        System.out.println("--------------------------------------------------");
                        System.out.println("SHA-256: " + g.sha256() + " (count=" + g.count() + ")");
                        for (var e : g.entries()) {
                            System.out.println("  - ID: " + e.id());
                            System.out.println("    Name: " + e.name());
                            System.out.println("    Added: " + e.addedAt());
                            System.out.println("    Archive: " + e.archivePath());
                        }
                    }
                }

                case "field" -> {
                    if (args.length < 2) {
                        System.out.println("Usage: field <list|add|rename|delete> ...");
                        return;
                    }

                    String sub = args[1].toLowerCase();

                    switch (sub) {
                        case "list" -> {
                            var list = fields.list();
                            if (list.isEmpty()) {
                                System.out.println("FIELDS: (none)");
                                return;
                            }
                            System.out.println("FIELDS:");
                            for (var f : list) {
                                System.out.println("- " + f.displayName() + " (key=" + f.name() + ")");
                            }
                        }

                        case "add" -> {
                            if (args.length < 3) {
                                System.out.println("Usage: field add \"Display Name\"");
                                return;
                            }
                            String name = stripQuotes(args[2]);
                            try {
                                fields.add(name);
                                System.out.println("FIELD ADDED ✅ " + name);
                            } catch (Exception e) {
                                System.out.println("FIELD ADD ❌ " + e.getMessage());
                            }
                        }

                        case "rename" -> {
                            if (args.length < 4) {
                                System.out.println("Usage: field rename \"Old\" \"New\"");
                                return;
                            }
                            String oldName = stripQuotes(args[2]);
                            String newName = stripQuotes(args[3]);
                            try {
                                fields.rename(oldName, newName);
                                System.out.println("FIELD RENAMED ✅ " + oldName + " -> " + newName);
                            } catch (Exception e) {
                                System.out.println("FIELD RENAME ❌ " + e.getMessage());
                            }
                        }

                        case "delete" -> {
                            if (args.length < 3) {
                                System.out.println("Usage: field delete \"Name\"");
                                return;
                            }
                            String name = stripQuotes(args[2]);
                            try {
                                fields.delete(name);
                                System.out.println("FIELD DELETED ✅ " + name);
                            } catch (Exception e) {
                                System.out.println("FIELD DELETE ❌ " + e.getMessage());
                            }
                        }

                        default -> System.out.println("Unknown field command. Use: field list|add|rename|delete");
                    }
                }

                default -> help();
            }
        }
    }

    private static void help() {
        System.out.println("""
            ArchiveStore (ZIP)
            Commands:
              add <path> [--tags=a,b] [--cat=x,y] [--desc=text]
              add-dir <directory> [--tags=a,b] [--cat=x,y] [--desc=text]
              list [--sort=date_desc|date_asc|name_asc|name_desc|size_asc|size_desc]
              search [--q=word] [--eq=word] [--not=word] [--field="FieldName"] [--from=YYYY-MM-DD] [--to=YYYY-MM-DD] [--cat=category] [--sort=...]
              delete <uuid>
              verify <uuid>
              rehash
              export <uuid> <destination_path_or_folder>
              export-zip <uuid> <dest_folder>
              backup <zip_file>
              restore <zip_file>
              stats
              dupes
              set <uuid> "Field" "Value"
              show <uuid>
              field list
              field add "Name"
              field rename "Old" "New"
              field delete "Name"
            """);
    }

    private static Map<String, String> parseOpts(String[] args) {
        Map<String, String> m = new HashMap<>();
        for (String a : args) {
            if (a.startsWith("--") && a.contains("=")) {
                String[] p = a.substring(2).split("=", 2);
                m.put(p[0].toLowerCase(), stripQuotes(p[1]));
            }
        }
        return m;
    }

    private static String stripQuotes(String s) {
        if (s == null) return null;
        return s.replace("\"", "");
    }

    private static Set<String> splitSet(String csv) {
        if (csv == null || csv.isBlank()) return Set.of();
        Set<String> out = new LinkedHashSet<>();
        for (String s : csv.split(",")) {
            String v = s.trim();
            if (!v.isEmpty()) out.add(v);
        }
        return out;
    }

    private static Long parseDateToMillis(String s) {
        if (s == null || s.isBlank()) return null;
        LocalDate d = LocalDate.parse(s.trim());
        return d.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private static Long parseDateToMillisEndOfDay(String s) {
        if (s == null || s.isBlank()) return null;
        LocalDate d = LocalDate.parse(s.trim());
        return d.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1;
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double b = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int i = -1;
        do {
            b /= 1024.0;
            i++;
        } while (b >= 1024.0 && i < units.length - 1);

        return String.format(java.util.Locale.US, "%.1f %s", b, units[i]);
    }

    private static void print(List<StoredItem> items) {
        System.out.println("Items: " + items.size());
        for (StoredItem i : items) {
            System.out.println("--------------------------------------------------");
            System.out.println("ID: " + i.id());
            System.out.println("Name: " + i.originalName());
            System.out.println("Added: " + i.addedAt());
            System.out.println("Size: " + i.sizeBytes() + " bytes");
            System.out.println("SHA-256: " + i.sha256());
            System.out.println("Archive: " + i.archivePath());
            if (i.description() != null) System.out.println("Desc: " + i.description());
            if (!i.tags().isEmpty()) System.out.println("Tags: " + i.tags());
            if (!i.categories().isEmpty()) System.out.println("Categories: " + i.categories());
        }
    }
}