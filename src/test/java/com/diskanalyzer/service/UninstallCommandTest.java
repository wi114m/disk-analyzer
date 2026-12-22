package com.diskanalyzer.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class UninstallCommandTest {

    @Test
    void quotedPathWithArguments() {
        assertEquals(List.of("C:\\Program Files\\App\\uninst.exe", "/S", "_?=C:\\Program Files\\App"),
                UninstallCommand.parse("\"C:\\Program Files\\App\\uninst.exe\" /S \"_?=C:\\Program Files\\App\""));
    }

    @Test
    void msiexec() {
        assertEquals(List.of("MsiExec.exe", "/X{12345678-ABCD-1234-ABCD-1234567890AB}"),
                UninstallCommand.parse("MsiExec.exe /X{12345678-ABCD-1234-ABCD-1234567890AB}"));
    }

    @Test
    void msiInstallCommandBecomesUninstall() {
        assertEquals(List.of("MsiExec.exe", "/X{12345678-ABCD-1234-ABCD-1234567890AB}"),
                UninstallCommand.parse("MsiExec.exe /I{12345678-ABCD-1234-ABCD-1234567890AB}"));
        assertEquals(List.of("C:\\App\\setup.exe", "/I{1}"), UninstallCommand.parse("C:\\App\\setup.exe /I{1}"));
    }

    @Test
    void barePathWithSpaces() {
        assertEquals(List.of("C:\\Program Files (x86)\\Some Tool\\unins000.exe"),
                UninstallCommand.parse("C:\\Program Files (x86)\\Some Tool\\unins000.exe"));
        assertEquals(List.of("C:\\Program Files\\Some Tool\\uninstall.EXE", "--force", "--quiet"),
                UninstallCommand.parse("C:\\Program Files\\Some Tool\\uninstall.EXE --force  --quiet"));
    }

    @Test
    void commandWithoutExeExtension() {
        assertEquals(List.of("rundll32", "shell32.dll,Control_RunDLL"),
                UninstallCommand.parse("rundll32 shell32.dll,Control_RunDLL"));
    }

    @Test
    void emptyCommandIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> UninstallCommand.parse("  "));
    }
}
