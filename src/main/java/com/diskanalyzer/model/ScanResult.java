package com.diskanalyzer.model;

import java.time.Duration;
import java.time.Instant;

/** {@code mark} is the journal position before the scan, null if the drive has no journal. */
public record ScanResult(FileNode root, long files, long dirs, int skipped,
                         Instant startedAt, Duration time, boolean cancelled, JournalMark mark) {
}
