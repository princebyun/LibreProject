# LibreProject Pinned LibreOfficeKit 26.2.7.3 Android Prebuilt Fetcher (Windows PowerShell)
#
# Downloads official open-source (MPL 2.0) LibreOffice 26.2.7.3 Android APKs from F-Droid,
# verifies pinned SHA-256 checksums, extracts liblo-native-code.so + 12 NSS shared libraries +
# LibreOffice runtime assets (program/, share/, unpack/), verifies Android 15+ 16KB ELF PT_LOAD
# alignment on every .so, and stores them OUTSIDE the Git repository.
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File scripts/fetch-lok-prebuilt.ps1 [-AbiList "arm64-v8a"] [-OutDir "..."] [-LocalArm64Apk "..."] [-LocalX8664Apk "..."] [-Force]

[CmdletBinding()]
param(
    [string]$AbiList = "arm64-v8a",
    [string]$OutDir = "",
    [string]$LocalArm64Apk = "",
    [string]$LocalX8664Apk = "",
    [switch]$Force
)

$ErrorActionPreference = "Stop"

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$repoRoot = (Resolve-Path (Join-Path $scriptDir "..")).Path
$lockPath = Join-Path $scriptDir "lok-prebuilt.lock"
if (-not (Test-Path $lockPath)) { throw "Missing lockfile: $lockPath" }
$lock = @{}
foreach ($rawLine in (Get-Content -Path $lockPath)) {
    $trimmed = $rawLine.Trim()
    if ([string]::IsNullOrEmpty($trimmed) -or $trimmed.StartsWith("#")) { continue }
    $idx = $trimmed.IndexOf("=")
    if ($idx -gt 0) {
        $lock[$trimmed.Substring(0, $idx).Trim()] = $trimmed.Substring($idx + 1).Trim()
    }
}

$LOK_VERSION = $lock["LOK_VERSION"]
$LOK_BUILD_ID = $lock["LOK_BUILD_ID"]
$LOK_GIT_TAG = $lock["LOK_GIT_TAG"]

$ABI_SOURCES = @{
    "arm64-v8a" = @{
        Url = $lock["ARM64_URL"]
        Sha256 = $lock["ARM64_SHA256"]
        FileName = $lock["ARM64_FILENAME"]
    }
    "x86_64" = @{
        Url = $lock["X86_64_URL"]
        Sha256 = $lock["X86_64_SHA256"]
        FileName = $lock["X86_64_FILENAME"]
    }
}

