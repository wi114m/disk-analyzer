package com.diskanalyzer.model;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public enum FileCategory {

    VIDEO("Відео", "mp4 mkv avi mov wmv flv webm m4v mpg mpeg ts m2ts 3gp vob usm bik bk2"),
    AUDIO("Аудіо", "mp3 flac wav aac ogg m4a wma opus aiff ape"),
    IMAGES("Зображення", "jpg jpeg png gif bmp tif tiff webp heic raw cr2 nef arw dng psd svg ico dds tga exr"),
    ARCHIVES("Архіви", "zip rar 7z tar gz tgz bz2 xz zst lz4 cab"),
    DISK_IMAGES("Образи дисків", "iso img vhd vhdx vmdk vdi qcow2 wim esd dmg bin nrg"),
    INSTALLERS("Інсталятори", "exe msi msix msixbundle appx appxbundle msp apk xapk"),
    DOCUMENTS("Документи", "pdf doc docx xls xlsx ppt pptx odt ods odp rtf txt csv epub djvu md"),
    CODE("Бібліотеки та збірки", "dll jar class so lib obj pdb pyc o a war aar dex"),
    DATABASES("Бази даних", "db sqlite sqlite3 mdf ldf ndf bak accdb mdb"),
    GAME_DATA("Ігрові ресурси", "pak vpk bsa ba2 big upk uasset ucas utoc forge rpf blk pck pbo package assets bundle unity3d resource wad"),
    OTHER("Інше", ""),
    SMALL("Дрібні файли", "");

    private static final Map<String, FileCategory> BY_EXTENSION = new HashMap<>();

    static {
        for (FileCategory c : values()) {
            for (String ext : c.extensions.split(" ")) {
                if (!ext.isEmpty()) {
                    BY_EXTENSION.put(ext, c);
                }
            }
        }
    }

    private final String title;
    private final String extensions;

    FileCategory(String title, String extensions) {
        this.title = title;
        this.extensions = extensions;
    }

    public String title() {
        return title;
    }

    public static FileCategory ofExtension(String ext) {
        return BY_EXTENSION.getOrDefault(ext, OTHER);
    }

    public static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 && dot < fileName.length() - 1
                ? fileName.substring(dot + 1).toLowerCase(Locale.ROOT)
                : "";
    }
}
