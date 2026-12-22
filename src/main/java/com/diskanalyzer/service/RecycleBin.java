package com.diskanalyzer.service;

import com.sun.jna.Native;
import com.sun.jna.Structure;
import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.Shell32;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinReg;
import com.sun.jna.win32.StdCallLibrary;
import com.sun.jna.win32.W32APIOptions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

public final class RecycleBin {

    private static final Logger log = LoggerFactory.getLogger(RecycleBin.class);
    private static final String VOLUMES =
            "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\BitBucket\\Volume\\";
    private static final int NO_CONFIRMATION_UI_SOUND = 0x1 | 0x2 | 0x4;

    private RecycleBin() {
    }

    /**
     * Largest total the bin of this drive can hold, 0 if the drive has no bin.
     * Windows silently erases anything bigger instead of moving it to the bin.
     */
    public static long capacity(Path path) {
        String root = path.getRoot().toString();
        if (Kernel32.INSTANCE.GetDriveType(root) != WinBase.DRIVE_FIXED) {
            return 0;
        }
        char[] volume = new char[64];
        if (Kernel32.INSTANCE.GetVolumeNameForVolumeMountPoint(root, volume, volume.length)) {
            String name = Native.toString(volume);
            String key = VOLUMES + name.substring(name.indexOf('{'), name.indexOf('}') + 1);
            try {
                if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, key, "NukeOnDelete")
                        && Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, key, "NukeOnDelete") != 0) {
                    return 0;
                }
                if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, key, "MaxCapacity")) {
                    int mb = Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, key, "MaxCapacity");
                    return Integer.toUnsignedLong(mb) * 1024 * 1024;
                }
            } catch (Win32Exception e) {
                log.debug("Cannot read bin settings of {}: {}", root, e.getMessage());
            }
        }
        // The default limit is a little over 5% of the drive.
        return new File(root).getTotalSpace() / 20;
    }

    public static void move(Path path) throws IOException {
        if (!Desktop.getDesktop().moveToTrash(path.toFile())) {
            throw new IOException("не вдалося перемістити в кошик");
        }
    }

    public static long size() {
        Info info = new Info();
        info.cbSize = info.size();
        int hr = ShellQuery.INSTANCE.SHQueryRecycleBin(null, info);
        if (hr != 0) {
            log.debug("SHQueryRecycleBin failed: {}", Integer.toHexString(hr));
            return 0;
        }
        return info.i64Size;
    }

    public static long empty() {
        long before = size();
        // Returns E_UNEXPECTED when the bin is already empty.
        int hr = Shell32.INSTANCE.SHEmptyRecycleBin(null, null, NO_CONFIRMATION_UI_SOUND);
        log.info("Emptied Recycle Bin, result {}", Integer.toHexString(hr));
        return Math.max(0, before - size());
    }

    private interface ShellQuery extends StdCallLibrary {
        ShellQuery INSTANCE = Native.load("shell32", ShellQuery.class, W32APIOptions.UNICODE_OPTIONS);

        int SHQueryRecycleBin(String rootPath, Info info);
    }

    @Structure.FieldOrder({"cbSize", "i64Size", "i64NumItems"})
    public static class Info extends Structure {
        public int cbSize;
        public long i64Size;
        public long i64NumItems;
    }
}
