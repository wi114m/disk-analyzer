# Disk Analyzer

Desktop app for Windows that shows what takes up space on your drives.
Java 21, JavaFX, Maven. The interface is in Ukrainian.

![Overview](docs/overview.png)

![Folder tree](docs/tree.png)

![Map, dark theme](docs/map.png)

## Install

Windows 10/11, 64-bit. Download the .exe from [Releases](https://github.com/wi114m/disk-analyzer/releases/latest)
and run it, or paste this into PowerShell:

```powershell
irm https://github.com/wi114m/disk-analyzer/releases/latest/download/install.ps1 -OutFile "$env:TEMP\disk-analyzer.ps1"; powershell -ExecutionPolicy Bypass -File "$env:TEMP\disk-analyzer.ps1"
```

The same command updates an installed version. Add `-Dir <folder>` to pick another folder or `-Uninstall` to remove
the app. No admin rights are needed. The installer is not signed, so Windows may warn about an unknown publisher.

## Build

Requires JDK 21+ and Maven 3.9+.

```
mvn package
```

## Run

```
mvn javafx:run
```

Scan results are cached in `%APPDATA%\DiskAnalyzer`, one file per drive; logs go to `%APPDATA%\DiskAnalyzer\logs`.

The first scan of a drive walks all folders. Later scans read the NTFS change journal and list only the folders
that changed since then. If the journal no longer reaches that far back, the drive is scanned in full again;
right click a drive to ask for that yourself.

Without admin rights some system folders are skipped; the status bar shows how many.
With admin rights whole NTFS drives are read straight from the master file table, which takes
seconds instead of a folder-by-folder walk. The "Пришвидшити сканування" button restarts the app elevated.

## Overview and hints

"Огляд" shows how much can be cleaned right away and which big known folders are worth a look.
Explanations come from `src/main/resources/folder-hints.txt`; add a line there to describe
another folder. The same hints are shown in the tree, on the map and before deleting.

## Deleting

Right click a row in the tree, or press `Delete` (to Recycle Bin) / `Shift+Delete` (permanently).
Paths listed in `%APPDATA%\DiskAnalyzer\protected-paths.txt` can't be deleted. The file is created
from the built-in list on first run and can be edited; restart the app after changing it.
Items that do not fit in the Recycle Bin are left alone, because Windows would erase them for good.

## Programs

The "Програми" tab lists programs from the HKLM/HKCU Uninstall registry keys (including
32-bit ones). When a program does not report its size, the size of its install folder
from the last scan is shown in italics. "Видалити" runs the program's own uninstaller.

## Cleanup and duplicates

"Очищення" removes the contents of temp folders, browser and shader caches, Gradle/Maven/npm caches
and empties the Recycle Bin. Downloads go to the Recycle Bin, everything else is deleted
permanently. Files in use are skipped.

"Дублікати" looks for files of 1 MB and more with the same content among the scanned
files: same size, then SHA-256 of the first and last 64 KB, then SHA-256 of the whole file.
Hard links to one file are not counted as copies.

## Windows installer

Needs JDK 21+ (with jpackage) and WiX Toolset 3 on PATH:

    powershell -File packaging\build-exe.ps1

The installer goes to `target\dist`. It installs for the current user, so no admin
rights are needed, and adds Start menu and desktop shortcuts. `install.ps1` next to it installs that build
instead of downloading the released one.

Pushing a tag like `v1.1.4` builds the installer on GitHub and publishes it as a release.

To redraw the icon, run `python packaging/make_icon.py` (needs Pillow).
