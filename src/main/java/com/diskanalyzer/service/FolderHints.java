package com.diskanalyzer.service;

import com.diskanalyzer.model.FileNode;
import com.diskanalyzer.model.FolderHint;
import com.diskanalyzer.model.FolderHint.Verdict;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class FolderHints {

    private static final Logger log = LoggerFactory.getLogger(FolderHints.class);
    private static final Pattern ENV_VAR = Pattern.compile("%([^%]+)%");

    public record Group(FolderHint hint, List<FileNode> nodes) {
        public long size() {
            return nodes.stream().mapToLong(FileNode::getSize).sum();
        }
    }

    private record Rule(int order, Pattern path, FolderHint hint) {
    }

    // Rules are looked up by the last name in the pattern, or by the parent's name when
    // the last one is a wildcard, so most nodes are dismissed without building a path.
    private final Map<String, List<Rule>> byName = new HashMap<>();
    private final Map<String, List<Rule>> byParent = new HashMap<>();

    public static FolderHints load() {
        try (InputStream in = FolderHints.class.getResourceAsStream("/folder-hints.txt")) {
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return parse(text.lines().toList(), System::getenv);
        } catch (IOException e) {
            log.warn("Cannot read folder hints", e);
            return new FolderHints();
        }
    }

    static FolderHints parse(List<String> lines, UnaryOperator<String> env) {
        FolderHints hints = new FolderHints();
        int order = 0;
        for (String raw : lines) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\s*\\|\\s*", 4);
            if (parts.length != 4) {
                throw new IllegalArgumentException("Bad hint: " + line);
            }
            Verdict verdict = Verdict.valueOf(parts[1].toUpperCase(Locale.ROOT));
            String path = expand(parts[0], env);
            if (path != null) {
                hints.add(path.toLowerCase(Locale.ROOT), order++, new FolderHint(verdict, parts[2], parts[3]));
            }
        }
        return hints;
    }

    private void add(String path, int order, FolderHint hint) {
        String[] names = path.split("\\\\");
        String last = names[names.length - 1];
        Rule rule = new Rule(order, toRegex(path), hint);
        if (last.contains("*")) {
            byParent.computeIfAbsent(names[names.length - 2], k -> new ArrayList<>()).add(rule);
        } else {
            byName.computeIfAbsent(last, k -> new ArrayList<>()).add(rule);
        }
    }

    private static Pattern toRegex(String path) {
        StringBuilder regex = new StringBuilder();
        String rest = path;
        if (path.startsWith("**\\")) {
            regex.append(".*\\\\");
            rest = path.substring(3);
        }
        for (char c : rest.toCharArray()) {
            regex.append(c == '*' ? "[^\\\\]*" : Pattern.quote(String.valueOf(c)));
        }
        return Pattern.compile(regex.toString());
    }

    // Null when a variable is not set: the rule is useless then.
    private static String expand(String path, UnaryOperator<String> env) {
        Matcher m = ENV_VAR.matcher(path);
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

    public Optional<FolderHint> find(FileNode node) {
        if (node.isAggregate()) {
            return Optional.empty();
        }
        List<Rule> named = byName.getOrDefault(lastName(node), List.of());
        List<Rule> inParent = byParent.getOrDefault(parentName(node), List.of());
        if (named.isEmpty() && inParent.isEmpty()) {
            return Optional.empty();
        }
        String path = node.getPath().toString().toLowerCase(Locale.ROOT);
        Rule best = null;
        for (List<Rule> rules : List.of(named, inParent)) {
            for (Rule rule : rules) {
                if ((best == null || rule.order < best.order) && rule.path.matcher(path).matches()) {
                    best = rule;
                }
            }
        }
        return Optional.ofNullable(best).map(Rule::hint);
    }

    /** Falls back to the closest folder above whose hint covers its contents. */
    public Optional<FolderHint> explain(FileNode node) {
        Optional<FolderHint> own = find(node);
        if (own.isPresent()) {
            return own;
        }
        for (FileNode n = node.getParent(); n != null; n = n.getParent()) {
            Optional<FolderHint> hint = find(n);
            if (hint.isPresent()) {
                return hint.filter(h -> h.verdict() != Verdict.INFO);
            }
        }
        return Optional.empty();
    }

    /** The node's own hint and, if it is only general, the hints of known folders inside. */
    public List<FolderHint> warnings(FileNode node) {
        List<FolderHint> result = new ArrayList<>();
        explain(node).ifPresent(result::add);
        if (result.isEmpty() || isGeneral(result.getFirst())) {
            groups(node).forEach(g -> result.add(g.hint));
        }
        return result;
    }

    public List<Group> suggestions(FileNode root, long minSize, Collection<Path> except) {
        return groups(root).stream()
                .filter(g -> g.hint.verdict() != Verdict.KEEP)
                .map(g -> new Group(g.hint, g.nodes.stream().filter(n -> !overlaps(n, except)).toList()))
                .filter(g -> !g.nodes.isEmpty() && g.size() >= minSize)
                .toList();
    }

    private static boolean overlaps(FileNode node, Collection<Path> paths) {
        Path path = node.getPath();
        return paths.stream().anyMatch(p -> path.startsWith(p) || p.startsWith(path));
    }

    // Does not look inside a folder that already has a verdict, so nothing is counted twice.
    private List<Group> groups(FileNode root) {
        Map<FolderHint, List<FileNode>> found = new LinkedHashMap<>();
        Deque<FileNode> queue = new ArrayDeque<>(List.of(root));
        while (!queue.isEmpty()) {
            FileNode node = queue.pop();
            FolderHint hint = find(node).orElse(null);
            if (hint == null || isGeneral(hint)) {
                queue.addAll(node.getChildren());
            } else {
                found.computeIfAbsent(hint, k -> new ArrayList<>()).add(node);
            }
        }
        List<Group> groups = new ArrayList<>();
        found.forEach((hint, nodes) -> {
            nodes.sort(Comparator.comparingLong(FileNode::getSize).reversed());
            groups.add(new Group(hint, nodes));
        });
        groups.sort(Comparator.comparingLong(Group::size).reversed());
        return groups;
    }

    private static boolean isGeneral(FolderHint hint) {
        return hint.verdict() == Verdict.INFO || hint.verdict() == Verdict.PROGRAM;
    }

    // The scan root keeps its full path as a name.
    private static String lastName(FileNode node) {
        if (!node.isRoot()) {
            return node.getName().toLowerCase(Locale.ROOT);
        }
        Path name = Path.of(node.getName()).getFileName();
        return name == null ? "" : name.toString().toLowerCase(Locale.ROOT);
    }

    private static String parentName(FileNode node) {
        if (!node.isRoot()) {
            return lastName(node.getParent());
        }
        Path parent = Path.of(node.getName()).getParent();
        return parent == null || parent.getFileName() == null
                ? "" : parent.getFileName().toString().toLowerCase(Locale.ROOT);
    }
}
