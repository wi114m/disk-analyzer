package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.ScanResult;
import com.diskanalyzer.util.WinUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.EOFException;
import java.io.RandomAccessFile;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Reads the NTFS master file table instead of walking the folders. Needs admin rights. */
public class MftScanner {

    private static final Logger log = LoggerFactory.getLogger(MftScanner.class);

    static final int ROOT_RECORD = 5;
    // Records below this are NTFS metadata ($MFT, $LogFile, $Extend and so on).
    static final int FIRST_USER_RECORD = 24;

    static final int ATTR_STANDARD_INFORMATION = 0x10;
    static final int ATTR_ATTRIBUTE_LIST = 0x20;
    static final int ATTR_FILE_NAME = 0x30;
    static final int ATTR_DATA = 0x80;
    static final int ATTR_REPARSE_POINT = 0xC0;
    static final int ATTR_END = 0xFFFFFFFF;

    static final int TAG_MOUNT_POINT = 0xA0000003;
    static final int TAG_SYMLINK = 0xA000000C;
    static final int NAMESPACE_DOS = 2;

    static final int RECORD_IN_USE = 0x01;
    static final int RECORD_DIRECTORY = 0x02;

    private static final int FILE_SIGNATURE = 0x454C4946; // "FILE"
    private static final int FIXUP_STRIDE = 512;
    private static final long REFERENCE_MASK = 0xFFFF_FFFF_FFFFL;
    private static final long FILETIME_EPOCH_MILLIS = 11_644_473_600_000L;
    private static final int CHUNK_SIZE = 4 << 20;
    private static final long PROGRESS_INTERVAL_NANOS = 100_000_000;

    private static final VarHandle SHORT = MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle INT = MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    private static volatile Boolean admin;

    private final long minFileSize;

    public MftScanner(long minFileSize) {
        this.minFileSize = minFileSize;
    }

    /** True for a drive root like C:\ on NTFS when the process can open the volume. */
    public static boolean supports(Path root) {
        if (root.getNameCount() != 0 || !root.toString().matches("[A-Za-z]:\\\\")) {
            return false;
        }
        if (admin == null) {
            admin = WinUtil.isAdmin();
        }
        if (!admin) {
            return false;
        }
        try {
            return "NTFS".equalsIgnoreCase(Files.getFileStore(root).type());
        } catch (IOException e) {
            return false;
        }
    }

    public ScanResult scan(Path root, BooleanSupplier cancelled, Scanner.ProgressListener listener) throws IOException {
        Instant start = Instant.now();
        // NIO paths cannot name a volume device, RandomAccessFile can.
        String volume = "\\\\.\\" + root.toString().substring(0, 2);
        Table table;
        try (RandomAccessFile file = new RandomAccessFile(volume, "r")) {
            table = read(new Volume(file.getChannel()), root, cancelled, listener);
        }
        Tree tree = build(root, table);
        Duration time = Duration.between(start, Instant.now());
        boolean wasCancelled = cancelled.getAsBoolean();
        log.info("MFT scan of {} {} in {} ms: {} files, {} dirs",
                root, wasCancelled ? "cancelled" : "finished", time.toMillis(), tree.files, tree.dirs);
        return new ScanResult(tree.root, tree.files, tree.dirs, 0, start, time, wasCancelled, null);
    }

