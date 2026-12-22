package com.diskanalyzer.util;

import com.sun.jna.Memory;
import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.Shell32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinNT;
import com.sun.jna.platform.win32.WinUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class WinUtil {

    private static final Logger log = LoggerFactory.getLogger(WinUtil.class);
    // ShellExecute returns a value above 32 on success.
    private static final int SHELL_EXECUTE_ERROR = 32;
    private static final int FILE_ID_INFO_CLASS = 18;
    private static final int FILE_ID_INFO_SIZE = 24;
    private static final Pattern ENV_VAR = Pattern.compile("%([^%]+)%");

    private WinUtil() {
    }

    public static boolean isAdmin() {
        try {
            return Advapi32Util.isCurrentProcessElevated();
        } catch (UnsatisfiedLinkError | NoClassDefFoundError | RuntimeException e) {
            log.warn("Cannot check admin rights: {}", e.toString());
            return false;
        }
    }

    /** Starts a program through the UAC prompt. Fails if the user declines it. */
    public static void runElevated(String program, List<String> args) throws IOException {
        String params = args.stream()
                .map(a -> a.contains(" ") ? "\"" + a + "\"" : a)
                .collect(Collectors.joining(" "));
        WinDef.INT_PTR result = Shell32.INSTANCE.ShellExecute(null, "runas", program, params,
                null, WinUser.SW_SHOWNORMAL);
        long code = result.longValue();
        if (code <= SHELL_EXECUTE_ERROR) {
            throw new IOException("ShellExecute failed with code " + code);
        }
    }

    public static void restartElevated() throws IOException {
        ProcessHandle.Info info = ProcessHandle.current().info();
        String command = info.command().orElseThrow(() -> new IOException("Unknown program path"));
        runElevated(command, List.of(info.arguments().orElse(new String[0])));
    }

    public static String expandEnv(String value) {
        Matcher m = ENV_VAR.matcher(value);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String env = System.getenv(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(env != null ? env : m.group()));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** The same for all hard links to one file. Empty if the file cannot be opened. */
    public static Optional<String> fileId(Path path) {
        WinNT.HANDLE handle = Kernel32.INSTANCE.CreateFile(path.toString(), 0,
                WinNT.FILE_SHARE_READ | WinNT.FILE_SHARE_WRITE | WinNT.FILE_SHARE_DELETE,
                null, WinNT.OPEN_EXISTING, WinNT.FILE_FLAG_BACKUP_SEMANTICS, null);
        if (WinBase.INVALID_HANDLE_VALUE.equals(handle)) {
            return Optional.empty();
        }
        try {
            // FILE_ID_INFO: 8-byte volume serial number followed by a 16-byte file id.
            Memory info = new Memory(FILE_ID_INFO_SIZE);
            if (!Kernel32.INSTANCE.GetFileInformationByHandleEx(handle, FILE_ID_INFO_CLASS, info,
                    new WinDef.DWORD(FILE_ID_INFO_SIZE))) {
                return Optional.empty();
            }
            return Optional.of(HexFormat.of().formatHex(info.getByteArray(0, FILE_ID_INFO_SIZE)));
        } finally {
            Kernel32.INSTANCE.CloseHandle(handle);
        }
    }

    public static void showInExplorer(Path path, boolean select) {
        // Explorer wants the quotes around the path only, ProcessBuilder would quote the whole argument.
        String quoted = "\"" + path + "\"";
        String args = select && Files.exists(path) ? "/select," + quoted : quoted;
        WinDef.INT_PTR result = Shell32.INSTANCE.ShellExecute(null, "open", "explorer.exe", args,
                null, WinUser.SW_SHOWNORMAL);
        if (result.longValue() <= SHELL_EXECUTE_ERROR) {
            log.warn("Cannot open Explorer for {}, code {}", path, result);
        }
    }
}
