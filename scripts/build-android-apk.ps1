# LibreProject Zero-Bloat Windows PowerShell Android APK Builder
#
# Modeled after HopAppProject's zero-bloat local APK workflow:
#   1. Release APK only by default (Debug APK skipped unless -DebugBuild is explicitly passed)
#   2. Bundles pinned LibreOfficeKit 26.2.7.3 (liblo-native-code.so + 12 NSS .so + runtime assets)
#      from LIBRE_LOK_PREBUILT_DIR or ~/.libre-lok-prebuilt/26.2.7.3; blocks accidental
#      preview-only Release APKs unless -PreviewOnly is explicitly passed
#   3. Compiles liblok_bridge.so directly via NDK clang++ (-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384)
#   4. Quiet Gradle execution (redirects verbose task logs to temp file; dumps tail only on failure)
#   5. Verifies 16KB ELF PT_LOAD alignment, STORED uncompressed jniLibs, Full-LOK bundle presence, and v2 signature
#   6. Copies only the final artifact to dist-apk/
#   7. Immediately stops Gradle daemons (--stop) and removes all build/cache/staged intermediates (preserving prebuilt cache)
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File scripts/build-android-apk.ps1 [-Release] [-DebugBuild] [-Aab] [-AbiList "arm64-v8a,x86_64"] [-LokPrebuiltDir "..."] [-PreviewOnly] [-KeepCache]

[CmdletBinding()]
param(
    [switch]$Release,
    [switch]$DebugBuild,
    [switch]$Aab,
    [string]$AbiList = "arm64-v8a,x86_64",
    [string]$LokPrebuiltDir = "",
    [switch]$PreviewOnly,
    [switch]$KeepCache
)

$ErrorActionPreference = "Stop"

