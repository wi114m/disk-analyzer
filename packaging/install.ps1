# Installs or removes Disk Analyzer without the setup wizard.
#   .\install.ps1                 install or update
#   .\install.ps1 -Dir D:\Apps\DA install to another folder
#   .\install.ps1 -Uninstall      remove
param(
    [string]$Dir,
    [switch]$Uninstall
)
$ErrorActionPreference = "Stop"
$name = "Disk Analyzer"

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

$setup = Get-ChildItem $PSScriptRoot, "$PSScriptRoot\..\target\dist" -Filter "$name-*.exe" -ErrorAction SilentlyContinue |
    Sort-Object { [version]($_.BaseName -replace '^.*-') } | Select-Object -Last 1
if (-not $setup) {
    Write-Host "Поруч немає файлу $name-<версія>.exe. Зберіть його: packaging\build-exe.ps1"
    exit 1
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
Write-Host "Встановлення $($setup.BaseName)..."
Invoke-Setup $setup.FullName $arguments
$installed = Get-Installed
if (-not $installed) {
    Write-Host "Інсталятор завершився, але програму не знайдено серед встановлених"
    exit 1
}
Write-Host "$name $($installed.DisplayVersion) встановлено, запуск через меню Пуск"
