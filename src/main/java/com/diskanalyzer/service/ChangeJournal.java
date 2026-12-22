package com.diskanalyzer.service;

import com.diskanalyzer.model.JournalMark;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinDef.DWORD;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.platform.win32.WinNT.HANDLE;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.win32.W32APIOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.Closeable;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/** The NTFS log of changed files. Reading it without file names needs no admin rights. */
final class ChangeJournal implements Closeable {

    /** File ids of folders whose own entries changed, and of folders that were created, moved or replaced. */
    record Changes(Set<Long> changed, Set<Long> replaced) {
    }

    record Folder(Path path, long modified) {
    }

    private static final Logger log = LoggerFactory.getLogger(ChangeJournal.class);
    private static final int FSCTL_QUERY_USN_JOURNAL = 0x000900F4;
    private static final int FSCTL_READ_UNPRIVILEGED_USN_JOURNAL = 0x000903AB;
    private static final int FILE_TRAVERSE = 0x20;
    private static final int SHARE_ALL = 0x7;
    private static final int BUFFER = 1024 * 1024;
    private static final int CREATE_DELETE_RENAME_REPARSE = 0x100 | 0x200 | 0x1000 | 0x2000 | 0x100000;
    private static final long EPOCH_DIFFERENCE_MS = 11_644_473_600_000L;

    private final HANDLE volume;
    private final long id;
    private final long firstUsn;
    private final long nextUsn;

    private ChangeJournal(HANDLE volume, Memory info) {
        this.volume = volume;
        this.id = info.getLong(0);
        this.firstUsn = info.getLong(8);
        this.nextUsn = info.getLong(16);
    }

    /** Empty for drives without a journal. */
    static Optional<ChangeJournal> open(Path path) {
        String root = path.getRoot() == null ? "" : path.getRoot().toString();
        if (!root.matches("[A-Za-z]:\\\\")) {
            return Optional.empty();
        }
        HANDLE volume = Kernel32.INSTANCE.CreateFile("\\\\.\\" + root.substring(0, 2),
                FILE_TRAVERSE | WinNT.SYNCHRONIZE, SHARE_ALL, null, WinNT.OPEN_EXISTING, 0, null);
        if (WinBase.INVALID_HANDLE_VALUE.equals(volume)) {
            return Optional.empty();
        }
        Memory info = new Memory(80);
        if (!Kernel32.INSTANCE.DeviceIoControl(volume, FSCTL_QUERY_USN_JOURNAL, null, 0,
                info, (int) info.size(), new IntByReference(), null)) {
            log.debug("No change journal on {}: {}", root, Native.getLastError());
            Kernel32.INSTANCE.CloseHandle(volume);
            return Optional.empty();
        }
        return Optional.of(new ChangeJournal(volume, info));
    }

    static JournalMark markOf(Path path) {
        Optional<ChangeJournal> journal = open(path);
        if (journal.isEmpty()) {
            return null;
        }
        try (ChangeJournal j = journal.get()) {
            return j.mark();
        }
    }

    JournalMark mark() {
        return new JournalMark(id, nextUsn);
    }

    /** Empty if the journal no longer reaches back to the mark. */
    Optional<Changes> since(JournalMark mark) throws IOException {
        if (mark.journalId() != id || mark.usn() < firstUsn || mark.usn() > nextUsn) {
            return Optional.empty();
        }
        Changes changes = new Changes(new HashSet<>(), new HashSet<>());
        Memory request = new Memory(40);
        request.clear();
        request.setInt(8, -1);
        request.setLong(32, id);
        Memory out = new Memory(BUFFER);
        IntByReference returned = new IntByReference();
        long usn = mark.usn();
        while (usn < nextUsn) {
            request.setLong(0, usn);
            if (!Kernel32.INSTANCE.DeviceIoControl(volume, FSCTL_READ_UNPRIVILEGED_USN_JOURNAL,
                    request, (int) request.size(), out, BUFFER, returned, null)) {
                throw new IOException("Cannot read the change journal, error " + Native.getLastError());
            }
            int length = returned.getValue();
            if (length <= Long.BYTES) {
                break;
            }
            for (int at = Long.BYTES; at < length; at += out.getInt(at)) {
                if (out.getShort(at + 4) != 2) {
                    return Optional.empty();
                }
                changes.changed.add(out.getLong(at + 16));
                boolean directory = (out.getInt(at + 52) & WinNT.FILE_ATTRIBUTE_DIRECTORY) != 0;
                if (directory && (out.getInt(at + 40) & CREATE_DELETE_RENAME_REPARSE) != 0) {
                    changes.replaced.add(out.getLong(at + 8));
                }
            }
            usn = out.getLong(0);
        }
        return Optional.of(changes);
    }

    /** Empty if the folder is gone or not accessible. */
    Optional<Folder> resolve(long fileId) {
        Memory descriptor = new Memory(24);
        descriptor.clear();
        descriptor.setInt(0, 24);
        descriptor.setLong(8, fileId);
        HANDLE folder = Files.INSTANCE.OpenFileById(volume, descriptor, WinNT.FILE_READ_ATTRIBUTES, SHARE_ALL,
                null, WinNT.FILE_FLAG_BACKUP_SEMANTICS | WinNT.FILE_FLAG_OPEN_REPARSE_POINT);
        if (WinBase.INVALID_HANDLE_VALUE.equals(folder)) {
            return Optional.empty();
        }
        try {
            Memory basic = new Memory(40);
            char[] name = new char[32768];
            int length = Files.INSTANCE.GetFinalPathNameByHandle(folder, name, name.length, 0);
            if (length == 0 || length > name.length
                    || !Kernel32.INSTANCE.GetFileInformationByHandleEx(folder, 0, basic,
                    new DWORD(basic.size()))) {
                return Optional.empty();
            }
            String path = new String(name, 0, length);
            return Optional.of(new Folder(Path.of(path.startsWith("\\\\?\\") ? path.substring(4) : path),
                    basic.getLong(16) / 10_000 - EPOCH_DIFFERENCE_MS));
        } finally {
            Kernel32.INSTANCE.CloseHandle(folder);
        }
    }

    @Override
    public void close() {
        Kernel32.INSTANCE.CloseHandle(volume);
    }

    private interface Files extends StdCallLibrary {
        Files INSTANCE = Native.load("kernel32", Files.class, W32APIOptions.UNICODE_OPTIONS);

        HANDLE OpenFileById(HANDLE volume, Pointer id, int access, int share, Pointer security, int flags);

        int GetFinalPathNameByHandle(HANDLE file, char[] path, int length, int flags);
    }
}
