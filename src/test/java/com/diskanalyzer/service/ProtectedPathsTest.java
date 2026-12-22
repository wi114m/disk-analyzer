package com.diskanalyzer.service;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtectedPathsTest {

    private static final Map<String, String> ENV = Map.of(
            "SystemRoot", "C:\\Windows",
            "ProgramFiles", "C:\\Program Files",
            "USERPROFILE", "C:\\Users\\bob");

    private final ProtectedPaths paths = ProtectedPaths.parse(List.of(
            "# comment",
            "",
            "%SystemRoot%\\*",
            "%ProgramFiles%\\WindowsApps\\*",
            "%USERPROFILE%",
            "%Missing%\\Something",
            "D:\\Keep\\"
    ), ENV::get);

    @Test
    void protectsEverythingInsideSubtree() {
        assertBlocked("C:\\Windows");
        assertBlocked("C:\\Windows\\System32");
        assertBlocked("c:\\windows\\system32\\drivers\\etc\\hosts");
        assertBlocked("C:\\Program Files\\WindowsApps\\Some.App_1.0");
    }

    @Test
    void protectsExactPathButNotItsContents() {
        assertBlocked("C:\\Users\\bob");
        assertBlocked("C:\\Users\\BOB\\");
        assertAllowed("C:\\Users\\bob\\Videos");
        assertBlocked("D:\\Keep");
        assertAllowed("D:\\Keep\\old.zip");
    }

    @Test
    void protectsFoldersThatContainProtectedPaths() {
        assertBlocked("C:\\Users");
        assertBlocked("C:\\Program Files");
        assertAllowed("C:\\Program Files\\SomeApp");
    }

    @Test
    void protectsDriveRoots() {
        assertBlocked("C:\\");
        assertBlocked("E:\\");
    }

    @Test
    void doesNotMatchByNamePrefix() {
        assertAllowed("C:\\WindowsOld");
        assertAllowed("C:\\Users\\bobby");
    }

    @Test
    void builtInListParses() throws Exception {
        ProtectedPaths defaults = ProtectedPaths.defaults();
        String windir = System.getenv("SystemRoot");
        if (windir != null) {
            assertTrue(defaults.check(Path.of(windir, "System32")).isPresent());
        }
        assertTrue(defaults.check(Path.of(System.getProperty("user.home"))).isPresent());
    }

    private void assertBlocked(String path) {
        assertTrue(paths.check(Path.of(path)).isPresent(), path + " should be protected");
    }

    private void assertAllowed(String path) {
        assertFalse(paths.check(Path.of(path)).isPresent(), path + " should not be protected");
    }
}
