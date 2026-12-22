package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.DosFileAttributeView;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static com.diskanalyzer.service.ScannerTest.child;
import static com.diskanalyzer.service.ScannerTest.write;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeleteServiceTest {

    @TempDir
    Path dir;

    private final Scanner scanner = new Scanner(1000);

    private DeleteService service(String... protectedLines) {
        return new DeleteService(ProtectedPaths.parse(List.of(protectedLines), System::getenv), scanner);
    }

    @Test
    void planSkipsProtectedAggregatesAndRoot() throws IOException {
        write(dir.resolve("keep/a.bin"), 2000);
        write(dir.resolve("junk/b.bin"), 2000);
        write(dir.resolve("tiny.txt"), 10);
        FileNode root = scan();
        FileNode keep = child(root, "keep");
        FileNode junk = child(root, "junk");
        FileNode aggregate = root.getChildren().stream().filter(FileNode::isAggregate).findFirst().orElseThrow();

        DeleteService.Plan plan = service(dir.resolve("keep").toString())
                .plan(List.of(root, keep, junk, aggregate), false);

        assertEquals(List.of(junk), plan.targets());
        assertEquals(3, plan.skipped().size());
        assertTrue(plan.skipped().containsKey(keep));
    }

    @Test
    void planDropsChildrenOfSelectedFolders() throws IOException {
        write(dir.resolve("junk/b.bin"), 2000);
        write(dir.resolve("junk/tiny.txt"), 10);
        FileNode root = scan();
        FileNode junk = child(root, "junk");
        FileNode b = child(junk, "b.bin");
        FileNode aggregate = junk.getChildren().stream().filter(FileNode::isAggregate).findFirst().orElseThrow();

        DeleteService.Plan plan = service().plan(List.of(b, aggregate, junk), false);

        assertEquals(List.of(junk), plan.targets());
        assertTrue(plan.skipped().isEmpty());
        assertEquals(2010, plan.totalSize());
    }

    @Test
    void planKeepsWhatDoesNotFitInTheRecycleBin() {
        long capacity = RecycleBin.capacity(dir);
        Assumptions.assumeTrue(capacity > 0);
        FileNode root = FileNode.root(dir, 0);
        FileNode first = root.addFile("first.bin", capacity / 2 + 1, 0);
        FileNode second = root.addFile("second.bin", capacity / 2 + 1, 0);
        FileNode huge = root.addFile("huge.bin", capacity + 1, 0);

        DeleteService.Plan toTrash = service().plan(List.of(first, second, huge), true);
        assertEquals(List.of(first), toTrash.targets());
        assertTrue(toTrash.skipped().containsKey(second));
        assertTrue(toTrash.skipped().containsKey(huge));

        assertEquals(3, service().plan(List.of(first, second, huge), false).targets().size());
    }

    @Test
    void permanentDeleteRemovesFolderAndUpdatesNothingElse() throws IOException {
        write(dir.resolve("junk/sub/b.bin"), 2000);
        write(dir.resolve("other/c.bin"), 3000);
        FileNode root = scan();
        FileNode junk = child(root, "junk");

        DeleteService.Result result = service().deletePermanently(junk);

        assertEquals(DeleteService.Outcome.DELETED, result.outcome());
        assertFalse(Files.exists(dir.resolve("junk")));
        assertTrue(Files.exists(dir.resolve("other/c.bin")));
    }

    @Test
    void deletesReadOnlyFiles() throws IOException {
        Path file = dir.resolve("ro/locked.bin");
        write(file, 2000);
        Files.getFileAttributeView(file, DosFileAttributeView.class).setReadOnly(true);
        FileNode ro = child(scan(), "ro");

        DeleteService.Result result = service().deletePermanently(ro);

        assertEquals(DeleteService.Outcome.DELETED, result.outcome());
        assertFalse(Files.exists(file));
    }

    @Test
    void permanentDeleteKeepsJunctionTarget() throws Exception {
        write(dir.resolve("target/precious.bin"), 2000);
        write(dir.resolve("junk/b.bin"), 2000);
        Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J",
                dir.resolve("junk/link").toString(), dir.resolve("target").toString())
                .redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        Assumptions.assumeTrue(p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0,
                "mklink /J is not available");
        FileNode junk = child(scan(), "junk");

        DeleteService.Result result = service().deletePermanently(junk);

        assertEquals(DeleteService.Outcome.DELETED, result.outcome());
        assertFalse(Files.exists(dir.resolve("junk")));
        assertTrue(Files.exists(dir.resolve("target/precious.bin")));
    }

    @Test
    void detachAndAttachKeepTotalsRight() throws IOException {
        write(dir.resolve("a/x.bin"), 2000);
        write(dir.resolve("a/y.bin"), 3000);
        write(dir.resolve("b/z.bin"), 4000);
        FileNode root = scan();
        FileNode a = child(root, "a");

        a.detach();
        assertEquals(4000, root.getSize());
        assertEquals(1, root.getFileCount());

        Files.delete(dir.resolve("a/x.bin"));
        FileNode fresh = scanner.scan(dir.resolve("a"), () -> false, null).root();
        root.attach(fresh);

        assertEquals(7000, root.getSize());
        assertEquals(2, root.getFileCount());
        assertEquals(dir.resolve("a").toAbsolutePath(), child(root, "a").getPath());
    }

    @Test
    void deleteTreeOnAJunctionRemovesOnlyTheLink() throws IOException, InterruptedException {
        Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        write(dir.resolve("target/keep.bin"), 2000);
        Path link = dir.resolve("link");
        Process p = new ProcessBuilder("cmd", "/c", "mklink", "/J", link.toString(),
                dir.resolve("target").toString()).start();
        Assumptions.assumeTrue(p.waitFor(10, TimeUnit.SECONDS) && p.exitValue() == 0);

        DeleteService.deleteTree(link);

        assertFalse(Files.exists(link, LinkOption.NOFOLLOW_LINKS));
        assertTrue(Files.exists(dir.resolve("target/keep.bin")));
    }

    private FileNode scan() throws IOException {
        return scanner.scan(dir, () -> false, null).root();
    }
}
