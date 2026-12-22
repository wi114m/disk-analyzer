package com.diskanalyzer.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** UninstallString may be a quoted path, a bare path with spaces or a MsiExec call. */
public final class UninstallCommand {

    private UninstallCommand() {
    }

    public static List<String> parse(String command) {
        String s = command.strip();
        if (s.isEmpty()) {
            throw new IllegalArgumentException("Empty uninstall command");
        }
        String exe;
        String rest;
        if (s.startsWith("\"")) {
            int end = s.indexOf('"', 1);
            if (end < 0) {
                exe = s.substring(1);
                rest = "";
            } else {
                exe = s.substring(1, end);
                rest = s.substring(end + 1);
            }
        } else {
            // A bare path may contain spaces, so cut right after ".exe" when there is one.
            int dotExe = s.toLowerCase(Locale.ROOT).indexOf(".exe");
            int split = dotExe >= 0 ? dotExe + 4 : s.indexOf(' ');
            if (split < 0 || split >= s.length()) {
                exe = s;
                rest = "";
            } else {
                exe = s.substring(0, split);
                rest = s.substring(split);
            }
        }
        List<String> result = new ArrayList<>();
        result.add(exe.strip());
        result.addAll(splitArgs(rest));
        // Many MSI entries say /I, which opens the repair window instead of uninstalling.
        if (exe.strip().toLowerCase(Locale.ROOT).matches("(.*\\\\)?msiexec(\\.exe)?")) {
            result.replaceAll(a -> a.matches("(?i)/i\\{.*") ? "/X" + a.substring(2) : a);
        }
        return result;
    }

    static List<String> splitArgs(String args) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        boolean inToken = false;
        for (char c : args.toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
                inToken = true;
            } else if (c == ' ' && !quoted) {
                if (inToken) {
                    result.add(current.toString());
                    current.setLength(0);
                    inToken = false;
                }
            } else {
                current.append(c);
                inToken = true;
            }
        }
        if (inToken) {
            result.add(current.toString());
        }
        return result;
    }
}
