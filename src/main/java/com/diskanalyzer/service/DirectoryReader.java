package com.diskanalyzer.service;

import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.platform.win32.WinError;
import com.sun.jna.platform.win32.WinNT;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;

/** Lists a folder with one open and large reads. Files.walkFileTree opens it twice and is several times slower. */
final class DirectoryReader {

    interface Visitor {
        void entry(String name, boolean directory, long size, long modified);
    }

    private static final int BUFFER = 64 * 1024;
    private static final int FULL_DIRECTORY_INFO = 14;
    private static final long INVALID_HANDLE = -1;
    private static final long EPOCH_DIFFERENCE_MS = 11_644_473_600_000L;

    // Offsets in FILE_FULL_DIR_INFO.
    private static final int LAST_WRITE = 24;
    private static final int END_OF_FILE = 40;
    private static final int ATTRIBUTES = 56;
    private static final int NAME_LENGTH = 60;
    private static final int REPARSE_TAG = 64;
    private static final int NAME = 68;

    private static final int TAG_SYMLINK = 0xA000000C;
    private static final int TAG_MOUNT_POINT = 0xA0000003;

    private static final ThreadLocal<Memory> BUFFERS = ThreadLocal.withInitial(() -> new Memory(BUFFER));

    static {
        Native.register(DirectoryReader.class, "kernel32");
    }

    private DirectoryReader() {
    }

    private static native Pointer CreateFileW(WString name, int access, int share, Pointer security,
                                              int disposition, int flags, Pointer template);

    private static native boolean GetFileInformationByHandleEx(Pointer handle, int infoClass, Pointer buffer, int size);

    private static native boolean CloseHandle(Pointer handle);

    /** Symlinks and junctions are left out. */
    static void list(String dir, Visitor visitor) throws IOException {
        Pointer handle = CreateFileW(new WString(extended(dir)), WinNT.FILE_LIST_DIRECTORY,
                WinNT.FILE_SHARE_READ | WinNT.FILE_SHARE_WRITE | WinNT.FILE_SHARE_DELETE, null,
                WinNT.OPEN_EXISTING, WinNT.FILE_FLAG_BACKUP_SEMANTICS, null);
        if (Pointer.nativeValue(handle) == INVALID_HANDLE) {
            throw error(dir, Native.getLastError());
        }
        try {
            Memory memory = BUFFERS.get();
            ByteBuffer buffer = memory.getByteBuffer(0, BUFFER).order(ByteOrder.LITTLE_ENDIAN);
            // A half empty buffer does not mean the end, only ERROR_NO_MORE_FILES does.
            while (GetFileInformationByHandleEx(handle, FULL_DIRECTORY_INFO, memory, BUFFER)) {
                parse(buffer, visitor);
            }
            int code = Native.getLastError();
            if (code != WinError.ERROR_NO_MORE_FILES) {
                throw error(dir, code);
            }
        } finally {
            CloseHandle(handle);
        }
    }

    private static void parse(ByteBuffer buffer, Visitor visitor) {
        int at = 0;
        while (true) {
            int next = buffer.getInt(at);
            int attributes = buffer.getInt(at + ATTRIBUTES);
            boolean reparse = (attributes & WinNT.FILE_ATTRIBUTE_REPARSE_POINT) != 0;
            // OneDrive placeholders are reparse points too, so only the tag tells a link.
            int tag = reparse ? buffer.getInt(at + REPARSE_TAG) : 0;
            if (tag != TAG_SYMLINK && tag != TAG_MOUNT_POINT) {
                char[] chars = new char[buffer.getInt(at + NAME_LENGTH) / 2];
                for (int i = 0; i < chars.length; i++) {
                    chars[i] = buffer.getChar(at + NAME + 2 * i);
                }
                String name = new String(chars);
                if (!name.equals(".") && !name.equals("..")) {
                    visitor.entry(name, (attributes & WinNT.FILE_ATTRIBUTE_DIRECTORY) != 0,
                            buffer.getLong(at + END_OF_FILE),
                            buffer.getLong(at + LAST_WRITE) / 10_000 - EPOCH_DIFFERENCE_MS);
                }
            }
            if (next == 0) {
                return;
            }
            at += next;
        }
    }

    // The prefix lifts the 260 character limit.
    private static String extended(String dir) {
        if (dir.startsWith("\\\\?\\")) {
            return dir;
        }
        return dir.startsWith("\\\\") ? "\\\\?\\UNC\\" + dir.substring(2) : "\\\\?\\" + dir;
    }

    private static IOException error(String dir, int code) {
        return code == WinError.ERROR_ACCESS_DENIED
                ? new AccessDeniedException(dir)
                : new FileSystemException(dir, null, "Windows error " + code);
    }
}
