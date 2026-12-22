# Installs or removes Disk Analyzer without the setup wizard.
#   .\install.ps1                 install or update
#   .\install.ps1 -Dir D:\Apps\DA install to another folder
#   .\install.ps1 -Uninstall      remove
# Without the setup .exe next to it, downloads the latest release from GitHub.
param(
    [string]$Dir,
    [switch]$Uninstall
)
$ErrorActionPreference = "Stop"
$name = "Disk Analyzer"
$repo = "wi114m/disk-analyzer"

function Get-Installed {
    Get-ItemProperty "HKCU:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*",
        "HKLM:\Software\Microsoft\Windows\CurrentVersion\Uninstall\*" -ErrorAction SilentlyContinue |
        Where-Object { $_.DisplayName -eq $name -and $_.PSChildName -like "{*}" } | Select-Object -First 1
}

function Invoke-Setup($file, $arguments) {
    $code = (Start-Process $file -ArgumentList $arguments -Wait -PassThru).ExitCode
    if ($code -notin 0, 3010) {
        Write-Host "Не вдалося, код помилки Windows Installer: $code"
        exit 1
    }
}

function Save-Latest($folder) {
    $ProgressPreference = "SilentlyContinue"
    [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor "Tls12"
    $asset = (Invoke-RestMethod "https://api.github.com/repos/$repo/releases/latest").assets |
        Where-Object { $_.name -like "*.exe" } | Select-Object -First 1
    if (-not $asset) { throw "в останньому релізі немає інсталятора" }
    $file = Join-Path $folder $asset.name
    Invoke-WebRequest $asset.browser_download_url -OutFile $file -UseBasicParsing
    if ($asset.digest -and $asset.digest -ne "sha256:$((Get-FileHash $file).Hash)") {
        throw "файл завантажився з помилкою"
    }
    Get-Item $file
}

if (Get-Process $name -ErrorAction SilentlyContinue) {
    Write-Host "Закрийте $name і запустіть команду ще раз"
    exit 1
}

if ($Uninstall) {
    $installed = Get-Installed
    if (-not $installed) {
        Write-Host "$name не встановлено"
        exit 0
    }
    Invoke-Setup "msiexec.exe" "/x $($installed.PSChildName) /qn /norestart"
    Write-Host "$name видалено"
    exit 0
}

$setup = Get-ChildItem $PSScriptRoot, "$PSScriptRoot\..\target\dist" -Filter "Disk?Analyzer-*.exe" -ErrorAction SilentlyContinue |
    Sort-Object { [version]($_.BaseName -replace '^.*-') } | Select-Object -Last 1
$download = $null
if (-not $setup) {
    $download = Join-Path $env:TEMP "disk-analyzer-$([guid]::NewGuid())"
    New-Item -ItemType Directory $download | Out-Null
}

$arguments = "/qn /norestart"
if ($Dir) {
    $Dir = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Dir)
} else {
    $Dir = (Get-Installed).InstallLocation
}
if ($Dir) {
    # Unescaped, the installer quotes the whole argument and msiexec rejects it.
    $arguments += " INSTALLDIR=\`"$($Dir.TrimEnd('\'))\`""
}
try {
    if ($download) {
        Write-Host "Завантаження з GitHub..."
        try {
            $setup = Save-Latest $download
        } catch {
            Write-Host "Не вдалося завантажити: $($_.Exception.Message)"
            exit 1
        }
    }
    Write-Host "Встановлення $($setup.BaseName)..."
    Invoke-Setup $setup.FullName $arguments
} finally {
    # Remove-Item in PowerShell 5.1 fails on short paths like C:\Users\USERNA~1.
    if ($download) { [IO.Directory]::Delete($download, $true) }
}
$installed = Get-Installed
if (-not $installed) {
    Write-Host "Інсталятор завершився, але програму не знайдено серед встановлених"
    exit 1
}
Write-Host "$name $($installed.DisplayVersion) встановлено, запуск через меню Пуск"
