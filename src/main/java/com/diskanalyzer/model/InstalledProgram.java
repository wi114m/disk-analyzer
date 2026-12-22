package com.diskanalyzer.model;

import java.time.LocalDate;

public record InstalledProgram(String name, String publisher, String version, long size,
                               LocalDate installDate, String installLocation,
                               String uninstallString) {
}
