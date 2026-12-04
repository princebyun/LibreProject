# LibreProject Zero-Bloat Windows PowerShell Android APK Builder
#
# Modeled after HopAppProject's zero-bloat local APK workflow:
#   1. Release APK only by default (Debug APK skipped unless -DebugBuild is explicitly passed)
#   2. Compiles liblok_bridge.so directly via NDK clang++ (-Wl,-z,max-page-size=16384)
#   3. Quiet Gradle execution (redirects verbose task logs to temp file; dumps tail only on failure)
#   4. Verifies 16KB ELF PT_LOAD alignment, STORED uncompressed jniLibs, and v2 signature (when signed)
#   5. Copies only the final artifact to dist-apk/
#   6. Immediately stops Gradle daemons (--stop) and removes all build/cache/staged intermediates
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File scripts/build-android-apk.ps1 [-Release] [-DebugBuild] [-Aab] [-AbiList "arm64-v8a,x86_64"] [-KeepCache]

[CmdletBinding()]
param(
    [switch]$Release,
    [switch]$DebugBuild,
    [switch]$Aab,
    [string]$AbiList = "arm64-v8a,x86_64",
    [switch]$KeepCache
)

$ErrorActionPreference = "Stop"

$mode = if ($DebugBuild) { "debug" } else { "release" }
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$repoRoot = (Resolve-Path (Join-Path $scriptDir "..")).Path
$buildLog = Join-Path $env:TEMP ("libre_gradle_" + [System.Guid]::NewGuid().ToString("N") + ".log")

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
    $jniRoot = Join-Path $TargetRoot "core\lok-engine\src\main\jniLibs"
    if (Test-Path $jniRoot) {
        Get-ChildItem -Path $jniRoot -Recurse -File -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -eq "liblok_bridge.so" -or $_.Name -eq "libc++_shared.so" } |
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

function Verify-Archive16Kb([string]$ArchivePath, [string]$ReadelfExe, [string[]]$AllowedAbis) {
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
        }
        Write-Output "    PASS: Verified $($soEntries.Count) .so binary(ies) in $(Split-Path -Leaf $ArchivePath) (16KB PT_LOAD + 64-bit ABIs$(if ($isApk) { ' + STORED' }))"
    } finally {
        $zip.Dispose()
        if (Test-Path $tempDir) { Remove-Item -Path $tempDir -Recurse -Force -ErrorAction SilentlyContinue }
    }
}

