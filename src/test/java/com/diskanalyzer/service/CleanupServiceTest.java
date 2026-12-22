package com.diskanalyzer.service;

import com.diskanalyzer.model.CleanupTarget;
import com.sun.nio.file.ExtendedOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.diskanalyzer.service.ScannerTest.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class CleanupServiceTest {

    @TempDir
    Path dir;

    private final CleanupService service = new CleanupService();

    private static CleanupTarget folders(Path... paths) {
        return new CleanupTarget("test", "", CleanupTarget.Kind.FOLDERS, List.of(paths), false, true);
    }

    @Test
    void removesContentsButKeepsTheFolder() throws IOException {
        Path temp = dir.resolve("temp");
        write(temp.resolve("a.tmp"), 1000);
        write(temp.resolve("sub/deep/b.tmp"), 3000);

        CleanupTarget target = folders(temp);
        assertEquals(4000, service.measure(target));

        CleanupService.Result result = service.clean(target);

        assertEquals(4000, result.freed());
        assertEquals(0, result.failed());
        assertTrue(Files.isDirectory(temp));
        try (var list = Files.list(temp)) {
            assertEquals(0, list.count());
        }
    }

    @Test
    void skipsFilesInUseAndCleansTheRest() throws IOException {
        Path temp = dir.resolve("temp");
        write(temp.resolve("free.tmp"), 1000);
        write(temp.resolve("locked.tmp"), 500);

        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        // Java shares delete access by default; without it Windows refuses to delete the file.
        try (FileChannel ignored = FileChannel.open(temp.resolve("locked.tmp"), StandardOpenOption.READ,
                ExtendedOpenOption.NOSHARE_DELETE)) {
            CleanupService.Result result = service.clean(folders(temp));

            assertEquals(1000, result.freed());
            assertEquals(1, result.failed());
        }
        assertFalse(Files.exists(temp.resolve("free.tmp")));
        assertTrue(Files.exists(temp.resolve("locked.tmp")));
    }

    @Test
    void doesNotFollowJunctions() throws IOException, InterruptedException {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        Path outside = dir.resolve("outside");
        write(outside.resolve("precious.bin"), 2000);
        Path temp = dir.resolve("temp");
        Files.createDirectories(temp);
        Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                temp.resolve("link").toString(), outside.toString()).start();
        assumeTrue(p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0);

        assertEquals(0, service.measure(folders(temp)));
        service.clean(folders(temp));

        assertFalse(Files.exists(temp.resolve("link")));
        assertTrue(Files.exists(outside.resolve("precious.bin")));
    }

    @Test
    void defaultTargetsUseOnlyExistingFolders() throws IOException {
        Path local = dir.resolve("Local");
        Files.createDirectories(local.resolve("Temp"));
        Files.createDirectories(local.resolve("Google/Chrome/User Data/Default/Cache"));
        Files.createDirectories(local.resolve("Google/Chrome/User Data/Profile 1/Code Cache"));
        Path home = dir.resolve("home");
        Files.createDirectories(home.resolve("Downloads"));

        List<CleanupTarget> targets = CleanupService.defaultTargets(Map.of(
                "LOCALAPPDATA", local.toString(),
                "USERPROFILE", home.toString(),
                "TEMP", local.resolve("Temp").toString(),
                "SystemRoot", dir.resolve("NoWindows").toString()));

        List<String> titles = targets.stream().map(CleanupTarget::title).toList();
        assertEquals(List.of("Тимчасові файли", "Кеш браузерів", "Завантаження", "Кошик"), titles);

        CleanupTarget browsers = targets.get(1);
        assertEquals(2, browsers.paths().size());
        assertFalse(browsers.toTrash());
        assertTrue(targets.get(2).toTrash());
        assertFalse(targets.get(2).selectedByDefault());
    }

    @Test
    void targetPathsUseLongNames() throws IOException {
        Path temp = Files.createDirectories(dir.resolve("a long folder name").resolve("Temp"));
        Path shortTemp = dir.resolve("ALONGF~1").resolve("Temp");
        // Short names can be turned off for a drive.
        assumeTrue(Files.isDirectory(shortTemp));

        List<CleanupTarget> targets = CleanupService.defaultTargets(Map.of("TEMP", shortTemp.toString()));

        assertEquals(temp.toRealPath().toString(), targets.getFirst().paths().getFirst().toString());
    }

    @Test
    void targetBelongsToTheDriveOfItsFolders() {
        CleanupTarget temp = folders(Path.of("C:\\Temp"));
        CleanupTarget bin = new CleanupTarget("bin", "", CleanupTarget.Kind.RECYCLE_BIN, List.of(), false, false);

        assertTrue(temp.isOn(Path.of("c:\\")));
        assertFalse(temp.isOn(Path.of("E:\\")));
        assertTrue(bin.isOn(Path.of("E:\\")));
    }

    @Test
    void missingVariablesDoNotTurnIntoDriveRoots() {
        List<CleanupTarget> targets = CleanupService.defaultTargets(Map.of());

        assertTrue(targets.stream()
                .flatMap(t -> t.paths().stream())
                .allMatch(p -> p.isAbsolute() && p.getNameCount() >= 2));
    }
}