    private Table read(Volume file, Path root, BooleanSupplier cancelled,
                       Scanner.ProgressListener listener) throws IOException {
        byte[] boot = new byte[4096];
        file.read(0, boot, boot.length);
        Geometry geo = Geometry.parse(boot);

        // Record 0 describes the table itself: where its pieces lie on the disk.
        byte[] first = new byte[Math.max(4096, geo.recordSize)];
        file.read(geo.mftOffset, first, first.length);
        if ((int) INT.get(first, 0) != FILE_SIGNATURE || !applyFixups(first, 0, geo.recordSize)) {
            throw new IOException("Bad $MFT record");
        }
        MftData mft = mftData(first, geo);
        long count = mft.size / geo.recordSize;
        if (count > Integer.MAX_VALUE - 8) {
            throw new IOException("MFT too large: " + count + " records");
        }
        Table table = new Table((int) count);

        int chunkRecords = Math.max(1, CHUNK_SIZE / geo.recordSize);
        byte[] buf = new byte[alignUp(chunkRecords * geo.recordSize, 4096)];
        long recordNo = 0;
        long files = 0;
        long bytes = 0;
        long lastReport = System.nanoTime();
        for (long[] run : mft.runs) {
            long runRecords = run[1] * geo.clusterSize / geo.recordSize;
            long done = 0;
            while (done < runRecords && recordNo < count) {
                if (cancelled.getAsBoolean()) {
                    return table;
                }
                int n = (int) Math.min(Math.min(chunkRecords, runRecords - done), count - recordNo);
                int length = n * geo.recordSize;
                if (run[0] < 0) {
                    Arrays.fill(buf, 0, length, (byte) 0);
                } else {
                    file.read(run[0] * geo.clusterSize + done * geo.recordSize, buf,
                            alignUp(length, geo.bytesPerSector));
                }
                for (int i = 0; i < n; i++) {
                    int owner = parse(buf, i * geo.recordSize, geo.recordSize, (int) (recordNo + i), table);
                    if (owner >= 0) {
                        files++;
                        bytes += table.size[owner];
                    }
                }
                recordNo += n;
                done += n;
                long now = System.nanoTime();
                if (listener != null && now - lastReport >= PROGRESS_INTERVAL_NANOS) {
                    lastReport = now;
                    listener.onProgress(files, bytes, root);
                }
            }
        }
        return table;
    }

    /** Raw volume reads need sector aligned buffers on some controllers. */
    private static final class Volume {
        private final FileChannel channel;
        private final ByteBuffer buffer = ByteBuffer.allocateDirect(CHUNK_SIZE + 8192).alignedSlice(4096);

        Volume(FileChannel channel) {
            this.channel = channel;
        }

        void read(long position, byte[] dst, int length) throws IOException {
            int done = 0;
            while (done < length) {
                int n = Math.min(length - done, buffer.capacity());
                buffer.clear().limit(n);
                while (buffer.hasRemaining()) {
                    if (channel.read(buffer, position + done + buffer.position()) < 0) {
                        throw new EOFException("Volume ended at " + (position + done + buffer.position()));
                    }
                }
                buffer.get(0, dst, done, n);
                done += n;
            }
        }
    }

    private static int alignUp(int value, int alignment) {
        return (value + alignment - 1) / alignment * alignment;
    }

    record Geometry(int bytesPerSector, long clusterSize, long mftOffset, int recordSize) {
        static Geometry parse(byte[] boot) throws IOException {
            if (!new String(boot, 3, 8, StandardCharsets.US_ASCII).equals("NTFS    ")) {
                throw new IOException("Not an NTFS boot sector");
            }
            int bytesPerSector = Short.toUnsignedInt((short) SHORT.get(boot, 0x0B));
            int sectorsPerCluster = boot[0x0D] & 0xFF;
            // Values above 0x80 encode large clusters as a negative power of two.
            long clusterSize = sectorsPerCluster <= 0x80
                    ? (long) sectorsPerCluster * bytesPerSector
                    : (long) bytesPerSector << (256 - sectorsPerCluster);
            long mftCluster = (long) LONG.get(boot, 0x30);
            byte perRecord = boot[0x40];
            int recordSize = perRecord > 0 ? (int) (perRecord * clusterSize) : 1 << -perRecord;
            if (bytesPerSector == 0 || clusterSize == 0 || recordSize < 256 || recordSize > 65536) {
                throw new IOException("Unexpected NTFS geometry");
            }
            return new Geometry(bytesPerSector, clusterSize, mftCluster * clusterSize, recordSize);
        }
    }

    private record MftData(long size, List<long[]> runs) {
    }

    private static MftData mftData(byte[] record, Geometry geo) throws IOException {
        int end = Math.min(record.length, geo.recordSize);
        int pos = Short.toUnsignedInt((short) SHORT.get(record, 0x14));
        while (pos + 8 <= end) {
            int type = (int) INT.get(record, pos);
            int length = (int) INT.get(record, pos + 4);
            if (type == ATTR_END || length <= 0 || pos + length > end) {
                break;
            }
            if (type == ATTR_DATA && record[pos + 8] != 0 && record[pos + 9] == 0) {
                long lowestVcn = (long) LONG.get(record, pos + 0x10);
                long highestVcn = (long) LONG.get(record, pos + 0x18);
                long allocated = (long) LONG.get(record, pos + 0x28);
                long size = (long) LONG.get(record, pos + 0x30);
                if (lowestVcn != 0 || (highestVcn + 1) * geo.clusterSize < allocated) {
                    // The rest of the run list sits in another record; rare enough to fall back.
                    throw new IOException("$MFT data is split over several records");
                }
                int runsAt = pos + Short.toUnsignedInt((short) SHORT.get(record, pos + 0x20));
                return new MftData(size, parseRuns(record, runsAt, pos + length));
            }
            pos += length;
        }
        throw new IOException("$MFT has no data attribute");
    }