$REQUIRED_SO_NAMES = @($lock["LOK_REQUIRED_SOS"] -split "," | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" })

function Resolve-ReadelfExe([string]$Root) {
    $sdkDir = $null
    if ($env:ANDROID_HOME -and (Test-Path $env:ANDROID_HOME)) { $sdkDir = $env:ANDROID_HOME }
    elseif ($env:ANDROID_SDK_ROOT -and (Test-Path $env:ANDROID_SDK_ROOT)) { $sdkDir = $env:ANDROID_SDK_ROOT }
    else {
        $localProps = Join-Path $Root "local.properties"
        if (Test-Path $localProps) {
            $line = Get-Content $localProps | Where-Object { $_ -match "^sdk\.dir=" } | Select-Object -First 1
            if ($line) {
                $val = ($line -replace "^sdk\.dir=", "").Trim() -replace "\\:", ":" -replace "\\\\", "\"
                if (Test-Path $val) { $sdkDir = $val }
            }
        }
        if (-not $sdkDir) {
            $fallback = Join-Path $env:LOCALAPPDATA "Android\Sdk"
            if (Test-Path $fallback) { $sdkDir = $fallback }
        }
    }
    if ($sdkDir -and (Test-Path (Join-Path $sdkDir "ndk"))) {
        $found = Get-ChildItem -Path (Join-Path $sdkDir "ndk") -Recurse -Filter "llvm-readelf.exe" -ErrorAction SilentlyContinue |
            Sort-Object FullName -Descending | Select-Object -First 1
        if ($found) { return $found.FullName }
    }
    throw "llvm-readelf.exe not found under Android NDK; cannot verify 16KB ELF alignment."
}

function Assert-So16KbAligned([string]$ReadelfExe, [string]$SoPath) {
    $loadLines = @(& $ReadelfExe -lW $SoPath | Select-String "^\s*LOAD\s+")
    if ($loadLines.Count -eq 0) {
        throw "No PT_LOAD segments readable in $SoPath"
    }
    foreach ($line in $loadLines) {
        $tokens = ($line.Line.Trim() -split "\s+")
        $alignHex = $tokens[$tokens.Length - 1]
        $alignVal = [Convert]::ToInt64($alignHex.Replace("0x", ""), 16)
        if ($alignVal -lt 16384) {
            throw "PT_LOAD alignment $alignHex (< 0x4000 / 16KB) in $SoPath"
        }
    }
}

if ([string]::IsNullOrWhiteSpace($OutDir)) {
    if (-not [string]::IsNullOrWhiteSpace($env:LIBRE_LOK_PREBUILT_DIR)) {
        $OutDir = $env:LIBRE_LOK_PREBUILT_DIR
    } else {
        $OutDir = Join-Path $env:USERPROFILE ".libre-lok-prebuilt\$LOK_VERSION"
    }
}

$targetAbis = @($AbiList -split "," | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" })
if ($targetAbis.Count -eq 0) {
    throw "No ABIs specified in -AbiList."
}
foreach ($abi in $targetAbis) {
    if (-not $ABI_SOURCES.ContainsKey($abi)) {
        throw "Unsupported ABI '$abi'. Supported 64-bit ABIs: arm64-v8a, x86_64"
    }
}

$readelfExe = Resolve-ReadelfExe $repoRoot
New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
$tempDir = Join-Path $env:TEMP ("libre_lok_fetch_" + [System.Guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $tempDir -Force | Out-Null

Add-Type -AssemblyName System.IO.Compression.FileSystem

try {
    $assetsExtracted = $false
    $assetsDir = Join-Path $OutDir "assets"

    foreach ($abi in $targetAbis) {
        $srcInfo = $ABI_SOURCES[$abi]
        $jniAbiDir = Join-Path $OutDir "jniLibs\$abi"
        $versionRcPath = Join-Path $assetsDir "program\versionrc"
        $buildIdMatches = (Test-Path $versionRcPath) -and ((Get-Content -Path $versionRcPath -Raw -ErrorAction SilentlyContinue) -match ("buildid=" + [Regex]::Escape($LOK_BUILD_ID)))
        $alreadyPresent = (-not $Force) -and $buildIdMatches -and ($REQUIRED_SO_NAMES | ForEach-Object { Test-Path (Join-Path $jniAbiDir $_) } | Where-Object { -not $_ }).Count -eq 0 -and (Test-Path (Join-Path $assetsDir "program\fundamentalrc"))

        if ($alreadyPresent) {
            Write-Output "==> [$abi] Already cached at $jniAbiDir (verifying 16KB ELF alignment)..."
            foreach ($soName in $REQUIRED_SO_NAMES) {
                Assert-So16KbAligned -ReadelfExe $readelfExe -SoPath (Join-Path $jniAbiDir $soName)
            }
            $assetsExtracted = $true
            continue
        }

        $localOverride = if ($abi -eq "arm64-v8a") { $LocalArm64Apk } else { $LocalX8664Apk }
        $apkPath = if (-not [string]::IsNullOrWhiteSpace($localOverride)) {
            if (-not (Test-Path $localOverride)) { throw "Local APK not found: $localOverride" }
            $localOverride
        } else {
            $dlPath = Join-Path $tempDir $srcInfo.FileName
            # Write-Host (not Write-Output): anything written to the pipeline here becomes part of $apkPath.
            Write-Host "==> [$abi] Downloading LibreOffice $LOK_VERSION from $($srcInfo.Url)..."
            & curl.exe -fL --retry 3 --progress-bar $srcInfo.Url -o $dlPath | Out-Null
            if ($LASTEXITCODE -ne 0) { throw "curl download failed for $($srcInfo.Url) (exit $LASTEXITCODE)" }
            $dlPath
        }

        $actualSha = (Get-FileHash -Path $apkPath -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($actualSha -ne $srcInfo.Sha256) {
            throw "SHA-256 mismatch for $abi APK!`n  Expected: $($srcInfo.Sha256)`n  Actual  : $actualSha"
        }
        Write-Output "    PASS: Verified SHA-256 ($actualSha)"

        New-Item -ItemType Directory -Path $jniAbiDir -Force | Out-Null
        $zip = [System.IO.Compression.ZipFile]::OpenRead($apkPath)
        try {
            Write-Output "==> [$abi] Extracting liblo-native-code.so + 12 NSS libraries..."
            foreach ($soName in $REQUIRED_SO_NAMES) {
                $entryName = "lib/$abi/$soName"
                $entry = $zip.GetEntry($entryName)
                if ($null -eq $entry) {
                    throw "Expected native library missing from APK: $entryName"
                }
                $destSo = Join-Path $jniAbiDir $soName
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $destSo, $true)
                Assert-So16KbAligned -ReadelfExe $readelfExe -SoPath $destSo
            }
            Write-Output "    PASS: Extracted and verified 16KB ELF alignment on $($REQUIRED_SO_NAMES.Count) .so libraries for $abi"

            if (-not $assetsExtracted -or $Force) {
                Write-Output "==> Extracting LibreOffice $LOK_VERSION runtime assets (program/, share/, unpack/)..."
                if (Test-Path $assetsDir) { Remove-Item -Path $assetsDir -Recurse -Force }
                $count = 0
                foreach ($entry in $zip.Entries) {
                    if ($entry.FullName.EndsWith("/")) { continue }
                    if (-not $entry.FullName.StartsWith("assets/")) { continue }
                    # Exclude LibreOffice Viewer's ART dexopt profile; it does not belong to LibreProject.
                    if ($entry.FullName.StartsWith("assets/dexopt/")) { continue }
                    $rel = $entry.FullName.Substring("assets/".Length).Replace("/", "\")
                    $dest = Join-Path $assetsDir $rel
                    $parent = Split-Path -Parent $dest
                    if (-not (Test-Path $parent)) { New-Item -ItemType Directory -Path $parent -Force | Out-Null }
                    [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $dest, $true)
                    $count++
                }
                # Replace upstream hardcoded package id in cached fonts.conf template; runtime unpacker also rewrites it.
                $fontsConf = Join-Path $assetsDir "unpack\etc\fonts\fonts.conf"
                if (Test-Path $fontsConf) {
                    $raw = Get-Content -Path $fontsConf -Raw -Encoding UTF8
                    $sanitized = $raw -replace "/data/data/org\.documentfoundation\.libreoffice/fontconfig", "/data/data/@@APPLICATION_ID@@/fontconfig"
                    [System.IO.File]::WriteAllText($fontsConf, $sanitized, [System.Text.UTF8Encoding]::new($false))
                }
                $assetsExtracted = $true
                Write-Output "    PASS: Extracted $count LibreOffice runtime asset files into $assetsDir"
            }
        } finally {
            $zip.Dispose()
        }
    }

    $noticeText = @"
Third-Party Native Engine Notice — LibreOfficeKit $LOK_VERSION
====================================================================

This application bundles unmodified Android native binaries and runtime
data files from LibreOffice $LOK_VERSION (git tag: $LOK_GIT_TAG,
buildId: $LOK_BUILD_ID), obtained from the official F-Droid build of
org.documentfoundation.libreoffice.

1. LibreOffice Core (liblo-native-code.so & runtime assets)
   - License: Mozilla Public License Version 2.0 (MPL 2.0) and LGPLv3+
   - Source : https://git.libreoffice.org/core (tag $LOK_GIT_TAG)
              https://github.com/LibreOffice/core/tree/$LOK_GIT_TAG
   - MPL 2.0 Full Text: https://www.mozilla.org/en-US/MPL/2.0/

2. Network Security Services & NSPR (libnss3.so, libnspr4.so, etc.)
   - License: Mozilla Public License Version 2.0 (MPL 2.0)

3. Bundled Compatible Fonts (assets/unpack/user/fonts/*.ttf)
   - Liberation Fonts, Carlito, Caladea, Gentium Basic: SIL Open Font License 1.1
   - OpenSymbol (opens___.ttf): MPL 2.0 / LGPLv3+

Trademark Notice: "LibreOffice" and "The Document Foundation" are registered
trademarks of The Document Foundation. LibreProject is an independent project
and is not affiliated with, endorsed, or sponsored by The Document Foundation.
"@
    $noticeOutRoot = Join-Path $OutDir "THIRD_PARTY_LOK_NOTICE.txt"
    $noticeOutAsset = Join-Path $assetsDir "program\THIRD_PARTY_LOK_NOTICE.txt"
    [System.IO.File]::WriteAllText($noticeOutRoot, $noticeText, [System.Text.UTF8Encoding]::new($false))
    if (Test-Path (Join-Path $assetsDir "program")) {
        [System.IO.File]::WriteAllText($noticeOutAsset, $noticeText, [System.Text.UTF8Encoding]::new($false))
    }

    $presentAbis = @(Get-ChildItem -Path (Join-Path $OutDir "jniLibs") -Directory -ErrorAction SilentlyContinue | ForEach-Object { $_.Name } | Sort-Object)
    $manifest = @"
version=$LOK_VERSION
gitTag=$LOK_GIT_TAG
buildId=$LOK_BUILD_ID
abis=$($presentAbis -join ",")
source=https://f-droid.org/repo/org.documentfoundation.libreoffice
license=MPL-2.0
"@
    [System.IO.File]::WriteAllText((Join-Path $OutDir "lok-prebuilt-manifest.properties"), $manifest, [System.Text.UTF8Encoding]::new($false))

    $totalBytes = (Get-ChildItem -Path $OutDir -Recurse -File | Measure-Object -Property Length -Sum).Sum
    $totalMb = [Math]::Round($totalBytes / 1MB, 1)
    Write-Output ""
    Write-Output "=== LibreOfficeKit Prebuilt Ready ==="
    Write-Output "  Version   : LibreOffice $LOK_VERSION ($LOK_GIT_TAG)"
    Write-Output "  ABIs      : $($presentAbis -join ', ')"
    Write-Output "  Cache Dir : $OutDir ($totalMb MB)"
    Write-Output "  Next Step : powershell -ExecutionPolicy Bypass -File scripts/build-android-apk.ps1 -Release -AbiList $($targetAbis -join ',')"
} finally {
    if (Test-Path $tempDir) { Remove-Item -Path $tempDir -Recurse -Force -ErrorAction SilentlyContinue }
}
