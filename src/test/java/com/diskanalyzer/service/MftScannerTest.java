package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MftScannerTest {

    private static final int RECORD_SIZE = 1024;
    private static final long MB = 1024 * 1024;
    // 2024-01-01T00:00:00Z as a Windows FILETIME.
    private static final long FILETIME = 133_485_408_000_000_000L;
    private static final long MILLIS = 1_704_067_200_000L;

    private final MftScanner scanner = new MftScanner(MB);

    @Test
    void buildsTreeFromRecords() {
        MftScanner.Table t = parse(
                dir(5, 5, "."),
                dir(30, 5, "Users"),
                dir(31, 30, "Docs"),
                file(40, 31, "movie.mkv", 5 * MB),
                file(41, 31, "a.txt", 100),
                file(42, 31, "b.txt", 300),
                file(43, 5, "pagefile.sys", 8 * MB));
        FileNode root = scanner.build(Path.of("C:\\"), t).root();

        assertEquals(13 * MB + 400, root.getSize());
        assertEquals(4, root.getFileCount());
        FileNode docs = child(child(root, "Users"), "Docs");
        assertEquals(5 * MB + 400, docs.getSize());
        assertEquals(3, docs.getFileCount());
        assertEquals(5 * MB, child(docs, "movie.mkv").getSize());
        FileNode aggregate = docs.getChildren().stream().filter(FileNode::isAggregate).findFirst().orElseThrow();
        assertEquals(400, aggregate.getSize());
        assertEquals(2, aggregate.getFileCount());
        assertEquals(MILLIS, child(docs, "movie.mkv").getLastModified());
        assertEquals(Path.of("C:\\Users\\Docs\\movie.mkv"), child(docs, "movie.mkv").getPath());
    }

    @Test
    void skipsJunctionsDeletedRecordsAndMetadata() {
        MftScanner.Table t = parse(
                dir(5, 5, "."),
                dir(11, 5, "$Extend"),
                file(30, 11, "$UsnJrnl", 50 * MB),
                junction(31, 5, "Documents and Settings"),
                file(32, 31, "inside.bin", 2 * MB),
                deleted(33, 5, "gone.bin", 3 * MB),
                file(34, 5, "kept.bin", 2 * MB),
                file(35, 999, "orphan.bin", 2 * MB));
        MftScanner.Tree tree = scanner.build(Path.of("C:\\"), t);

        assertEquals(2 * MB, tree.root().getSize());
        assertEquals(1, tree.files());
        assertEquals(0, tree.dirs());
        assertEquals(List.of("kept.bin"), tree.root().getChildren().stream().map(FileNode::getName).toList());
    }

    @Test
    void countsHardLinksInEveryFolderAndIgnoresShortNames() {
        MftScanner.Table t = parse(
                dir(5, 5, "."),
                dir(30, 5, "a"),
                dir(31, 5, "b"),
                record(40, 0, 0x01,
                        standardInfo(),
                        fileName(30, 1, "linked.bin"),
                        fileName(30, 2, "LINKED~1.BIN"),
                        fileName(31, 1, "linked.bin"),
                        nonResidentData(2 * MB)));
        FileNode root = scanner.build(Path.of("C:\\"), t).root();

        assertEquals(4 * MB, root.getSize());
        assertEquals(1, child(root, "a").getChildren().size());
        assertEquals(2 * MB, child(child(root, "b"), "linked.bin").getSize());
    }

    @Test
    void takesDataFromExtensionRecords() {
        MftScanner.Table t = parse(
                dir(5, 5, "."),
                record(40, 0, 0x01, standardInfo(), attributeList(), fileName(5, 1, "fragmented.vhdx")),
                record(41, 40, 0x01, nonResidentData(7 * MB)));
        FileNode root = scanner.build(Path.of("C:\\"), t).root();

        assertEquals(7 * MB, child(root, "fragmented.vhdx").getSize());
    }

    @Test
    void ignoresNamedStreams() {
        MftScanner.Table t = parse(
                dir(5, 5, "."),
                record(40, 0, 0x01, standardInfo(), fileName(5, 1, "photo.jpg"),
                        residentData(200), namedData(9 * MB)));

        assertEquals(200, scanner.build(Path.of("C:\\"), t).root().getSize());
    }

    @Test
    void rejectsTornRecords() {
        byte[] rec = record(40, 0, 0x01, standardInfo(), fileName(5, 1, "x"), residentData(10));
        rec[RECORD_SIZE - 1] ^= 0x55;
        MftScanner.Table t = new MftScanner.Table(64);

        assertEquals(-1, scanner.parse(rec, 0, RECORD_SIZE, 40, t));
        assertEquals(0, t.flags[40]);
    }

    @Test
    void decodesRunLists() {
        // 0x20 clusters at 0x1000, then 0x10 clusters 0x800 back, then a sparse run.
        byte[] runs = {0x21, 0x20, 0x00, 0x10, 0x21, 0x10, 0x00, (byte) 0xF8, 0x01, 0x05, 0x00};
        List<long[]> decoded = MftScanner.parseRuns(runs, 0, runs.length);

        assertEquals(3, decoded.size());
        assertArrayEquals(new long[] {0x1000, 0x20}, decoded.get(0));
        assertArrayEquals(new long[] {0x800, 0x10}, decoded.get(1));
        assertArrayEquals(new long[] {-1, 5}, decoded.get(2));
    }

    @Test
    void readsBootSector() throws Exception {
        byte[] boot = new byte[512];
        System.arraycopy("NTFS    ".getBytes(StandardCharsets.US_ASCII), 0, boot, 3, 8);
        ByteBuffer b = ByteBuffer.wrap(boot).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort(0x0B, (short) 512);
        b.put(0x0D, (byte) 8);
        b.putLong(0x30, 786432);
        b.put(0x40, (byte) -10);
        MftScanner.Geometry geo = MftScanner.Geometry.parse(boot);

        assertEquals(4096, geo.clusterSize());
        assertEquals(786432L * 4096, geo.mftOffset());
        assertEquals(1024, geo.recordSize());
    }

    @Test
    void supportsOnlyDriveRoots() {
        assertFalse(MftScanner.supports(Path.of("C:\\Users")));
        assertFalse(MftScanner.supports(Path.of("relative")));
    }

    @Test
    void smallFilesDoNotKeepNames() {
        MftScanner.Table t = parse(dir(5, 5, "."), file(40, 5, "tiny.txt", 10), file(41, 5, "big.iso", 3 * MB));

        assertNull(t.name[40]);
        assertEquals("big.iso", t.name[41]);
        assertTrue(t.usable(40));
    }

    // Record builders. Layout follows the NTFS on-disk format.

    private MftScanner.Table parse(byte[]... records) {
        MftScanner.Table t = new MftScanner.Table(1024);
        for (byte[] rec : records) {
            int no = ByteBuffer.wrap(rec).order(ByteOrder.LITTLE_ENDIAN).getInt(0x2C);
            scanner.parse(rec, 0, RECORD_SIZE, no, t);
        }
        return t;
    }

    private static byte[] dir(int no, int parent, String name) {
        return record(no, 0, 0x03, standardInfo(), fileName(parent, 1, name));
    }

    private static byte[] junction(int no, int parent, String name) {
        return record(no, 0, 0x03, standardInfo(), fileName(parent, 1, name), reparse(MftScanner.TAG_MOUNT_POINT));
    }

    private static byte[] file(int no, int parent, String name, long size) {
        byte[] data = size < 700 ? residentData((int) size) : nonResidentData(size);
        return record(no, 0, 0x01, standardInfo(), fileName(parent, 3, name), data);
    }

    private static byte[] deleted(int no, int parent, String name, long size) {
        return record(no, 0, 0x00, standardInfo(), fileName(parent, 1, name), nonResidentData(size));
    }

    private static byte[] record(int no, int base, int flags, byte[]... attributes) {
        byte[] rec = new byte[RECORD_SIZE];
        ByteBuffer b = ByteBuffer.wrap(rec).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0, 0x454C4946);
        b.putShort(0x04, (short) 0x30);
        b.putShort(0x06, (short) (RECORD_SIZE / 512 + 1));
        b.putShort(0x14, (short) 0x38);
        b.putShort(0x16, (short) flags);
        b.putLong(0x20, base);
        b.putInt(0x2C, no);
        int pos = 0x38;
        for (byte[] a : attributes) {
            System.arraycopy(a, 0, rec, pos, a.length);
            pos += a.length;
        }
        b.putInt(pos, MftScanner.ATTR_END);
        b.putInt(0x18, pos + 8);
        b.putInt(0x1C, RECORD_SIZE);

        // Moves the last two bytes of every 512-byte block into the update sequence array.
        short usn = 0x0007;
        b.putShort(0x30, usn);
        for (int i = 1; i <= RECORD_SIZE / 512; i++) {
            int at = i * 512 - 2;
            b.putShort(0x30 + 2 * i, b.getShort(at));
            b.putShort(at, usn);
        }
        return rec;
    }

    private static byte[] resident(int type, byte[] value) {
        int length = align8(0x18 + value.length);
        ByteBuffer b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0, type);
        b.putInt(4, length);
        b.put(8, (byte) 0);
        b.putInt(0x10, value.length);
        b.putShort(0x14, (short) 0x18);
        b.put(0x18, value);
        return b.array();
    }

    private static byte[] standardInfo() {
        ByteBuffer v = ByteBuffer.allocate(0x48).order(ByteOrder.LITTLE_ENDIAN);
        v.putLong(0, FILETIME);
        v.putLong(8, FILETIME);
        return resident(MftScanner.ATTR_STANDARD_INFORMATION, v.array());
    }

    private static byte[] fileName(int parent, int namespace, String name) {
        byte[] chars = name.getBytes(StandardCharsets.UTF_16LE);
        ByteBuffer v = ByteBuffer.allocate(0x42 + chars.length).order(ByteOrder.LITTLE_ENDIAN);
        v.putLong(0, parent | (1L << 48));
        v.put(0x40, (byte) name.length());
        v.put(0x41, (byte) namespace);
        v.put(0x42, chars);
        return resident(MftScanner.ATTR_FILE_NAME, v.array());
    }

    private static byte[] residentData(int size) {
        return resident(MftScanner.ATTR_DATA, new byte[size]);
    }

    private static byte[] attributeList() {
        return resident(MftScanner.ATTR_ATTRIBUTE_LIST, new byte[32]);
    }

    private static byte[] reparse(int tag) {
        ByteBuffer v = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        v.putInt(0, tag);
        return resident(MftScanner.ATTR_REPARSE_POINT, v.array());
    }

    private static byte[] nonResidentData(long size) {
        return nonResident(MftScanner.ATTR_DATA, "", size);
    }

    private static byte[] namedData(long size) {
        return nonResident(MftScanner.ATTR_DATA, "Zone", size);
    }

    private static byte[] nonResident(int type, String name, long size) {
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_16LE);
        int runsAt = align8(0x40 + nameBytes.length);
        int length = align8(runsAt + 8);
        ByteBuffer b = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0, type);
        b.putInt(4, length);
        b.put(8, (byte) 1);
        b.put(9, (byte) name.length());
        b.putShort(0x0A, (short) 0x40);
        b.putLong(0x10, 0);
        b.putShort(0x20, (short) runsAt);
        b.putLong(0x28, align8((int) Math.min(size, Integer.MAX_VALUE)));
        b.putLong(0x30, size);
        b.putLong(0x38, size);
        b.put(0x40, nameBytes);
        b.put(runsAt, new byte[] {0x11, 0x01, 0x10, 0x00});
        return b.array();
    }

    private static int align8(int n) {
        return (n + 7) & ~7;
    }

    private static FileNode child(FileNode node, String name) {
        Map<String, FileNode> byName = node.getChildren().stream().filter(c -> !c.isAggregate())
                .collect(Collectors.toMap(FileNode::getName, Function.identity()));
        FileNode c = byName.get(name);
        if (c == null) {
            throw new AssertionError(name + " not found in " + byName.keySet());
        }
        return c;
    }
}