    /** Decodes an NTFS run list into {first cluster, cluster count} pairs; -1 marks a sparse run. */
    static List<long[]> parseRuns(byte[] buf, int pos, int end) {
        List<long[]> runs = new ArrayList<>();
        long lcn = 0;
        while (pos < end) {
            int header = buf[pos] & 0xFF;
            if (header == 0) {
                break;
            }
            int lengthBytes = header & 0x0F;
            int offsetBytes = header >>> 4;
            pos++;
            long length = 0;
            for (int i = 0; i < lengthBytes; i++) {
                length |= (long) (buf[pos + i] & 0xFF) << (8 * i);
            }
            pos += lengthBytes;
            if (offsetBytes == 0) {
                runs.add(new long[] {-1, length});
                continue;
            }
            long delta = 0;
            for (int i = 0; i < offsetBytes; i++) {
                delta |= (long) (buf[pos + i] & 0xFF) << (8 * i);
            }
            // The offset is signed and relative to the previous run.
            int shift = 64 - 8 * offsetBytes;
            delta = (delta << shift) >> shift;
            pos += offsetBytes;
            lcn += delta;
            runs.add(new long[] {lcn, length});
        }
        return runs;
    }

    /** Restores the last two bytes of every 512-byte block. Returns false for a torn record. */
    static boolean applyFixups(byte[] buf, int off, int recordSize) {
        int usaOffset = Short.toUnsignedInt((short) SHORT.get(buf, off + 4));
        int usaCount = Short.toUnsignedInt((short) SHORT.get(buf, off + 6));
        if (usaCount < 2 || usaOffset + usaCount * 2 > recordSize) {
            return false;
        }
        int usa = off + usaOffset;
        for (int i = 1; i < usaCount; i++) {
            int at = off + i * FIXUP_STRIDE - 2;
            if (at + 2 > off + recordSize) {
                break;
            }
            if (buf[at] != buf[usa] || buf[at + 1] != buf[usa + 1]) {
                return false;
            }
            buf[at] = buf[usa + 2 * i];
            buf[at + 1] = buf[usa + 2 * i + 1];
        }
        return true;
    }

