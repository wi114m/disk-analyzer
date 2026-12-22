package com.diskanalyzer.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ProtectedPaths {

    private static final Logger log = LoggerFactory.getLogger(ProtectedPaths.class);
    private static final Pattern ENV_VAR = Pattern.compile("%([^%]+)%");
    private static final String DEFAULTS = "/protected-paths.txt";

    // Normalized: lower case, no trailing separator.
    private final List<String> exact = new ArrayList<>();
    private final List<String> subtrees = new ArrayList<>();

    public static ProtectedPaths load(Path file) throws IOException {
        if (!Files.exists(file)) {
            Files.createDirectories(file.getParent());
            try (InputStream in = ProtectedPaths.class.getResourceAsStream(DEFAULTS)) {
                Files.copy(in, file);
            }
        }
        return parse(Files.readAllLines(file, StandardCharsets.UTF_8), System::getenv);
    }

    public static ProtectedPaths defaults() throws IOException {
        try (InputStream in = ProtectedPaths.class.getResourceAsStream(DEFAULTS)) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return parse(text.lines().toList(), System::getenv);
        }
    }

    static ProtectedPaths parse(List<String> lines, UnaryOperator<String> env) {
        ProtectedPaths result = new ProtectedPaths();
        for (String raw : lines) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String expanded = expand(line, env);
            if (expanded == null) {
                log.debug("Skipping protected path with unknown variable: {}", line);
                continue;
            }
            if (expanded.endsWith("\\*")) {
                result.subtrees.add(normalize(expanded.substring(0, expanded.length() - 2)));
            } else {
                result.exact.add(normalize(expanded));
            }
        }
        return result;
    }

    public Optional<String> check(Path path) {
        Path abs = path.toAbsolutePath().normalize();
        if (abs.getParent() == null) {
            return Optional.of("корінь диска");
        }
        String key = normalize(abs.toString());
        for (String s : subtrees) {
            if (key.equals(s) || key.startsWith(s + "\\")) {
                return Optional.of("системна папка");
            }
        }
        for (String e : exact) {
            if (key.equals(e)) {
                return Optional.of("захищена папка");
            }
        }
        for (String p : allPaths()) {
            if (p.startsWith(key + "\\")) {
                return Optional.of("містить захищену папку");
            }
        }
        return Optional.empty();
    }

    private List<String> allPaths() {
        List<String> all = new ArrayList<>(exact);
        all.addAll(subtrees);
        return all;
    }

    private static String expand(String line, UnaryOperator<String> env) {
        Matcher m = ENV_VAR.matcher(line);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String value = env.apply(m.group(1));
            if (value == null || value.isBlank()) {
                return null;
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String normalize(String path) {
        String p = Path.of(path).toAbsolutePath().normalize().toString();
        if (p.endsWith("\\") && p.length() > 3) {
            p = p.substring(0, p.length() - 1);
        }
        return p.toLowerCase(Locale.ROOT);
    }
}
