package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.FolderHint;
import com.diskanalyzer.model.FolderHint.Verdict;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FolderHintsTest {

    private static final Map<String, String> ENV = Map.of(
            "ProgramFiles", "C:\\Program Files",
            "USERPROFILE", "C:\\Users\\me");

    private final FolderHints hints = FolderHints.parse(List.of(
            "# comment",
            "%ProgramFiles%\\Unity\\Hub\\Editor\\* | managed | Unity | via hub",
            "**\\node_modules | review | Node | npm install",
            "**\\steamapps\\common\\* | managed | Steam | via Steam",
            "%USERPROFILE% | info | Profile | look inside",
            "%ProgramFiles%\\* | program | Program | uninstall",
            "%MISSING%\\x | safe | Nothing | -"), ENV::get);

    private final FileNode root = FileNode.root(Path.of("C:\\"), 0);

    private FileNode folder(String path, long size) {
        FileNode node = root;
        for (Path part : Path.of(path)) {
            FileNode parent = node;
            node = parent.getChildren().stream()
                    .filter(c -> part.toString().equals(c.getName()))
                    .findFirst()
                    .orElseGet(() -> parent.addDirectory(part.toString(), 0));
        }
        node.addFile("data.bin", size, 0);
        node.addTotals(size, 1);
        return node;
    }

    private static String title(Optional<FolderHint> hint) {
        return hint.map(FolderHint::title).orElse(null);
    }

    @Test
    void matchesIgnoringCaseAndPrefersTheFirstRule() {
        FileNode editor = folder("program files\\Unity\\Hub\\Editor\\6000.2.9f1", 10);
        assertEquals("Unity", title(hints.find(editor)));
        assertEquals("Program", title(hints.find(root.find(Path.of("C:\\Program Files\\Unity")))));
        assertEquals("Node", title(hints.find(folder("work\\site\\node_modules", 10))));
        assertNull(title(hints.find(folder("work\\my_node_modules", 10))));
    }

    @Test
    void contentsInheritTheVerdictButNotGeneralInfo() {
        FileNode inside = folder("Program Files\\Unity\\Hub\\Editor\\6000.2.9f1\\Editor\\Data", 10);
        assertEquals("Unity", title(hints.explain(inside)));
        assertEquals("Unity", title(hints.explain(inside.getChildren().getFirst())));

        FileNode mine = folder("Users\\me\\Photos", 10);
        assertTrue(hints.explain(mine).isEmpty());
        assertEquals("Profile", title(hints.explain(mine.getParent())));
    }

    @Test
    void warnsAboutKnownFoldersInsideAnUnknownOne() {
        folder("Games\\steamapps\\common\\Portal", 100);
        folder("Games\\mods\\node_modules", 300);
        List<FolderHint> warnings = hints.warnings(root.find(Path.of("C:\\Games")));
        assertEquals(List.of("Node", "Steam"), warnings.stream().map(FolderHint::title).toList());
    }

    @Test
    void aProgramFolderStillWarnsAboutWhatIsInside() {
        folder("Program Files\\Games\\steamapps\\common\\Portal", 100);
        List<FolderHint> warnings = hints.warnings(root.find(Path.of("C:\\Program Files\\Games")));
        assertEquals(List.of("Program", "Steam"), warnings.stream().map(FolderHint::title).toList());
    }

    @Test
    void groupsSuggestionsBySizeWithoutCountingNestedFoldersTwice() {
        folder("lib\\steamapps\\common\\A", 500);
        folder("lib\\steamapps\\common\\B", 700);
        folder("work\\one\\node_modules", 200);
        folder("work\\one\\node_modules\\x\\node_modules", 50);
        folder("skip\\node_modules", 900);
        folder("Program Files\\Tool", 5000);

        List<FolderHints.Group> groups = hints.suggestions(root, 100, List.of(Path.of("C:\\skip\\node_modules")));

        assertEquals(List.of("Steam", "Node"), groups.stream().map(g -> g.hint().title()).toList());
        assertEquals(1200, groups.get(0).size());
        assertEquals("B", groups.get(0).nodes().getFirst().getName());
        assertEquals(250, groups.get(1).size());
        assertTrue(hints.suggestions(root, 10_000, List.of()).isEmpty());
    }

    @Test
    void worksWhenTheScanRootIsInsideAKnownFolder() {
        FileNode editor = FileNode.root(Path.of("C:\\Program Files\\Unity\\Hub\\Editor\\6000.2.9f1"), 0);
        assertEquals("Unity", title(hints.find(editor)));
    }

    @Test
    void builtInListIsValid() {
        FolderHints builtIn = FolderHints.load();
        FileNode windows = root.addDirectory("Windows", 0);
        assertEquals(Verdict.KEEP, builtIn.find(windows).orElseThrow().verdict());
    }
}
