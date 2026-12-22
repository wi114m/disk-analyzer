package com.diskanalyzer.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SteamAppsTest {

    @TempDir
    Path library;

    @Test
    void workshopFolderIsNamedAfterItsGame() throws IOException {
        Path content = Files.createDirectories(library.resolve("steamapps/workshop/content"));
        Files.writeString(library.resolve("steamapps/appmanifest_730.acf"),
                "\"AppState\"\n{\n\t\"appid\"\t\t\"730\"\n\t\"name\"\t\t\"Counter-Strike 2\"\n}");

        assertTrue(SteamApps.isWorkshopFolder(content.resolve("730")));
        assertEquals("Counter-Strike 2", SteamApps.nameOf(content.resolve("730")));
        assertEquals("999", SteamApps.nameOf(content.resolve("999")));
        assertFalse(SteamApps.isWorkshopFolder(library.resolve("steamapps/common/Game")));
    }
}
