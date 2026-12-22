package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.JournalMark;
import com.diskanalyzer.model.ScanResult;
import com.fasterxml.jackson.core.JsonEncoding;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/** Streams the JSON: a full disk has hundreds of thousands of nodes. */
public class ScanCache {

    private static final int VERSION = 1;

    private static final String LAST = "last-scan.json";

    private final Path dir;
    private final JsonFactory json = new JsonFactory();

    public ScanCache(Path dir) {
        this.dir = dir;
    }

    // Every drive has its own file, folders share one.
    private Path fileFor(Path root) {
        return dir.resolve(root.getParent() == null && root.toString().matches("[A-Za-z]:\\\\")
                ? "scan-" + root.toString().charAt(0) + ".json" : LAST);
    }

    public synchronized void save(ScanResult result) throws IOException {
        Path file = fileFor(result.root().getPath());
        Files.createDirectories(dir);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (JsonGenerator g = json.createGenerator(tmp.toFile(), JsonEncoding.UTF8)) {
            g.writeStartObject();
            g.writeNumberField("version", VERSION);
            g.writeNumberField("startedAt", result.startedAt().toEpochMilli());
            g.writeNumberField("timeMs", result.time().toMillis());
            g.writeNumberField("files", result.files());
            g.writeNumberField("dirs", result.dirs());
            g.writeNumberField("skipped", result.skipped());
            if (result.mark() != null) {
                g.writeNumberField("journalId", result.mark().journalId());
                g.writeNumberField("usn", result.mark().usn());
            }
            g.writeFieldName("root");
            writeNode(g, result.root());
            g.writeEndObject();
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    /** The most recent scan of any drive or folder. */
    public synchronized Optional<ScanResult> loadLast() throws IOException {
        if (!Files.isDirectory(dir)) {
            return Optional.empty();
        }
        List<Path> files;
        try (Stream<Path> list = Files.list(dir)) {
            files = list.filter(f -> f.getFileName().toString().matches("scan-[A-Z]\\.json|" + LAST)).toList();
        }
        Path newest = null;
        FileTime time = null;
        for (Path f : files) {
            FileTime t = Files.getLastModifiedTime(f);
            if (time == null || t.compareTo(time) > 0) {
                newest = f;
                time = t;
            }
        }
        return newest == null ? Optional.empty() : read(newest);
    }

    public synchronized Optional<ScanResult> load(Path root) throws IOException {
        return read(fileFor(root)).filter(r -> r.root().getPath().equals(root));
    }

    private Optional<ScanResult> read(Path file) throws IOException {
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try (JsonParser p = json.createParser(file.toFile())) {
            expect(p.nextToken(), JsonToken.START_OBJECT);
            long startedAt = 0;
            long timeMs = 0;
            long files = 0;
            long dirs = 0;
            int skipped = 0;
            long journalId = 0;
            long usn = 0;
            FileNode root = null;
            while (p.nextToken() == JsonToken.FIELD_NAME) {
                String field = p.currentName();
                p.nextToken();
                switch (field) {
                    case "version" -> {
                        if (p.getIntValue() != VERSION) {
                            return Optional.empty();
                        }
                    }
                    case "startedAt" -> startedAt = p.getLongValue();
                    case "timeMs" -> timeMs = p.getLongValue();
                    case "files" -> files = p.getLongValue();
                    case "dirs" -> dirs = p.getLongValue();
                    case "skipped" -> skipped = p.getIntValue();
                    case "journalId" -> journalId = p.getLongValue();
                    case "usn" -> usn = p.getLongValue();
                    case "root" -> root = readNode(p, null);
                    default -> p.skipChildren();
                }
            }
            if (root == null) {
                return Optional.empty();
            }
            return Optional.of(new ScanResult(root, files, dirs, skipped,
                    Instant.ofEpochMilli(startedAt), Duration.ofMillis(timeMs), false,
                    journalId == 0 ? null : new JournalMark(journalId, usn)));
        }
    }

    private void writeNode(JsonGenerator g, FileNode node) throws IOException {
        g.writeStartObject();
        g.writeStringField("t", node.isAggregate() ? "a" : node.isDirectory() ? "d" : "f");
        if (node.getName() != null) {
            g.writeStringField("n", node.getName());
        }
        g.writeNumberField("m", node.getLastModified());
        if (!node.isDirectory()) {
            g.writeNumberField("s", node.getSize());
            if (node.isAggregate()) {
                g.writeNumberField("c", node.getFileCount());
            }
        }
        if (node.hasChildren()) {
            g.writeArrayFieldStart("ch");
            for (FileNode child : node.getChildren()) {
                writeNode(g, child);
            }
            g.writeEndArray();
        }
        g.writeEndObject();
    }

    // Directory sizes are not stored; they are rebuilt from files while reading.
    private FileNode readNode(JsonParser p, FileNode parent) throws IOException {
        expect(p.currentToken(), JsonToken.START_OBJECT);
        String type = null;
        String name = null;
        long modified = 0;
        long size = 0;
        long count = 1;
        FileNode node = null;
        while (p.nextToken() == JsonToken.FIELD_NAME) {
            String field = p.currentName();
            p.nextToken();
            switch (field) {
                case "t" -> type = p.getText();
                case "n" -> name = p.getText();
                case "m" -> modified = p.getLongValue();
                case "s" -> size = p.getLongValue();
                case "c" -> count = p.getLongValue();
                case "ch" -> {
                    node = createNode(parent, type, name, modified, size, count);
                    expect(p.currentToken(), JsonToken.START_ARRAY);
                    while (p.nextToken() == JsonToken.START_OBJECT) {
                        readNode(p, node);
                    }
                    node.trim();
                }
                default -> p.skipChildren();
            }
        }
        return node != null ? node : createNode(parent, type, name, modified, size, count);
    }

    private FileNode createNode(FileNode parent, String type, String name, long modified, long size, long count)
            throws IOException {
        if (type == null) {
            throw new IOException("Broken cache: node without type");
        }
        if (parent == null) {
            return FileNode.root(Path.of(name), modified);
        }
        FileNode node = switch (type) {
            case "d" -> parent.addDirectory(name, modified);
            case "f" -> parent.addFile(name, size, modified);
            case "a" -> parent.addAggregate(size, count, modified);
            default -> throw new IOException("Broken cache: unknown node type " + type);
        };
        if (!node.isDirectory()) {
            parent.addTotals(node.getSize(), node.getFileCount());
        }
        return node;
    }

    private static void expect(JsonToken actual, JsonToken expected) throws IOException {
        if (actual != expected) {
            throw new IOException("Broken cache: expected " + expected + " but got " + actual);
        }
    }
}
