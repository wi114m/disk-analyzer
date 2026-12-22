# Builds the Windows installer into target\dist.
# Needs JDK 21+ with jpackage and WiX Toolset 3 on PATH.
param(
    [string]$Mvn = "mvn"
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

& $Mvn -B -q package
if ($LASTEXITCODE -ne 0) { throw "Maven build failed" }

[xml]$pom = Get-Content pom.xml
$version = $pom.project.version
Remove-Item target\libs\disk-analyzer-*.jar -ErrorAction SilentlyContinue
Copy-Item "target\disk-analyzer-$version.jar" target\libs -Force
Remove-Item target\dist -Recurse -Force -ErrorAction SilentlyContinue

# Modules from `jdeps --print-module-deps`, plus localedata for Ukrainian formats.
$modules = "java.base,java.desktop,java.logging,java.management,java.naming,java.prefs,jdk.jfr,jdk.unsupported,jdk.localedata"

jpackage `
    --type exe `
    --name "Disk Analyzer" `
    --app-version $version `
    --description "Disk space analyzer" `
    --vendor "Disk Analyzer" `
    --icon packaging\app.ico `
    --input target\libs `
    --main-jar "disk-analyzer-$version.jar" `
    --main-class com.diskanalyzer.Launcher `
    --add-modules $modules `
    --jlink-options "--strip-native-commands --strip-debug --no-header-files --no-man-pages --include-locales=en,uk" `
    --java-options "--enable-native-access=ALL-UNNAMED" `
    --win-per-user-install `
    --win-dir-chooser `
    --win-menu `
    --win-shortcut `
    --win-upgrade-uuid 6f0c7f8e-2d5b-4b8e-9a43-3c1f0e7d9a21 `
    --dest target\dist
if ($LASTEXITCODE -ne 0) { throw "jpackage failed" }

Copy-Item packaging\install.ps1 target\dist
Get-ChildItem target\dist
