package com.diskanalyzer.service;

import com.diskanalyzer.model.DriveInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.FileStore;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class DriveService {

    private static final Logger log = LoggerFactory.getLogger(DriveService.class);

    public List<DriveInfo> listDrives() {
        List<DriveInfo> drives = new ArrayList<>();
        for (Path root : FileSystems.getDefault().getRootDirectories()) {
            try {
                FileStore store = Files.getFileStore(root);
                drives.add(new DriveInfo(root, store.name(), store.type(),
                        store.getTotalSpace(), store.getUsableSpace()));
            } catch (IOException e) {
                log.debug("Skipping drive {}: {}", root, e.toString());
            }
        }
        return drives;
    }
}
