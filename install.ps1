<#
.SYNOPSIS
    Latch Desktop installer / updater for Windows.

.DESCRIPTION
    Re-run anytime to install or update Latch Desktop:
      irm https://raw.githubusercontent.com/vinnovateit/latch/main/install.ps1 | iex

    Checks the latest stable GitHub release containing LatchSetup.msi,
    skips downloading when already up to date, verifies SHA-256 when
    SHA256SUMS is published, and runs Windows Installer (MajorUpgrade).
#>
param(
    [switch]$Force,
    [switch]$Silent
)

$ErrorActionPreference = "Stop"
$Repo = "vinnovateit/latch"
$AssetName = "LatchSetup.msi"

function Get-InstalledLatchVersion {
    $paths = @(
        "HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*",
        "HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*",
        "HKCU:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*"
    )
    foreach ($path in $paths) {
        $entry = Get-ItemProperty $path -ErrorAction SilentlyContinue |
            Where-Object { $_.DisplayName -eq "Latch" -and $_.Publisher -eq "VinnovateIT" } |
            Select-Object -First 1
        if ($entry -and $entry.DisplayVersion) {
            return $entry.DisplayVersion.Trim()
        }
    }
    return $null
}

Write-Host "==== Latch Desktop Installer / Updater ====" -ForegroundColor Cyan

$release = Invoke-RestMethod -Uri "https://api.github.com/repos/$Repo/releases/latest" -Headers @{ "User-Agent" = "LatchInstaller" }
if (-not $release -or $release.draft -or $release.prerelease) {
    throw "Could not resolve the latest stable Latch release."
}

$msiAsset = $release.assets | Where-Object { $_.name -eq $AssetName } | Select-Object -First 1
if (-not $msiAsset) {
    $all = Invoke-RestMethod -Uri "https://api.github.com/repos/$Repo/releases?per_page=20" -Headers @{ "User-Agent" = "LatchInstaller" }
    $release = $all | Where-Object { -not $_.draft -and -not $_.prerelease -and ($_.assets | Where-Object { $_.name -eq $AssetName }) } | Select-Object -First 1
    if ($release) {
        $msiAsset = $release.assets | Where-Object { $_.name -eq $AssetName } | Select-Object -First 1
    }
}
if (-not $msiAsset) {
    throw "Could not find $AssetName in recent Latch releases."
}

$targetVersion = ($release.tag_name -replace '^v', '').Trim()
$installedVersion = Get-InstalledLatchVersion

if ($installedVersion -and ($installedVersion -eq $targetVersion) -and -not $Force) {
    Write-Host "--> Latch Desktop v$installedVersion is already up to date." -ForegroundColor Green
    exit 0
}

if ($installedVersion) {
    Write-Host "--> Updating Latch Desktop: v$installedVersion -> v$targetVersion"
} else {
    Write-Host "--> Installing Latch Desktop v$targetVersion"
}

$tmpDir = Join-Path ([System.IO.Path]::GetTempPath()) ("latch-install-" + [Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $tmpDir | Out-Null
try {
    $msiPath = Join-Path $tmpDir $AssetName
    Write-Host "--> Downloading $AssetName..."
    Invoke-WebRequest -Uri $msiAsset.browser_download_url -OutFile $msiPath

    $sumsAsset = $release.assets | Where-Object { $_.name -eq "SHA256SUMS" } | Select-Object -First 1
    if ($sumsAsset) {
        $sumsPath = Join-Path $tmpDir "SHA256SUMS"
        Invoke-WebRequest -Uri $sumsAsset.browser_download_url -OutFile $sumsPath
        $line = Get-Content $sumsPath | Where-Object { $_ -match "\s+\*?$([Regex]::Escape($AssetName))$" } | Select-Object -First 1
        if ($line) {
            $expected = ($line -split '\s+')[0].ToLowerInvariant()
            $actual = (Get-FileHash -Path $msiPath -Algorithm SHA256).Hash.ToLowerInvariant()
            if ($expected -ne $actual) {
                throw "Checksum mismatch for $AssetName (expected $expected, got $actual)."
            }
            Write-Host "--> Verified SHA-256 checksum." -ForegroundColor Green
        }
    }

    $uiFlag = if ($Silent) { "/qn" } else { "/passive" }
    Write-Host "--> Running Windows Installer..."
    $proc = Start-Process -FilePath "msiexec.exe" -ArgumentList @("/i", "`"$msiPath`"", $uiFlag, "/norestart") -Wait -PassThru
    if ($proc.ExitCode -ne 0 -and $proc.ExitCode -ne 3010) {
        throw "Windows Installer exited with code $($proc.ExitCode)."
    }

    Write-Host "==== Latch Desktop v$targetVersion is installed! ====" -ForegroundColor Green
} finally {
    Remove-Item -Path $tmpDir -Recurse -Force -ErrorAction SilentlyContinue
}
