package com.diskanalyzer.service;

import com.diskanalyzer.model.CleanupTarget;
import com.diskanalyzer.model.CleanupTarget.Kind;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

public class CleanupService {

    private static final Logger log = LoggerFactory.getLogger(CleanupService.class);

    private static final List<String> CHROMIUM_CACHES = List.of("Cache", "Code Cache", "GPUCache",
            "Service Worker\\CacheStorage");

    public record Result(CleanupTarget target, long freed, int failed) {
    }

    public static List<CleanupTarget> defaultTargets() {
        return defaultTargets(System.getenv());
    }

    static List<CleanupTarget> defaultTargets(Map<String, String> env) {
        Path local = Path.of(env.getOrDefault("LOCALAPPDATA", ""));
        Path home = Path.of(env.getOrDefault("USERPROFILE", ""));
        Path windows = Path.of(env.getOrDefault("SystemRoot", "C:\\Windows"));

        List<CleanupTarget> targets = new ArrayList<>();
        add(targets, "Тимчасові файли", "Папка %TEMP% поточного користувача", false, true,
                List.of(Path.of(env.getOrDefault("TEMP", local.resolve("Temp").toString()))));
        add(targets, "Тимчасові файли Windows", "C:\\Windows\\Temp, без прав адміністратора очищується частково",
                false, true, List.of(windows.resolve("Temp")));

        List<Path> browsers = new ArrayList<>();
        browsers.addAll(chromiumCaches(local.resolve("Google\\Chrome\\User Data")));
        browsers.addAll(chromiumCaches(local.resolve("Microsoft\\Edge\\User Data")));
        browsers.addAll(chromiumCaches(local.resolve("BraveSoftware\\Brave-Browser\\User Data")));
        browsers.addAll(chromiumCaches(local.resolve("Vivaldi\\User Data")));
        browsers.addAll(chromiumCaches(Path.of(env.getOrDefault("APPDATA", ""), "Opera Software\\Opera Stable")));
        browsers.addAll(children(local.resolve("Mozilla\\Firefox\\Profiles"), "cache2"));
        add(targets, "Кеш браузерів", "Chrome, Edge, Firefox, Opera, Brave, Vivaldi. Закрийте браузери перед очищенням",
                false, true, browsers);

        add(targets, "Кеш шейдерів", "NVIDIA і DirectX. Створиться знову, перший запуск ігор буде трохи довшим",
                false, true, List.of(local.resolve("NVIDIA\\DXCache"), local.resolve("NVIDIA\\GLCache"),
                        local.resolve("D3DSCache")));
        add(targets, "Звіти про збої програм", "%LOCALAPPDATA%\\CrashDumps",
                false, true, List.of(local.resolve("CrashDumps")));

        add(targets, "Кеш Gradle", "~\\.gradle\\caches, завантажиться знову при наступній збірці",
                false, false, List.of(home.resolve(".gradle\\caches")));
        add(targets, "Кеш Maven", "~\\.m2\\repository, завантажиться знову при наступній збірці",
                false, false, List.of(home.resolve(".m2\\repository")));
        add(targets, "Кеш npm", "%LOCALAPPDATA%\\npm-cache",
                false, false, List.of(local.resolve("npm-cache")));
        add(targets, "Завантаження", "Усе з папки Завантаження буде переміщено в кошик",
                true, false, List.of(home.resolve("Downloads")));

        targets.add(new CleanupTarget("Кошик", "Перевірте, чи немає там потрібного. Очищується на всіх дисках", Kind.RECYCLE_BIN,
                List.of(), false, false));
        return targets;
    }

    private static void add(List<CleanupTarget> targets, String title, String description, boolean toTrash,
                            boolean selected, List<Path> paths) {
        List<Path> existing = paths.stream().filter(CleanupService::isSafeDirectory)
                .map(CleanupService::longPath).distinct().toList();
        if (!existing.isEmpty()) {
            targets.add(new CleanupTarget(title, description, Kind.FOLDERS, existing, toTrash, selected));
        }
    }

    // %TEMP% often comes with short names like USERNA~1, which do not match the scanned tree.
    private static Path longPath(Path path) {
        try {
            return path.toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            return path;
        }
    }

    // Guards against a missing variable turning a path into a drive root or a relative path.
    private static boolean isSafeDirectory(Path path) {
        return path.isAbsolute() && path.getNameCount() >= 2 && Files.isDirectory(path);
    }

    // Chromium keeps a cache per profile: "Default", "Profile 1", ... Opera keeps it in the root.
    private static List<Path> chromiumCaches(Path userData) {
        List<Path> profiles = new ArrayList<>(List.of(userData));
        profiles.addAll(children(userData, ""));
        List<Path> result = new ArrayList<>();
        for (Path profile : profiles) {
            for (String cache : CHROMIUM_CACHES) {
                result.add(profile.resolve(cache));
            }
        }
        result.add(userData.resolve("ShaderCache"));
        result.add(userData.resolve("GrShaderCache"));
        return result;
    }

    private static List<Path> children(Path dir, String sub) {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> list = Files.list(dir)) {
            return list.filter(Files::isDirectory).map(p -> sub.isEmpty() ? p : p.resolve(sub)).toList();
        } catch (IOException e) {
            log.debug("Cannot list {}: {}", dir, e.toString());
            return List.of();
        }
    }

    public long measure(CleanupTarget target) {
        if (target.kind() == Kind.RECYCLE_BIN) {
            return RecycleBin.size();
        }
        long total = 0;
        for (Path path : target.paths()) {
            total += sizeOf(path);
        }
        return total;
    }

    public Result clean(CleanupTarget target) {
        if (target.kind() == Kind.RECYCLE_BIN) {
            return new Result(target, RecycleBin.empty(), 0);
        }
        long freed = 0;
        int failed = 0;
        for (Path dir : target.paths()) {
            long before = sizeOf(dir);
            failed += clearContents(dir, target.toTrash());
            freed += Math.max(0, before - sizeOf(dir));
        }
        log.info("Cleaned {}: freed {} bytes, {} entries left", target.title(), freed, failed);
        return new Result(target, freed, failed);
    }

    private static int clearContents(Path dir, boolean toTrash) {
        int failed = 0;
        long trashFree = toTrash ? RecycleBin.capacity(dir) : 0;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(dir)) {
            for (Path entry : entries) {
                try {
                    if (toTrash) {
                        long size = sizeOf(entry);
                        if (size > trashFree) {
                            throw new IOException("does not fit in the Recycle Bin");
                        }
                        RecycleBin.move(entry);
                        trashFree -= size;
                    } else if (Files.isDirectory(entry, LinkOption.NOFOLLOW_LINKS)) {
                        DeleteService.deleteTree(entry);
                    } else {
                        Files.delete(entry);
                    }
                } catch (IOException | RuntimeException e) {
                    log.debug("Cannot remove {}: {}", entry, e.toString());
                    failed++;
                }
            }
        } catch (IOException e) {
            log.warn("Cannot list {}: {}", dir, e.toString());
            failed++;
        }
        return failed;
    }

    static long sizeOf(Path dir) {
        long[] total = {0};
        try {
            Files.walkFileTree(dir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    return !d.equals(dir) && Links.isLink(d, attrs)
                            ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    total[0] += attrs.size();
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException exc) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            log.debug("Cannot measure {}: {}", dir, e.toString());
        }
        return total[0];
    }
}
