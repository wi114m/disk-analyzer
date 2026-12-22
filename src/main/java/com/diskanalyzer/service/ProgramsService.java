package com.diskanalyzer.service;

import com.diskanalyzer.model.InstalledProgram;
import com.diskanalyzer.util.WinUtil;
import com.sun.jna.platform.win32.Advapi32Util;
import com.sun.jna.platform.win32.Win32Exception;
import com.sun.jna.platform.win32.WinReg;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public class ProgramsService {

    private static final Logger log = LoggerFactory.getLogger(ProgramsService.class);

    private static final String UNINSTALL = "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall";
    private static final String UNINSTALL_32 = "Software\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall";
    private static final Set<String> SKIPPED_RELEASE_TYPES = Set.of("update", "hotfix", "security update");
    private static final DateTimeFormatter INSTALL_DATE = DateTimeFormatter.BASIC_ISO_DATE;
    private static final int ERROR_ELEVATION_REQUIRED = 740;

    public List<InstalledProgram> list() {
        List<InstalledProgram> all = new ArrayList<>();
        read(WinReg.HKEY_LOCAL_MACHINE, UNINSTALL, all);
        read(WinReg.HKEY_LOCAL_MACHINE, UNINSTALL_32, all);
        read(WinReg.HKEY_CURRENT_USER, UNINSTALL, all);
        read(WinReg.HKEY_CURRENT_USER, UNINSTALL_32, all);
        List<InstalledProgram> result = dedupe(all);
        log.info("Found {} installed programs", result.size());
        return result;
    }

    /** Empty if the uninstaller was started through UAC: there is no process to wait for. */
    public Optional<Process> uninstall(InstalledProgram program) throws IOException {
        List<String> command = UninstallCommand.parse(program.uninstallString());
        log.info("Uninstalling {}: {}", program.name(), command);
        try {
            return Optional.of(new ProcessBuilder(command).start());
        } catch (IOException e) {
            if (!String.valueOf(e.getMessage()).contains("error=" + ERROR_ELEVATION_REQUIRED)) {
                throw e;
            }
            runElevated(command);
            return Optional.empty();
        }
    }

    private static void runElevated(List<String> command) throws IOException {
        WinUtil.runElevated(command.getFirst(), command.subList(1, command.size()));
    }

    private void read(WinReg.HKEY root, String path, List<InstalledProgram> out) {
        if (!Advapi32Util.registryKeyExists(root, path)) {
            return;
        }
        for (String sub : Advapi32Util.registryGetKeys(root, path)) {
            try {
                parse(Advapi32Util.registryGetValues(root, path + "\\" + sub)).ifPresent(out::add);
            } catch (Win32Exception e) {
                log.debug("Cannot read {}\\{}: {}", path, sub, e.getMessage());
            }
        }
    }

    static Optional<InstalledProgram> parse(Map<String, Object> values) {
        String name = string(values, "DisplayName");
        String uninstall = string(values, "UninstallString");
        if (name.isEmpty() || uninstall.isEmpty()
                || number(values, "SystemComponent") == 1
                || !string(values, "ParentKeyName").isEmpty()
                || SKIPPED_RELEASE_TYPES.contains(string(values, "ReleaseType").toLowerCase(Locale.ROOT))) {
            return Optional.empty();
        }
        long sizeKb = number(values, "EstimatedSize");
        return Optional.of(new InstalledProgram(
                name,
                string(values, "Publisher"),
                string(values, "DisplayVersion"),
                sizeKb * 1024,
                date(string(values, "InstallDate")),
                stripQuotes(WinUtil.expandEnv(string(values, "InstallLocation"))),
                WinUtil.expandEnv(uninstall)));
    }

    // The same program often shows up under both the 64- and 32-bit keys.
    static List<InstalledProgram> dedupe(Collection<InstalledProgram> programs) {
        Map<String, InstalledProgram> unique = new LinkedHashMap<>();
        for (InstalledProgram p : programs) {
            String key = (p.name() + "|" + p.version()).toLowerCase(Locale.ROOT);
            unique.merge(key, p, (a, b) -> b.size() > a.size() ? b : a);
        }
        return new ArrayList<>(unique.values());
    }

    private static String string(Map<String, Object> values, String key) {
        return values.get(key) instanceof String s ? s.strip() : "";
    }

    private static long number(Map<String, Object> values, String key) {
        // DWORDs come back as signed ints.
        return values.get(key) instanceof Integer i ? Integer.toUnsignedLong(i) : 0;
    }

    private static LocalDate date(String value) {
        if (value.length() != 8) {
            return null;
        }
        try {
            return LocalDate.parse(value, INSTALL_DATE);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String stripQuotes(String value) {
        String s = value.strip();
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1);
        }
        return s;
    }
}
