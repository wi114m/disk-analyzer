package com.diskanalyzer.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SteamApps {

    private static final Pattern NAME = Pattern.compile("\"name\"\\s+\"([^\"]+)\"");
    private static final Path WORKSHOP = Path.of("steamapps", "workshop", "content");

    private SteamApps() {
    }

    public static boolean isWorkshopFolder(Path path) {
        return path.getParent() != null && path.getParent().endsWith(WORKSHOP);
    }

    /** Workshop folders are named by game id; the name comes from the manifest of the installed game. */
    public static String nameOf(Path workshopFolder) {
        String id = workshopFolder.getFileName().toString();
        Path steamapps = workshopFolder.getParent().getParent().getParent();
        try {
            Matcher m = NAME.matcher(Files.readString(steamapps.resolve("appmanifest_" + id + ".acf")));
            return m.find() ? m.group(1) : id;
        } catch (IOException e) {
            return id;
        }
    }
}
