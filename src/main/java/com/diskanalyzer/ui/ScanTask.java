package com.diskanalyzer.ui;

import com.diskanalyzer.model.ScanResult;
import com.diskanalyzer.service.ScanCache;
import com.diskanalyzer.service.Scanner;
import com.diskanalyzer.util.Format;
import javafx.concurrent.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

class ScanTask extends Task<ScanResult> {

    private static final Logger log = LoggerFactory.getLogger(ScanTask.class);

    private final Scanner scanner;
    private final ScanCache cache;
    private final Path root;

    /** Without a cache the scan is always a full one. */
    ScanTask(Scanner scanner, ScanCache cache, Path root) {
        this.scanner = scanner;
        this.cache = cache;
        this.root = root;
    }

    @Override
    protected ScanResult call() throws Exception {
        updateMessage("Сканування " + root + "...");
        Scanner.ProgressListener progress = (files, bytes, current) ->
                updateMessage(Format.files(files) + ", " + Format.size(bytes) + "  " + current);
        Optional<ScanResult> earlier = earlierScan();
        return earlier.isPresent()
                ? scanner.rescan(earlier.get(), this::isCancelled, progress)
                : scanner.scan(root, this::isCancelled, progress);
    }

    private Optional<ScanResult> earlierScan() {
        if (cache == null) {
            return Optional.empty();
        }
        try {
            return cache.load(root).filter(r -> r.mark() != null);
        } catch (IOException e) {
            log.warn("Cannot read the earlier scan of {}", root, e);
            return Optional.empty();
        }
    }
}