$mode = if ($DebugBuild) { "debug" } else { "release" }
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
$LOK_PINNED_VERSION = $lock["LOK_VERSION"]
$LOK_REQUIRED_SOS = @($lock["LOK_REQUIRED_SOS"] -split "," | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" })
$buildLog = Join-Path $env:TEMP ("libre_gradle_" + [System.Guid]::NewGuid().ToString("N") + ".log")

function Publish-DistArtifact([string]$SourcePath, [string]$DistDir, [string]$VariantBaseRegex, [string]$Extension, [string]$FinalPath) {
    $tmpPath = "$FinalPath.tmp.$PID"
    try {
        if (Test-Path $tmpPath) { Remove-Item -Path $tmpPath -Force }
        Copy-Item -Path $SourcePath -Destination $tmpPath -Force
        $stalePattern = "^$VariantBaseRegex(-[0-9].*)?\.$Extension$"
        Get-ChildItem -Path $DistDir -File -ErrorAction SilentlyContinue | Where-Object {
            $_.FullName -ne $FinalPath -and $_.Name -match $stalePattern
        } | Remove-Item -Force -ErrorAction SilentlyContinue
        Move-Item -Path $tmpPath -Destination $FinalPath -Force
    } catch {
        if (Test-Path $tmpPath) { Remove-Item -Path $tmpPath -Force -ErrorAction SilentlyContinue }
        throw
    }
}

function Get-DirectorySizeBytes([string]$Path) {
    if (-not (Test-Path $Path)) { return 0L }
    $sum = (Get-ChildItem -Path $Path -Recurse -Force -File -ErrorAction SilentlyContinue | Measure-Object -Property Length -Sum).Sum
    if ($null -eq $sum) { return 0L }
    return [int64]$sum
}

function Remove-BuildCaches([string]$TargetRoot) {
    $targets = @(
        (Join-Path $TargetRoot "build"),
        (Join-Path $TargetRoot ".gradle"),
        (Join-Path $TargetRoot ".kotlin"),
        (Join-Path $TargetRoot "build-logic\.gradle"),
        (Join-Path $TargetRoot "build-logic\.kotlin"),
        (Join-Path $TargetRoot "build-logic\convention\build"),
        (Join-Path $TargetRoot "build-logic\convention\.kotlin"),
        (Join-Path $TargetRoot "app\build"),
        (Join-Path $TargetRoot "app\.kotlin"),
        (Join-Path $TargetRoot "core\lok-engine\.cxx"),
        (Join-Path $TargetRoot "core\lok-engine\obj"),
        (Join-Path $TargetRoot "core\lok-engine\libs")
    )
    foreach ($parent in @("core", "feature")) {
        $parentPath = Join-Path $TargetRoot $parent
        if (Test-Path $parentPath) {
            Get-ChildItem -Path $parentPath -Directory -ErrorAction SilentlyContinue | ForEach-Object {
                $targets += (Join-Path $_.FullName "build")
                $targets += (Join-Path $_.FullName ".kotlin")
            }
        }
    }
    foreach ($t in $targets) {
        if (Test-Path $t) {
            Remove-Item -Path $t -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
    # Remove all script-staged .so libraries (liblok_bridge.so, libc++_shared.so, liblo-native-code.so, NSS libs).
    $jniRoot = Join-Path $TargetRoot "core\lok-engine\src\main\jniLibs"
    if (Test-Path $jniRoot) {
        Get-ChildItem -Path $jniRoot -Recurse -File -Filter "*.so" -ErrorAction SilentlyContinue |
            Remove-Item -Force -ErrorAction SilentlyContinue
        Get-ChildItem -Path $jniRoot -Recurse -Directory -ErrorAction SilentlyContinue |
            Sort-Object FullName -Descending |
            ForEach-Object {
                if ((Get-ChildItem -Path $_.FullName -Force -ErrorAction SilentlyContinue).Count -eq 0) {
                    Remove-Item -Path $_.FullName -Force -ErrorAction SilentlyContinue
                }
            }
        if ((Get-ChildItem -Path $jniRoot -Force -ErrorAction SilentlyContinue).Count -eq 0) {
            Remove-Item -Path $jniRoot -Force -ErrorAction SilentlyContinue
        }
    }
    # Remove script-staged LibreOffice runtime assets (prebuilt cache itself is untouched).
    $stagedMarker = Join-Path $TargetRoot "core\lok-engine\.staged_lok_assets.marker"
    $stagedAssets = Join-Path $TargetRoot "core\lok-engine\src\main\assets"
    if (Test-Path $stagedMarker) {
        if (Test-Path $stagedAssets) {
            Remove-Item -Path $stagedAssets -Recurse -Force -ErrorAction SilentlyContinue
        }
        Remove-Item -Path $stagedMarker -Force -ErrorAction SilentlyContinue
    }
}

function Resolve-JavaHome {
    if ($env:JAVA_HOME -and (Test-Path $env:JAVA_HOME)) { return $env:JAVA_HOME }
    $winDefault = "C:\Program Files\Java\jdk-17"
    if (Test-Path $winDefault) { return $winDefault }
    throw "JAVA_HOME (JDK 17+) is not configured."
}

function Resolve-AndroidSdk([string]$Root) {
    if ($env:ANDROID_HOME -and (Test-Path $env:ANDROID_HOME)) { return $env:ANDROID_HOME }
    if ($env:ANDROID_SDK_ROOT -and (Test-Path $env:ANDROID_SDK_ROOT)) { return $env:ANDROID_SDK_ROOT }
    $localProps = Join-Path $Root "local.properties"
    if (Test-Path $localProps) {
        $line = Get-Content $localProps | Where-Object { $_ -match "^sdk\.dir=" } | Select-Object -First 1
        if ($line) {
            $val = ($line -replace "^sdk\.dir=", "").Trim() -replace "\\:", ":" -replace "\\\\", "\"
            if (Test-Path $val) { return $val }
        }
    }
    $fallback = Join-Path $env:LOCALAPPDATA "Android\Sdk"
    if (Test-Path $fallback) { return $fallback }
    throw "Android SDK not found (configure ANDROID_HOME or local.properties)."
}

function Resolve-AndroidNdk([string]$SdkDir) {
    if ($env:NDK_HOME -and (Test-Path $env:NDK_HOME)) { return $env:NDK_HOME }
    if ($env:ANDROID_NDK_HOME -and (Test-Path $env:ANDROID_NDK_HOME)) { return $env:ANDROID_NDK_HOME }
    $ndkParent = Join-Path $SdkDir "ndk"
    if (Test-Path $ndkParent) {
        $latest = Get-ChildItem -Path $ndkParent -Directory | Sort-Object Name -Descending | Select-Object -First 1
        if ($latest) { return $latest.FullName }
    }
    throw "Android NDK not found under $ndkParent."
}

function Resolve-LokPrebuilt([string]$ExplicitDir, [string[]]$RequiredAbis) {
    $candidates = @()
    if (-not [string]::IsNullOrWhiteSpace($ExplicitDir)) {
        $candidates += $ExplicitDir
    } else {
        if (-not [string]::IsNullOrWhiteSpace($env:LIBRE_LOK_PREBUILT_DIR)) {
            $candidates += $env:LIBRE_LOK_PREBUILT_DIR
        }
        $candidates += (Join-Path $env:USERPROFILE ".libre-lok-prebuilt\$LOK_PINNED_VERSION")
    }

    foreach ($cand in $candidates) {
        if (-not (Test-Path $cand)) { continue }
        $missing = @()
        if (-not (Test-Path (Join-Path $cand "assets\program\fundamentalrc"))) { $missing += "assets/program/fundamentalrc" }
        if (-not (Test-Path (Join-Path $cand "assets\unpack\program\sofficerc"))) { $missing += "assets/unpack/program/sofficerc" }
        foreach ($abi in $RequiredAbis) {
            foreach ($so in $LOK_REQUIRED_SOS) {
                if (-not (Test-Path (Join-Path $cand "jniLibs\$abi\$so"))) {
                    $missing += "jniLibs/$abi/$so"
                }
            }
        }
        if ($missing.Count -eq 0) {
            return @{ Found = $true; Path = (Resolve-Path $cand).Path; Missing = @() }
        }
        return @{ Found = $false; Path = $cand; Missing = $missing }
    }

    return @{ Found = $false; Path = $candidates[0]; Missing = @("prebuilt directory not found") }
}

function Verify-Archive16Kb([string]$ArchivePath, [string]$ReadelfExe, [string[]]$AllowedAbis, [bool]$ExpectFullLok) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $isApk = $ArchivePath.EndsWith(".apk", [System.StringComparison]::OrdinalIgnoreCase)
    $zip = [System.IO.Compression.ZipFile]::OpenRead($ArchivePath)
    $tempDir = Join-Path $env:TEMP ("libre_elf16k_" + [System.Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $tempDir -Force | Out-Null
    try {
        $soEntries = @($zip.Entries | Where-Object { -not $_.FullName.EndsWith("/") -and $_.FullName.EndsWith(".so") })
        if ($soEntries.Count -eq 0) {
            throw "No .so libraries found inside $ArchivePath"
        }
        $lokBridgeAbis = New-Object System.Collections.Generic.HashSet[string]
        $lokCoreAbis = New-Object System.Collections.Generic.HashSet[string]
        foreach ($entry in $soEntries) {
            if ($entry.FullName -notmatch "(?:^|/)lib/([^/]+)/([^/]+\.so)$") {
                throw "Unexpected .so layout in ${ArchivePath}: $($entry.FullName)"
            }
            $abi = $Matches[1]
            $soName = $Matches[2]
            if ($AllowedAbis -notcontains $abi) {
                throw "Disallowed ABI '$abi' in ${ArchivePath}: $($entry.FullName) (allowed: $($AllowedAbis -join ','))"
            }
            if ($soName -eq "liblok_bridge.so") {
                [void]$lokBridgeAbis.Add($abi)
            }
            if ($soName -eq "liblo-native-code.so") {
                [void]$lokCoreAbis.Add($abi)
            }
            if ($isApk -and $entry.Length -ne $entry.CompressedLength) {
                throw "Compressed .so inside APK (must be STORED): ${ArchivePath}!$($entry.FullName)"
            }
            $tmpSo = Join-Path $tempDir ([System.Guid]::NewGuid().ToString("N") + ".so")
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($entry, $tmpSo, $true)
            $loadLines = @(& $ReadelfExe -lW $tmpSo | Select-String "^\s*LOAD\s+")
            if ($loadLines.Count -eq 0) {
                throw "No PT_LOAD segments readable in ${ArchivePath}!$($entry.FullName)"
            }
            foreach ($line in $loadLines) {
                $tokens = ($line.Line.Trim() -split "\s+")
                $alignHex = $tokens[$tokens.Length - 1]
                $alignVal = [Convert]::ToInt64($alignHex.Replace("0x", ""), 16)
                if ($alignVal -lt 16384) {
                    throw "PT_LOAD alignment $alignHex (< 16KB) in ${ArchivePath}!$($entry.FullName)"
                }
            }
        }
        foreach ($reqAbi in $AllowedAbis) {
            if (-not $lokBridgeAbis.Contains($reqAbi)) {
                throw "Missing liblok_bridge.so for ABI $reqAbi in $ArchivePath"
            }
            if ($ExpectFullLok -and -not $lokCoreAbis.Contains($reqAbi)) {
                throw "Missing liblo-native-code.so for ABI $reqAbi in $ArchivePath"
            }
        }
        if ($ExpectFullLok) {
            $hasFundamental = ($zip.Entries | Where-Object { $_.FullName -match "(?:^|/)assets/program/fundamentalrc$" }).Count -gt 0
            $hasSofficeRc = ($zip.Entries | Where-Object { $_.FullName -match "(?:^|/)assets/unpack/program/sofficerc$" }).Count -gt 0
            if (-not $hasFundamental -or -not $hasSofficeRc) {
                throw "Missing LibreOffice runtime assets (fundamentalrc / sofficerc) inside $ArchivePath"
            }
        }
        $engineTag = if ($ExpectFullLok) { " + Full LOK $LOK_PINNED_VERSION" } else { " + Preview-Only" }
        Write-Output "    PASS: Verified $($soEntries.Count) .so binary(ies) in $(Split-Path -Leaf $ArchivePath) (16KB PT_LOAD + 64-bit ABIs$(if ($isApk) { ' + STORED' })$engineTag)"
    } finally {
        $zip.Dispose()
        if (Test-Path $tempDir) { Remove-Item -Path $tempDir -Recurse -Force -ErrorAction SilentlyContinue }
    }
}

$cleanupDone = $false
try {
    $targetAbis = @($AbiList -split "," | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" })
    $useFullLok = $false
    $resolvedPrebuiltPath = $null

    if (-not $PreviewOnly) {
        $prebuiltCheck = Resolve-LokPrebuilt -ExplicitDir $LokPrebuiltDir -RequiredAbis $targetAbis
        if ($prebuiltCheck.Found) {
            $useFullLok = $true
            $resolvedPrebuiltPath = $prebuiltCheck.Path
        } elseif ($mode -eq "release" -or -not [string]::IsNullOrWhiteSpace($LokPrebuiltDir)) {
            $missingPreview = ($prebuiltCheck.Missing | Select-Object -First 6) -join ", "
            throw @"
Full LibreOfficeKit $LOK_PINNED_VERSION prebuilt not ready for ABIs [$($targetAbis -join ',')] at: $($prebuiltCheck.Path)
  Missing: $missingPreview
  To fetch the pinned 16KB-aligned LibreOfficeKit $LOK_PINNED_VERSION engine (outside Git):
    powershell -ExecutionPolicy Bypass -File scripts/fetch-lok-prebuilt.ps1 -AbiList $($targetAbis -join ',')
  Or, if you intentionally want a read-only preview APK without editing support, pass: -PreviewOnly
"@
        } else {
            Write-Warning "LibreOfficeKit prebuilt not found; Debug build will package read-only Embedded Preview mode."
        }
    }

    $engineSummary = if ($useFullLok) { "FULL LibreOfficeKit $LOK_PINNED_VERSION (editable)" } else { "EMBEDDED PREVIEW ONLY (read-only)" }
    Write-Output "==> [1/5] Resolving toolchain (mode=$mode, abi=$($targetAbis -join ','), aab=$($Aab.IsPresent), engine=$engineSummary)..."
    $javaHome = Resolve-JavaHome
    $sdkDir = Resolve-AndroidSdk $repoRoot
    $ndkDir = Resolve-AndroidNdk $sdkDir
    $ndkPrebuilt = Join-Path $ndkDir "toolchains\llvm\prebuilt\windows-x86_64"
    $ndkBin = Join-Path $ndkPrebuilt "bin"
    $readelfExe = Join-Path $ndkBin "llvm-readelf.exe"
    $stripExe = Join-Path $ndkBin "llvm-strip.exe"

    $env:JAVA_HOME = $javaHome
    $env:ANDROID_HOME = $sdkDir
    $env:ANDROID_SDK_ROOT = $sdkDir
    $env:NDK_HOME = $ndkDir
    $env:ANDROID_NDK_HOME = $ndkDir

    Write-Output "==> [2/5] Compiling liblok_bridge.so (16KB ELF aligned) and staging native engine..."
    $cppDir = Join-Path $repoRoot "core\lok-engine\src\main\cpp"
    $jniLibsDir = Join-Path $repoRoot "core\lok-engine\src\main\jniLibs"
    $unstrippedSymDir = Join-Path $env:TEMP ("libre_sym_" + [System.Guid]::NewGuid().ToString("N"))
    New-Item -ItemType Directory -Path $unstrippedSymDir -Force | Out-Null

    foreach ($abi in $targetAbis) {
        switch ($abi) {
            "arm64-v8a" {
                $triple = "aarch64-linux-android"
                $clangCmd = Join-Path $ndkBin "aarch64-linux-android26-clang++.cmd"
            }
            "x86_64" {
                $triple = "x86_64-linux-android"
                $clangCmd = Join-Path $ndkBin "x86_64-linux-android26-clang++.cmd"
            }
            default {
                throw "Unsupported ABI '$abi' (64-bit arm64-v8a / x86_64 only)."
            }
        }
        $sysrootCpp = Join-Path $ndkPrebuilt "sysroot\usr\lib\$triple\libc++_shared.so"
        if (-not (Test-Path $clangCmd)) { throw "NDK clang++ not found: $clangCmd" }
        if (-not (Test-Path $sysrootCpp)) { throw "NDK libc++_shared.so not found: $sysrootCpp" }

        $abiOut = Join-Path $jniLibsDir $abi
        New-Item -ItemType Directory -Path $abiOut -Force | Out-Null
        $outSo = Join-Path $abiOut "liblok_bridge.so"

        $clangArgs = @(
            "-shared", "-fPIC", "-std=c++20", "-fvisibility=hidden", "-O2", "-g",
            "-Wall", "-Wextra", "-Wno-unused-parameter",
            "-Wl,-soname,liblok_bridge.so",
            "-Wl,-z,max-page-size=16384",
            "-Wl,-z,common-page-size=16384",
            "-Wl,--no-undefined",
            "-I$cppDir",
            (Join-Path $cppDir "lok_bridge_jni.cpp"),
            "-landroid", "-ljnigraphics", "-llog", "-ldl",
            "-o", $outSo
        )
        & $clangCmd @clangArgs
        if ($LASTEXITCODE -ne 0) { throw "NDK clang++ compilation failed for $abi (exit $LASTEXITCODE)" }
        $symAbiDir = Join-Path $unstrippedSymDir $abi
        New-Item -ItemType Directory -Path $symAbiDir -Force | Out-Null
        Copy-Item -Path $outSo -Destination (Join-Path $symAbiDir "liblok_bridge.so") -Force
        & $stripExe --strip-unneeded $outSo
        if ($LASTEXITCODE -ne 0) { throw "llvm-strip failed for $abi (exit $LASTEXITCODE)" }
        Copy-Item -Path $sysrootCpp -Destination (Join-Path $abiOut "libc++_shared.so") -Force

        if ($useFullLok) {
            foreach ($so in $LOK_REQUIRED_SOS) {
                Copy-Item -Path (Join-Path $resolvedPrebuiltPath "jniLibs\$abi\$so") -Destination (Join-Path $abiOut $so) -Force
            }
        }
    }

    if ($useFullLok) {
        $stagedAssets = Join-Path $repoRoot "core\lok-engine\src\main\assets"
        $stagedMarker = Join-Path $repoRoot "core\lok-engine\.staged_lok_assets.marker"
        if (Test-Path $stagedAssets) { Remove-Item -Path $stagedAssets -Recurse -Force }
        New-Item -ItemType Directory -Path $stagedAssets -Force | Out-Null
        Copy-Item -Path (Join-Path $resolvedPrebuiltPath "assets\*") -Destination $stagedAssets -Recurse -Force
        Set-Content -Path $stagedMarker -Value $resolvedPrebuiltPath -NoNewline
        Write-Output "    Staged Full LibreOfficeKit $LOK_PINNED_VERSION (.so x $($LOK_REQUIRED_SOS.Count) per ABI + runtime assets) from: $resolvedPrebuiltPath"
    } else {
        Write-Output "    Compiled & stripped liblok_bridge.so + libc++_shared.so for: $($targetAbis -join ',') (Preview-Only)"
    }

    Write-Output "==> [3/5] Running quiet Gradle packaging (log redirected to temp file)..."
    $gitVersionCode = "1"
    $gitShortCommit = "local"
    try {
        $vcOut = & git -C $repoRoot rev-list --count HEAD 2>$null
        if ($LASTEXITCODE -eq 0 -and $vcOut) { $gitVersionCode = ($vcOut | Select-Object -First 1).Trim() }
        $ghOut = & git -C $repoRoot rev-parse --short HEAD 2>$null
        if ($LASTEXITCODE -eq 0 -and $ghOut) { $gitShortCommit = ($ghOut | Select-Object -First 1).Trim() }
    } catch {}
    $tasks = @($(if ($mode -eq "release") { ":app:assembleRelease" } else { ":app:assembleDebug" }))
    if ($Aab) { $tasks += ":app:bundleRelease" }
    $taskArgStr = ($tasks -join " ")
    # Call the wrapper as .\gradlew.bat: cmd.exe skips the current directory for bare names when
    # NoDefaultCurrentDirectoryInExePath is set, so a bare "gradlew.bat" would not resolve.
    $gradleCmd = ".\gradlew.bat $taskArgStr -PskipExternalNativeBuild=true -PabiList=$($targetAbis -join ',') -PappVersionCode=$gitVersionCode -PappGitCommit=$gitShortCommit -Dkotlin.compiler.execution.strategy=in-process --no-daemon --console=plain > `"$buildLog`" 2>&1"

    Push-Location $repoRoot
    try {
        & cmd.exe /d /c $gradleCmd
        $gradleExit = $LASTEXITCODE
    } finally {
        Pop-Location
    }
    if ($gradleExit -ne 0) {
        Write-Host "ERROR: Gradle build failed ($taskArgStr, exit $gradleExit). Last 80 lines:" -ForegroundColor Red
        if (Test-Path $buildLog) {
            Get-Content $buildLog -Tail 80 | ForEach-Object { Write-Host $_ }
        }
        exit $gradleExit
    }
    Write-Output "    Gradle succeeded: $taskArgStr"

    Write-Output "==> [4/5] Verifying 16KB ELF alignment, signature, and collecting artifact into dist-apk/..."
    $apkOutDir = Join-Path $repoRoot "app\build\outputs\apk\$mode"
    $builtApk = $null
    $isUnsigned = $false
    if ($mode -eq "release") {
        $signedCandidate = Join-Path $apkOutDir "app-release.apk"
        $unsignedCandidate = Join-Path $apkOutDir "app-release-unsigned.apk"
        if (Test-Path $signedCandidate) {
            $builtApk = $signedCandidate
        } elseif (Test-Path $unsignedCandidate) {
            $builtApk = $unsignedCandidate
            $isUnsigned = $true
        }
    } else {
        $debugCandidate = Join-Path $apkOutDir "app-debug.apk"
        if (Test-Path $debugCandidate) { $builtApk = $debugCandidate }
    }
    if (-not $builtApk) { throw "Expected APK not found under $apkOutDir" }

    Verify-Archive16Kb -ArchivePath $builtApk -ReadelfExe $readelfExe -AllowedAbis $targetAbis -ExpectFullLok $useFullLok

    $builtAab = Join-Path $repoRoot "app\build\outputs\bundle\release\app-release.aab"
    if ($Aab) {
        if (-not (Test-Path $builtAab)) { throw "Expected AAB not found: $builtAab" }
        Verify-Archive16Kb -ArchivePath $builtAab -ReadelfExe $readelfExe -AllowedAbis $targetAbis -ExpectFullLok $useFullLok
    }

    if (-not $isUnsigned) {
        $apksignerJar = Get-ChildItem -Path (Join-Path $sdkDir "build-tools") -Recurse -Filter "apksigner.jar" -ErrorAction SilentlyContinue |
            Sort-Object FullName -Descending | Select-Object -First 1
        if ($apksignerJar) {
            & (Join-Path $javaHome "bin\java.exe") -jar $apksignerJar.FullName verify --verbose $builtApk *> $null
            if ($LASTEXITCODE -ne 0) { throw "apksigner verification failed for $builtApk" }
            Write-Output "    PASS: APK v2 signature verified via apksigner.jar"
        }
    } else {
        Write-Output "    INFO: Unsigned release APK (place keystore.properties to enable automatic v2 signing)."
    }

    $appGradle = Get-Content (Join-Path $repoRoot "app\build.gradle.kts") -Raw
    $appVersion = if ($appGradle -match 'versionName\s*=\s*"([^"]+)"') { $Matches[1] } else { "1.0.0" }
    $abiTag = if ($targetAbis.Count -eq 1 -and $targetAbis[0] -eq "arm64-v8a") { "-arm64" } elseif ($targetAbis.Count -eq 1 -and $targetAbis[0] -eq "x86_64") { "-x86_64" } else { "" }
    $previewTag = if (-not $useFullLok) { "-preview" } else { "" }
    $suffix = if ($isUnsigned) { "release$previewTag-unsigned" } else { "$mode$previewTag" }

    $distDir = Join-Path $repoRoot "dist-apk"
    New-Item -ItemType Directory -Path $distDir -Force | Out-Null
    $buildStamp = (Get-Date).ToString("yyyyMMdd-HHmmss")
    $gitShort = ""
    try {
        $gitOut = & git -C $repoRoot rev-parse --short HEAD 2>$null
        if ($LASTEXITCODE -eq 0 -and $gitOut) { $gitShort = ($gitOut | Select-Object -First 1).Trim() }
    } catch {
        $gitShort = ""
    }
    $buildTag = if ($gitShort) { "$buildStamp-$gitShort" } else { $buildStamp }

    $apkVariantRegex = [Regex]::Escape("LibreProject-") + "[^/\\]+" + [Regex]::Escape("-android$abiTag-$suffix")
    $finalApk = Join-Path $distDir "LibreProject-$appVersion-android$abiTag-$suffix-$buildTag.apk"
    Publish-DistArtifact -SourcePath $builtApk -DistDir $distDir -VariantBaseRegex $apkVariantRegex -Extension "apk" -FinalPath $finalApk

    $finalAab = $null
    if ($Aab) {
        $aabSignSuffix = if ($isUnsigned) { "-unsigned" } else { "" }
        $aabVariantRegex = [Regex]::Escape("LibreProject-") + "[^/\\]+" + [Regex]::Escape("-android$abiTag-release$previewTag$aabSignSuffix")
        $finalAab = Join-Path $distDir "LibreProject-$appVersion-android$abiTag-release$previewTag$aabSignSuffix-$buildTag.aab"
        Publish-DistArtifact -SourcePath $builtAab -DistDir $distDir -VariantBaseRegex $aabVariantRegex -Extension "aab" -FinalPath $finalAab
    }

    # Preserve R8 mapping.txt and unstripped native symbols before wiping build caches (G3).
    $symbolsOutDir = $null
    if ($mode -eq "release") {
        $symbolsOutDir = Join-Path $distDir "symbols\$appVersion-$buildTag"
        New-Item -ItemType Directory -Path $symbolsOutDir -Force | Out-Null
        $r8Mapping = Join-Path $repoRoot "app\build\outputs\mapping\release\mapping.txt"
        if (Test-Path $r8Mapping) {
            Copy-Item -Path $r8Mapping -Destination (Join-Path $symbolsOutDir "mapping.txt") -Force
        }
        if ($unstrippedSymDir -and (Test-Path $unstrippedSymDir)) {
            Copy-Item -Path (Join-Path $unstrippedSymDir "*") -Destination $symbolsOutDir -Recurse -Force
        }
        $buildInfo = "versionName=$appVersion`nversionCode=$gitVersionCode`ngitCommit=$gitShortCommit`nabis=$($targetAbis -join ',')`n"
        [System.IO.File]::WriteAllText((Join-Path $symbolsOutDir "build-info.properties"), $buildInfo, [System.Text.UTF8Encoding]::new($false))
    }

    $apkItem = Get-Item $finalApk
    $apkMb = [Math]::Round($apkItem.Length / 1MB, 2)
    $apkHash = (Get-FileHash -Path $finalApk -Algorithm SHA256).Hash.ToLowerInvariant()

    Write-Output "==> [5/5] Stopping Gradle daemons and cleaning build intermediates..."
    $bytesBefore = Get-DirectorySizeBytes $repoRoot
    Push-Location $repoRoot
    try {
        & cmd.exe /d /c ".\gradlew.bat --stop >nul 2>&1"
    } finally {
        Pop-Location
    }
    Start-Sleep -Seconds 1
    if (-not $KeepCache) {
        Remove-BuildCaches $repoRoot
    }
    $cleanupDone = $true
    $bytesAfter = Get-DirectorySizeBytes $repoRoot
    $freedMb = [Math]::Round([Math]::Max(0L, $bytesBefore - $bytesAfter) / 1MB, 1)
    $afterMb = [Math]::Round($bytesAfter / 1MB, 1)
    $driveName = (Split-Path -Qualifier $repoRoot).TrimEnd(":")
    $drive = Get-PSDrive -Name $driveName -ErrorAction SilentlyContinue
    $diskFree = if ($drive) { "$([Math]::Round($drive.Free / 1GB, 1)) GB free on ${driveName}:" } else { "n/a" }

    Write-Output ""
    Write-Output "=== Build Summary ==="
    Write-Output "  Engine     : $engineSummary"
    Write-Output "  APK        : $finalApk ($apkMb MB / $($apkItem.Length) bytes)"
    Write-Output "  SHA-256    : $apkHash"
    if ($finalAab) {
        $aabItem = Get-Item $finalAab
        $aabMb = [Math]::Round($aabItem.Length / 1MB, 2)
        Write-Output "  AAB        : $finalAab ($aabMb MB / $($aabItem.Length) bytes)"
    }
    if ($symbolsOutDir) {
        Write-Output "  Symbols    : $symbolsOutDir"
    }
    $cleanMsg = if (-not $KeepCache) { "freed $freedMb MB (workspace now $afterMb MB)" } else { "skipped (-KeepCache)" }
    Write-Output "  Cache Clean: $cleanMsg"
    Write-Output "  Disk Space : $diskFree"
} finally {
    if (Test-Path $buildLog) { Remove-Item -Path $buildLog -Force -ErrorAction SilentlyContinue }
    if ($unstrippedSymDir -and (Test-Path $unstrippedSymDir)) { Remove-Item -Path $unstrippedSymDir -Recurse -Force -ErrorAction SilentlyContinue }
    if (-not $cleanupDone) {
        Push-Location $repoRoot
        try { & cmd.exe /d /c ".\gradlew.bat --stop >nul 2>&1" } catch {} finally { Pop-Location }
        Start-Sleep -Seconds 1
        if (-not $KeepCache) { Remove-BuildCaches $repoRoot }
    }
}