    /** Returns the record number for a base record of a file in use, otherwise -1. */
    int parse(byte[] buf, int off, int recordSize, int recordNo, Table t) {
        if ((int) INT.get(buf, off) != FILE_SIGNATURE || !applyFixups(buf, off, recordSize)) {
            return -1;
        }
        int flags = Short.toUnsignedInt((short) SHORT.get(buf, off + 0x16));
        if ((flags & RECORD_IN_USE) == 0) {
            return -1;
        }
        long base = (long) LONG.get(buf, off + 0x20) & REFERENCE_MASK;
        boolean isBase = base == 0;
        int owner = isBase ? recordNo : (int) base;
        if (owner < 0 || owner >= t.count) {
            return -1;
        }
        if (isBase) {
            t.flags[owner] |= Table.IN_USE;
            if ((flags & RECORD_DIRECTORY) != 0) {
                t.flags[owner] |= Table.DIRECTORY;
            }
        }

        boolean hasAttributeList = false;
        int nameCount = 0;
        int[] nameParents = null;
        String[] names = null;
        int used = (int) INT.get(buf, off + 0x18);
        int end = off + Math.min(recordSize, used > 0 ? used : recordSize);
        int pos = off + Short.toUnsignedInt((short) SHORT.get(buf, off + 0x14));
        while (pos + 16 <= end) {
            int type = (int) INT.get(buf, pos);
            int length = (int) INT.get(buf, pos + 4);
            if (type == ATTR_END || length < 16 || pos + length > end) {
                break;
            }
            boolean resident = buf[pos + 8] == 0;
            int nameLength = buf[pos + 9] & 0xFF;
            int value = pos + Short.toUnsignedInt((short) SHORT.get(buf, pos + 0x14));
            switch (type) {
                case ATTR_STANDARD_INFORMATION -> {
                    if (resident && value + 16 <= end) {
                        t.modified[owner] = (long) LONG.get(buf, value + 8) / 10_000 - FILETIME_EPOCH_MILLIS;
                    }
                }
                case ATTR_ATTRIBUTE_LIST -> hasAttributeList = true;
                case ATTR_FILE_NAME -> {
                    if (!resident || value + 0x42 > end) {
                        break;
                    }
                    int namespace = buf[value + 0x41] & 0xFF;
                    int chars = buf[value + 0x40] & 0xFF;
                    if (namespace == NAMESPACE_DOS || value + 0x42 + chars * 2 > end) {
                        break;
                    }
                    if (names == null) {
                        names = new String[2];
                        nameParents = new int[2];
                    } else if (nameCount == names.length) {
                        names = Arrays.copyOf(names, nameCount * 2);
                        nameParents = Arrays.copyOf(nameParents, nameCount * 2);
                    }
                    nameParents[nameCount] = (int) ((long) LONG.get(buf, value) & REFERENCE_MASK);
                    names[nameCount] = new String(buf, value + 0x42, chars * 2, StandardCharsets.UTF_16LE);
                    nameCount++;
                }
                case ATTR_DATA -> {
                    // Only the main stream counts, like the size Explorer shows.
                    if (nameLength != 0) {
                        break;
                    }
                    if (resident) {
                        t.size[owner] = Integer.toUnsignedLong((int) INT.get(buf, pos + 0x10));
                    } else if ((long) LONG.get(buf, pos + 0x10) == 0) {
                        t.size[owner] = (long) LONG.get(buf, pos + 0x30);
                    }
                }
                case ATTR_REPARSE_POINT -> {
                    if (resident && value + 4 <= end) {
                        int tag = (int) INT.get(buf, value);
                        if (tag == TAG_MOUNT_POINT || tag == TAG_SYMLINK) {
                            t.flags[owner] |= Table.LINK;
                        }
                    }
                }
                default -> {
                }
            }
            pos += length;
        }

        // Small files go into the folder's aggregate, so their names are not needed.
        boolean keepNames = !isBase || hasAttributeList
                || (t.flags[owner] & Table.DIRECTORY) != 0 || t.size[owner] >= minFileSize;
        for (int i = 0; i < nameCount; i++) {
            String name = keepNames ? names[i] : null;
            if ((t.flags[owner] & Table.NAMED) == 0) {
                t.flags[owner] |= Table.NAMED;
                t.parent[owner] = nameParents[i];
                t.name[owner] = names[i];
            } else if (nameParents[i] != t.parent[owner] || !names[i].equals(t.name[owner])) {
                t.links.add(new Link(owner, nameParents[i], name));
            }
        }
        if (isBase && !keepNames) {
            t.name[owner] = null;
        }
        return isBase && (t.flags[owner] & Table.DIRECTORY) == 0 ? owner : -1;
    }

    record Link(int record, int parent, String name) {
    }

    static final class Table {
        static final byte IN_USE = 1;
        static final byte DIRECTORY = 2;
        static final byte LINK = 4;
        static final byte NAMED = 8;

        final int count;
        final int[] parent;
        final long[] size;
        final long[] modified;
        final String[] name;
        final byte[] flags;
        final List<Link> links = new ArrayList<>();

        Table(int count) {
            this.count = count;
            parent = new int[count];
            size = new long[count];
            modified = new long[count];
            name = new String[count];
            flags = new byte[count];
        }

        boolean usable(int record) {
            return record >= 0 && record < count
                    && (flags[record] & (IN_USE | LINK | NAMED)) == (IN_USE | NAMED);
        }

        boolean isDirectory(int record) {
            return (flags[record] & DIRECTORY) != 0;
        }
    }

    record Tree(FileNode root, long files, long dirs) {
    }