$cleanupDone = $false
try {
    Write-Output "==> [1/5] Resolving toolchain (mode=$mode, abi=$AbiList, aab=$($Aab.IsPresent))..."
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

    Write-Output "==> [2/5] Compiling native C++20 liblok_bridge.so (16KB ELF aligned) directly via NDK clang++..."
    $cppDir = Join-Path $repoRoot "core\lok-engine\src\main\cpp"
    $jniLibsDir = Join-Path $repoRoot "core\lok-engine\src\main\jniLibs"
    $targetAbis = @($AbiList -split "," | ForEach-Object { $_.Trim() } | Where-Object { $_ -ne "" })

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
            "-shared", "-fPIC", "-std=c++20", "-fvisibility=hidden", "-O2",
            "-Wall", "-Wextra", "-Wno-unused-parameter",
            "-Wl,-soname,liblok_bridge.so",
            "-Wl,-z,max-page-size=16384",
            "-I$cppDir",
            (Join-Path $cppDir "embedded_rasterizer.cpp"),
            (Join-Path $cppDir "lok_bridge_jni.cpp"),
            "-landroid", "-llog", "-ldl",
            "-o", $outSo
        )
        & $clangCmd @clangArgs
        if ($LASTEXITCODE -ne 0) { throw "NDK clang++ compilation failed for $abi (exit $LASTEXITCODE)" }
        & $stripExe --strip-unneeded $outSo
        if ($LASTEXITCODE -ne 0) { throw "llvm-strip failed for $abi (exit $LASTEXITCODE)" }
        Copy-Item -Path $sysrootCpp -Destination (Join-Path $abiOut "libc++_shared.so") -Force
    }
    Write-Output "    Compiled & stripped liblok_bridge.so + libc++_shared.so for: $($targetAbis -join ',')"

    Write-Output "==> [3/5] Running quiet Gradle packaging (log redirected to temp file)..."
    $tasks = @($(if ($mode -eq "release") { ":app:assembleRelease" } else { ":app:assembleDebug" }))
    if ($Aab) { $tasks += ":app:bundleRelease" }
    $taskArgStr = ($tasks -join " ")
    $gradleCmd = "gradlew.bat $taskArgStr -PskipExternalNativeBuild=true -PabiList=$($targetAbis -join ',') -Dkotlin.compiler.execution.strategy=in-process --no-daemon --console=plain > `"$buildLog`" 2>&1"

    Push-Location $repoRoot
    try {
        & cmd.exe /d /c $gradleCmd
        $gradleExit = $LASTEXITCODE
    } finally {
        Pop-Location
    }
    if ($gradleExit -ne 0) {
        Write-Error "Gradle build failed ($taskArgStr, exit $gradleExit). Last 80 lines:"
        if (Test-Path $buildLog) { Get-Content $buildLog -Tail 80 }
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

    Verify-Archive16Kb -ArchivePath $builtApk -ReadelfExe $readelfExe -AllowedAbis $targetAbis

    $builtAab = Join-Path $repoRoot "app\build\outputs\bundle\release\app-release.aab"
    if ($Aab) {
        if (-not (Test-Path $builtAab)) { throw "Expected AAB not found: $builtAab" }
        Verify-Archive16Kb -ArchivePath $builtAab -ReadelfExe $readelfExe -AllowedAbis $targetAbis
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
    $abiTag = if ($targetAbis.Count -eq 1 -and $targetAbis[0] -eq "arm64-v8a") { "-arm64" } else { "" }
    $suffix = if ($isUnsigned) { "release-unsigned" } else { $mode }

    $distDir = Join-Path $repoRoot "dist-apk"
    New-Item -ItemType Directory -Path $distDir -Force | Out-Null
    $finalApk = Join-Path $distDir "LibreProject-$appVersion-android$abiTag-$suffix.apk"
    Copy-Item -Path $builtApk -Destination $finalApk -Force

    $finalAab = $null
    if ($Aab) {
        $finalAab = Join-Path $distDir "LibreProject-$appVersion-android$abiTag-release.aab"
        Copy-Item -Path $builtAab -Destination $finalAab -Force
    }

    $apkItem = Get-Item $finalApk
    $apkMb = [Math]::Round($apkItem.Length / 1MB, 2)
    $apkHash = (Get-FileHash -Path $finalApk -Algorithm SHA256).Hash.ToLowerInvariant()

    Write-Output "==> [5/5] Stopping Gradle daemons and cleaning build intermediates..."
    $bytesBefore = Get-DirectorySizeBytes $repoRoot
    Push-Location $repoRoot
    try {
        & cmd.exe /d /c "gradlew.bat --stop >nul 2>&1"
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
    Write-Output "  APK        : $finalApk ($apkMb MB / $($apkItem.Length) bytes)"
    Write-Output "  SHA-256    : $apkHash"
    if ($finalAab) {
        $aabItem = Get-Item $finalAab
        $aabMb = [Math]::Round($aabItem.Length / 1MB, 2)
        Write-Output "  AAB        : $finalAab ($aabMb MB / $($aabItem.Length) bytes)"
    }
    $cleanMsg = if (-not $KeepCache) { "freed $freedMb MB (workspace now $afterMb MB)" } else { "skipped (-KeepCache)" }
    Write-Output "  Cache Clean: $cleanMsg"
    Write-Output "  Disk Space : $diskFree"
} finally {
    if (Test-Path $buildLog) { Remove-Item -Path $buildLog -Force -ErrorAction SilentlyContinue }
    if (-not $cleanupDone) {
        Push-Location $repoRoot
        try { & cmd.exe /d /c "gradlew.bat --stop >nul 2>&1" } catch {} finally { Pop-Location }
        Start-Sleep -Seconds 1
        if (-not $KeepCache) { Remove-BuildCaches $repoRoot }
    }
}
