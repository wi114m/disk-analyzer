package com.diskanalyzer.service;

import com.diskanalyzer.model.InstalledProgram;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgramsServiceTest {

    private static Map<String, Object> entry(String name) {
        Map<String, Object> values = new HashMap<>();
        values.put("DisplayName", name);
        values.put("UninstallString", "\"C:\\Apps\\" + name + "\\uninstall.exe\"");
        return values;
    }

    @Test
    void readsAllFields() {
        Map<String, Object> values = entry("Tool");
        values.put("Publisher", "Acme ");
        values.put("DisplayVersion", "1.2.3");
        values.put("EstimatedSize", 2048);
        values.put("InstallDate", "20240315");
        values.put("InstallLocation", "\"C:\\Apps\\Tool\"");

        InstalledProgram p = ProgramsService.parse(values).orElseThrow();

        assertEquals("Tool", p.name());
        assertEquals("Acme", p.publisher());
        assertEquals("1.2.3", p.version());
        assertEquals(2048L * 1024, p.size());
        assertEquals(LocalDate.of(2024, 3, 15), p.installDate());
        assertEquals("C:\\Apps\\Tool", p.installLocation());
    }

    @Test
    void treatsSizeAsUnsigned() {
        Map<String, Object> values = entry("Huge");
        values.put("EstimatedSize", -1);

        assertEquals(0xFFFFFFFFL * 1024, ProgramsService.parse(values).orElseThrow().size());
    }

    @Test
    void ignoresBadDates() {
        Map<String, Object> values = entry("Tool");
        values.put("InstallDate", "15.03.2024");

        assertNull(ProgramsService.parse(values).orElseThrow().installDate());
    }

    @Test
    void skipsHiddenEntries() {
        assertFalse(ProgramsService.parse(Map.of("DisplayName", "No uninstaller")).isPresent());
        assertFalse(ProgramsService.parse(Map.of("UninstallString", "x.exe")).isPresent());

        Map<String, Object> system = entry("Driver");
        system.put("SystemComponent", 1);
        assertFalse(ProgramsService.parse(system).isPresent());

        Map<String, Object> update = entry("KB123");
        update.put("ReleaseType", "Security Update");
        assertFalse(ProgramsService.parse(update).isPresent());

        Map<String, Object> child = entry("Plugin");
        child.put("ParentKeyName", "Office");
        assertFalse(ProgramsService.parse(child).isPresent());
    }

    @Test
    void dedupeKeepsTheEntryWithSize() {
        InstalledProgram a = new InstalledProgram("App", "", "1.0", 0, null, "", "x");
        InstalledProgram b = new InstalledProgram("app", "", "1.0", 5000, null, "", "x");
        InstalledProgram c = new InstalledProgram("App", "", "2.0", 0, null, "", "x");

        List<InstalledProgram> result = ProgramsService.dedupe(List.of(a, b, c));

        assertEquals(2, result.size());
        assertEquals(5000, result.getFirst().size());
    }

    @Test
    void readsRealRegistry() {
        Assumptions.assumeTrue(System.getProperty("os.name").startsWith("Windows"));

        List<InstalledProgram> programs = new ProgramsService().list();

        assertFalse(programs.isEmpty());
        assertTrue(programs.stream().allMatch(p -> !p.name().isBlank() && !p.uninstallString().isBlank()));
    }
}