    Tree build(Path rootPath, Table t) {
        int[] dirIndex = new int[t.count];
        Arrays.fill(dirIndex, UNKNOWN);
        List<FileNode> nodes = new ArrayList<>();
        IntList parents = new IntList();

        FileNode root = FileNode.root(rootPath, t.count > ROOT_RECORD ? t.modified[ROOT_RECORD] : 0);
        if (t.count > ROOT_RECORD) {
            dirIndex[ROOT_RECORD] = 0;
        }
        nodes.add(root);
        parents.add(-1);

        IntList chain = new IntList();
        for (int r = FIRST_USER_RECORD; r < t.count; r++) {
            if (dirIndex[r] == UNKNOWN && t.usable(r) && t.isDirectory(r)) {
                resolve(r, t, dirIndex, nodes, parents, chain);
            }
        }

        int dirs = nodes.size();
        long[] directSize = new long[dirs];
        long[] directFiles = new long[dirs];
        long[] smallSize = new long[dirs];
        long[] smallFiles = new long[dirs];
        long[] smallModified = new long[dirs];
        long files = 0;
        for (int r = FIRST_USER_RECORD; r < t.count; r++) {
            if (t.usable(r) && !t.isDirectory(r)) {
                files += place(r, t.parent[r], t.name[r], t, dirIndex, nodes,
                        directSize, directFiles, smallSize, smallFiles, smallModified);
            }
        }
        for (Link link : t.links) {
            if (t.usable(link.record) && !t.isDirectory(link.record)) {
                files += place(link.record, link.parent, link.name, t, dirIndex, nodes,
                        directSize, directFiles, smallSize, smallFiles, smallModified);
            }
        }

        // Parents were created before their children, so a backward pass sums every subtree.
        for (int i = dirs - 1; i >= 0; i--) {
            FileNode node = nodes.get(i);
            if (smallFiles[i] > 0) {
                node.addAggregate(smallSize[i], smallFiles[i], smallModified[i]);
            }
            node.setTotals(directSize[i], directFiles[i]);
            node.trim();
            int p = parents.get(i);
            if (p >= 0) {
                directSize[p] += directSize[i];
                directFiles[p] += directFiles[i];
            }
        }
        return new Tree(root, files, dirs - 1);
    }

    private static final int UNKNOWN = -1;
    private static final int UNREACHABLE = -2;

    // Walks up to the first folder already known, then creates the missing ones top down.
    private static void resolve(int record, Table t, int[] dirIndex, List<FileNode> nodes,
                                IntList parents, IntList chain) {
        chain.clear();
        int r = record;
        int found;
        while (true) {
            if (r < 0 || r >= t.count) {
                found = UNREACHABLE;
                break;
            }
            if (dirIndex[r] != UNKNOWN) {
                found = dirIndex[r];
                break;
            }
            if (r < FIRST_USER_RECORD || !t.usable(r) || !t.isDirectory(r) || chain.size() > 4096) {
                found = UNREACHABLE;
                break;
            }
            // Marks the chain so that a broken parent loop ends here.
            dirIndex[r] = UNREACHABLE;
            chain.add(r);
            r = t.parent[r];
        }
        for (int i = chain.size() - 1; i >= 0; i--) {
            int c = chain.get(i);
            if (found < 0) {
                dirIndex[c] = UNREACHABLE;
                continue;
            }
            FileNode node = nodes.get(found).addDirectory(t.name[c], t.modified[c]);
            nodes.add(node);
            parents.add(found);
            found = nodes.size() - 1;
            dirIndex[c] = found;
        }
    }

    private int place(int record, int parentRecord, String name, Table t, int[] dirIndex, List<FileNode> nodes,
                      long[] directSize, long[] directFiles, long[] smallSize, long[] smallFiles,
                      long[] smallModified) {
        if (parentRecord < 0 || parentRecord >= t.count || dirIndex[parentRecord] < 0) {
            return 0;
        }
        int d = dirIndex[parentRecord];
        long size = t.size[record];
        long modified = t.modified[record];
        if (size >= minFileSize && name != null) {
            nodes.get(d).addFile(name, size, modified);
        } else {
            smallSize[d] += size;
            smallFiles[d]++;
            smallModified[d] = Math.max(smallModified[d], modified);
        }
        directSize[d] += size;
        directFiles[d]++;
        return 1;
    }

    private static final class IntList {
        private int[] items = new int[64];
        private int size;

        void add(int value) {
            if (size == items.length) {
                items = Arrays.copyOf(items, size * 2);
            }
            items[size++] = value;
        }

        int get(int i) {
            return items[i];
        }

        int size() {
            return size;
        }

        void clear() {
            size = 0;
        }
    }
}
