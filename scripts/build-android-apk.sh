#!/usr/bin/env bash
# LibreProject Zero-Bloat Cross-Platform Android APK Builder (Linux x86_64 / ARM64 VM / macOS / Windows Git Bash)
#
# Modeled after HopAppProject's zero-bloat local APK workflow:
#   1. Release APK only by default (Debug APK skipped unless --debug is explicitly passed)
#   2. Bundles pinned LibreOfficeKit 26.2.7.3 (liblo-native-code.so + 12 NSS .so + runtime assets)
#      from LIBRE_LOK_PREBUILT_DIR or ~/.libre-lok-prebuilt/26.2.7.3; blocks accidental
#      preview-only Release APKs unless --preview-only is explicitly passed
#   3. Auto-stages clean sources to native ext4 (/home/droid/libre-build) when run from /mnt/shared (virtiofs)
#   4. Compiles liblok_bridge.so directly via NDK clang++ (-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384),
#      bypassing ndk-build's aarch64 Linux host failure and avoiding duplicate NDK downloads
#   5. Quiet Gradle execution (redirects verbose task logs to temp file; dumps tail only on failure)
#   6. Verifies 16KB ELF PT_LOAD alignment + Full-LOK bundle presence + APK v2 signature and copies final artifact to dist-apk/
#   7. Immediately stops Gradle daemons (--stop) and removes all build/cache/staged intermediates (preserving prebuilt cache)
#
# Usage:
#   bash scripts/build-android-apk.sh [--release | --debug] [--aab] [--abi arm64-v8a,x86_64] [--lok-prebuilt <dir>] [--preview-only] [--keep-cache]

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
LOCK_FILE="$SCRIPT_DIR/lok-prebuilt.lock"
[[ -f "$LOCK_FILE" ]] || { echo "ERROR: Missing lockfile: $LOCK_FILE" >&2; exit 1; }
while IFS='=' read -r raw_key raw_val || [[ -n "$raw_key" ]]; do
    key="${raw_key%%#*}"
    key="${key//[[:space:]]/}"
    [[ -n "$key" ]] || continue
    val="${raw_val%$'\r'}"
    printf -v "$key" '%s' "$val"
done < "$LOCK_FILE"
LOK_PINNED_VERSION="$LOK_VERSION"
IFS=',' read -r -a LOK_REQUIRED_SOS <<< "$LOK_REQUIRED_SOS"

MODE="release"
BUILD_AAB=0
ABI_LIST="arm64-v8a,x86_64"
LOK_PREBUILT_ARG=""
PREVIEW_ONLY=0
KEEP_CACHE=0

while [[ $# -gt 0 ]]; do
    case "$1" in
        --release) MODE="release"; shift ;;
        --debug) MODE="debug"; shift ;;
        --aab) BUILD_AAB=1; shift ;;
        --abi)
            [[ $# -ge 2 ]] || { echo "ERROR: --abi requires a comma-separated value (e.g. arm64-v8a)" >&2; exit 1; }
            ABI_LIST="$2"; shift 2 ;;
        --lok-prebuilt)
            [[ $# -ge 2 ]] || { echo "ERROR: --lok-prebuilt requires a directory path" >&2; exit 1; }
            LOK_PREBUILT_ARG="$2"; shift 2 ;;
        --preview-only) PREVIEW_ONLY=1; shift ;;
        --keep-cache) KEEP_CACHE=1; shift ;;
        -h|--help)
            sed -n '2,18p' "${BASH_SOURCE[0]}"
            exit 0 ;;
        *)
            echo "ERROR: Unknown argument: $1" >&2
            exit 1 ;;
    esac
done
UNAME_S="$(uname -s)"
IS_WIN_BASH=0
case "$UNAME_S" in
    MINGW*|MSYS*|CYGWIN*) IS_WIN_BASH=1 ;;
esac

BUILD_LOG="$(mktemp)"
WORK_DIR=""
DIST_TMP_FILE=""
TEMP_KEYSTORE_PROPS=0
CLEANUP_DONE=0
BUILD_FAILED=0

run_gradlew() {
    if [[ "$IS_WIN_BASH" -eq 1 ]]; then
        MSYS2_ARG_CONV_EXCL="*" cmd.exe /d /c gradlew.bat "$@"
    else
        ./gradlew "$@"
    fi
}

dir_size_kb() {
    local target="$1"
    if [[ ! -d "$target" ]]; then
        echo 0
        return
    fi
    du -sk "$target" 2>/dev/null | awk '{print $1}'
}

remove_build_caches() {
    local target_dir="$1"
    [[ -n "$target_dir" && -d "$target_dir" ]] || return 0

    local -a dirs=(
        "$target_dir/build"
        "$target_dir/.gradle"
        "$target_dir/.kotlin"
        "$target_dir/build-logic/.gradle"
        "$target_dir/build-logic/.kotlin"
        "$target_dir/build-logic/convention/build"
        "$target_dir/build-logic/convention/.kotlin"
        "$target_dir/app/build"
        "$target_dir/app/.kotlin"
        "$target_dir/core/lok-engine/.cxx"
        "$target_dir/core/lok-engine/obj"
        "$target_dir/core/lok-engine/libs"
    )
    local mod
    for mod in "$target_dir"/core/* "$target_dir"/feature/*; do
        [[ -d "$mod" ]] || continue
        dirs+=("$mod/build" "$mod/.kotlin")
    done

    local attempt d
    for attempt in 1 2 3 4 5; do
        local jni_root="$target_dir/core/lok-engine/src/main/jniLibs"
        if [[ -d "$jni_root" ]]; then
            find "$jni_root" -type f -name '*.so' -delete 2>/dev/null || true
            find "$jni_root" -type d -empty -delete 2>/dev/null || true
        fi
        local staged_marker="$target_dir/core/lok-engine/.staged_lok_assets.marker"
        local staged_assets="$target_dir/core/lok-engine/src/main/assets"
        if [[ -f "$staged_marker" ]]; then
            rm -rf "$staged_assets" "$staged_marker" 2>/dev/null || true
        fi

        if [[ "$IS_WIN_BASH" -eq 1 ]] && command -v powershell.exe >/dev/null 2>&1 && command -v cygpath >/dev/null 2>&1; then
            local win_root
            win_root="$(cygpath -w "$target_dir")"
            MSYS2_ARG_CONV_EXCL="*" powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -Command \
                "\$r='$win_root'; Get-ChildItem -LiteralPath \$r -Recurse -Force -Directory -ErrorAction SilentlyContinue | Where-Object { (\$_.Name -in @('build','.gradle','.kotlin','.cxx')) -and \$_.FullName -notlike '*\.git\*' -and \$_.FullName -notlike '*\src\*' } | ForEach-Object { Remove-Item -LiteralPath \$_.FullName -Recurse -Force -ErrorAction SilentlyContinue }; foreach (\$p in @('core\lok-engine\obj','core\lok-engine\libs')) { \$fp = Join-Path \$r \$p; if (Test-Path \$fp) { Remove-Item -LiteralPath \$fp -Recurse -Force -ErrorAction SilentlyContinue } }" \
                >/dev/null 2>&1 || true
        else
            for d in "${dirs[@]}"; do
                [[ -d "$d" ]] || continue
                rm -rf "$d" 2>/dev/null || true
            done
        fi

        local remaining
        remaining="$(find "$target_dir" -maxdepth 3 -type d \( -name 'build' -o -name '.gradle' -o -name '.kotlin' -o -name '.cxx' \) -not -path '*/.git*' 2>/dev/null | head -n 1 || true)"
        [[ -z "$remaining" ]] && break
        sleep 2
    done
}

cleanup_runtime() {
    local exit_code=$?
    if (( exit_code != 0 && BUILD_FAILED == 0 )) && [[ -s "$BUILD_LOG" ]]; then
        echo "=== Last 80 lines of Gradle build log ===" >&2
        tail -n 80 "$BUILD_LOG" >&2 || true
    fi
    rm -f "$BUILD_LOG" 2>/dev/null || true
    if [[ -n "$DIST_TMP_FILE" ]]; then
        rm -f "$DIST_TMP_FILE" 2>/dev/null || true
    fi
    if [[ -n "${UNSTRIPPED_SYM_DIR:-}" && -d "${UNSTRIPPED_SYM_DIR:-}" ]]; then
        rm -rf "$UNSTRIPPED_SYM_DIR" 2>/dev/null || true
    fi

    if [[ -n "$WORK_DIR" && -d "$WORK_DIR" ]]; then
        if (( TEMP_KEYSTORE_PROPS == 1 )); then
            rm -f "$WORK_DIR/keystore.properties" 2>/dev/null || true
        fi
        if (( CLEANUP_DONE == 0 )); then
            (cd "$WORK_DIR" && run_gradlew --stop >/dev/null 2>&1) || true
            sleep 1
            if (( KEEP_CACHE == 0 )); then
                remove_build_caches "$WORK_DIR"
            fi
        fi
    fi
}
trap cleanup_runtime EXIT

resolve_java_home() {
    local candidate="${JAVA_HOME:-}"
    candidate="${candidate//\\//}"
    if [[ -n "$candidate" && -d "$candidate" ]]; then
        echo "$candidate"
        return 0
    fi
    if [[ "$IS_WIN_BASH" -eq 1 && -d "C:/Program Files/Java/jdk-17" ]]; then
        echo "C:/Program Files/Java/jdk-17"
        return 0
    fi
    local jvm
    for jvm in /usr/lib/jvm/temurin-17* /usr/lib/jvm/java-17* /usr/lib/jvm/jdk-17* /usr/lib/jvm/default-java; do
        if [[ -d "$jvm" && -x "$jvm/bin/java" ]]; then
            echo "$jvm"
            return 0
        fi
    done
    if command -v java >/dev/null 2>&1; then
        local resolved
        resolved="$(java -XshowSettings:properties -version 2>&1 | sed -n 's/^[[:space:]]*java\.home = //p' | tr -d '\r' | head -n 1 || true)"
        resolved="${resolved//\\//}"
        if [[ -n "$resolved" && -d "$resolved" ]]; then
            echo "$resolved"
            return 0
        fi
    fi
    echo "ERROR: JAVA_HOME (JDK 17+) not found." >&2
    return 1
}

resolve_android_sdk() {
    local candidate="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [[ -z "$candidate" && -f "$REPO_ROOT/local.properties" ]]; then
        candidate="$(sed -n 's/^sdk\.dir=//p' "$REPO_ROOT/local.properties" | tr -d '\r' | sed 's/\\:/:/g; s/\\\\/\//g' | head -n 1 || true)"
    fi
    candidate="${candidate//\\//}"
    if [[ -n "$candidate" && -d "$candidate" ]]; then
        echo "$candidate"
        return 0
    fi
    local fallback
    for fallback in "$HOME/Android/Sdk" "$HOME/Android" "/opt/android-sdk" "${LOCALAPPDATA:-}/Android/Sdk"; do
        fallback="${fallback//\\//}"
        if [[ -n "$fallback" && -d "$fallback" ]]; then
            echo "$fallback"
            return 0
        fi
    done
    echo "ERROR: Android SDK not found (set ANDROID_HOME or local.properties)." >&2
    return 1
}

resolve_android_ndk() {
    local sdk_dir="$1"
    local candidate="${NDK_HOME:-${ANDROID_NDK_HOME:-}}"
    candidate="${candidate//\\//}"
    if [[ -n "$candidate" && -d "$candidate" ]]; then
        echo "$candidate"
        return 0
    fi
    if [[ -d "$sdk_dir/ndk" ]]; then
        local latest
        latest="$(find "$sdk_dir/ndk" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | sort -V | tail -n 1 || true)"
        if [[ -n "$latest" ]]; then
            echo "$latest"
            return 0
        fi
    fi
    echo "ERROR: Android NDK not found under $sdk_dir/ndk (set NDK_HOME)." >&2
    return 1
}

resolve_ndk_prebuilt() {
    local ndk_dir="$1"
    local prebuilt_root="$ndk_dir/toolchains/llvm/prebuilt"
    if [[ ! -d "$prebuilt_root" ]]; then
        echo "ERROR: NDK LLVM prebuilt directory not found: $prebuilt_root" >&2
        return 1
    fi
    local preferred=""
    if [[ "$IS_WIN_BASH" -eq 1 ]]; then
        preferred="windows-x86_64"
    elif [[ "$UNAME_S" == "Darwin" ]]; then
        preferred="darwin-x86_64"
    else
        if [[ -d "$prebuilt_root/linux-aarch64" && "$(uname -m)" == "aarch64" ]]; then
            preferred="linux-aarch64"
        else
            preferred="linux-x86_64"
        fi
    fi
    if [[ -d "$prebuilt_root/$preferred" ]]; then
        echo "$prebuilt_root/$preferred"
        return 0
    fi
    local first_host
    first_host="$(find "$prebuilt_root" -mindepth 1 -maxdepth 1 -type d 2>/dev/null | head -n 1 || true)"
    if [[ -n "$first_host" ]]; then
        echo "$first_host"
        return 0
    fi
    echo "ERROR: No NDK LLVM host prebuilt directory found under $prebuilt_root" >&2
    return 1
}

write_local_properties_if_missing() {
    local target_dir="$1"
    local sdk_dir="$2"
    [[ -f "$target_dir/local.properties" ]] && return 0
    if [[ "$IS_WIN_BASH" -eq 1 ]]; then
        local escaped="${sdk_dir//:/\\:}"
        escaped="${escaped//\//\\\\}"
        printf 'sdk.dir=%s\n' "$escaped" > "$target_dir/local.properties"
    else
        printf 'sdk.dir=%s\n' "$sdk_dir" > "$target_dir/local.properties"
    fi
}

validate_lok_prebuilt() {
    local cand="$1"
    [[ -d "$cand" ]] || return 1
    [[ -f "$cand/assets/program/fundamentalrc" && -f "$cand/assets/unpack/program/sofficerc" ]] || return 1
    local raw_abi abi so
    IFS=',' read -r -a _abis <<< "$ABI_LIST"
    for raw_abi in "${_abis[@]}"; do
        abi="${raw_abi//[[:space:]]/}"
        [[ -n "$abi" ]] || continue
        for so in "${LOK_REQUIRED_SOS[@]}"; do
            [[ -f "$cand/jniLibs/$abi/$so" ]] || return 1
        done
    done
    return 0
}

USE_FULL_LOK=0
RESOLVED_PREBUILT=""
if (( PREVIEW_ONLY == 0 )); then
    declare -a PREBUILT_CANDIDATES=()
    if [[ -n "$LOK_PREBUILT_ARG" ]]; then
        PREBUILT_CANDIDATES+=("$LOK_PREBUILT_ARG")
    else
        [[ -n "${LIBRE_LOK_PREBUILT_DIR:-}" ]] && PREBUILT_CANDIDATES+=("$LIBRE_LOK_PREBUILT_DIR")
        PREBUILT_CANDIDATES+=("$HOME/.libre-lok-prebuilt/$LOK_PINNED_VERSION")
    fi
    for cand in "${PREBUILT_CANDIDATES[@]}"; do
        if validate_lok_prebuilt "$cand"; then
            USE_FULL_LOK=1
            RESOLVED_PREBUILT="$(cd "$cand" && pwd)"
            break
        fi
    done

    if (( USE_FULL_LOK == 0 )) && [[ "$MODE" == "release" || -n "$LOK_PREBUILT_ARG" ]]; then
        echo "ERROR: Full LibreOfficeKit $LOK_PINNED_VERSION prebuilt not ready for ABIs [$ABI_LIST] (checked: ${PREBUILT_CANDIDATES[*]})." >&2
        echo "  To fetch the pinned 16KB-aligned LibreOfficeKit $LOK_PINNED_VERSION engine (outside Git):" >&2
        echo "    bash scripts/fetch-lok-prebuilt.sh --abi $ABI_LIST" >&2
        echo "  Or, if you intentionally want a read-only preview APK without editing support, pass: --preview-only" >&2
        exit 1
    elif (( USE_FULL_LOK == 0 )); then
        echo "WARN: LibreOfficeKit prebuilt not found; Debug build will package read-only Embedded Preview mode." >&2
    fi
fi

ENGINE_SUMMARY="$( (( USE_FULL_LOK == 1 )) && echo "FULL LibreOfficeKit $LOK_PINNED_VERSION (editable)" || echo "EMBEDDED PREVIEW ONLY (read-only)" )"
echo "==> [1/5] Resolving toolchain and build workspace (mode=$MODE, abi=$ABI_LIST, aab=$BUILD_AAB, engine=$ENGINE_SUMMARY)..."
JAVA_HOME="$(resolve_java_home)"
ANDROID_HOME="$(resolve_android_sdk)"
NDK_HOME="$(resolve_android_ndk "$ANDROID_HOME")"
NDK_PREBUILT="$(resolve_ndk_prebuilt "$NDK_HOME")"
export JAVA_HOME ANDROID_HOME ANDROID_SDK_ROOT="$ANDROID_HOME" NDK_HOME ANDROID_NDK_HOME="$NDK_HOME"

# Auto-stage to native ext4 on Linux shared mounts (/mnt/shared, virtiofs/9p/fuse) or when LIBRE_BUILD_DIR is set
# WORK_DIR stays empty until the folder is accepted: the exit trap deletes build folders inside it.
NEED_STAGING=0
STAGING_DIR=""
if [[ -n "${LIBRE_BUILD_DIR:-}" ]]; then
    NEED_STAGING=1
    STAGING_DIR="$LIBRE_BUILD_DIR"
elif [[ "$UNAME_S" == "Linux" ]]; then
    FS_TYPE="$(df -T "$REPO_ROOT" 2>/dev/null | awk 'NR==2 {print $2}' || true)"
    if [[ "$REPO_ROOT" == /mnt/shared/* || "$FS_TYPE" =~ ^(virtiofs|9p|fuse|fuseblk)$ ]]; then
        NEED_STAGING=1
        if [[ -d "/home/droid" && -w "/home/droid" ]]; then
            STAGING_DIR="/home/droid/libre-build"
        else
            STAGING_DIR="${TMPDIR:-/tmp}/libre-build"
        fi
    fi
fi

if (( NEED_STAGING == 1 )); then
    # Refuse dangerous staging targets so LIBRE_BUILD_DIR can never wipe $HOME, /, or the repo itself (#42).
    WORK_DIR_NORM="${STAGING_DIR%/}"
    if [[ -z "$WORK_DIR_NORM" || "$WORK_DIR_NORM" == "/" || "$WORK_DIR_NORM" == "$HOME" || "$WORK_DIR_NORM" == "$REPO_ROOT" ]]; then
        echo "ERROR: Unsafe LIBRE_BUILD_DIR staging target: '$STAGING_DIR'" >&2
        exit 1
    fi
    if [[ "$WORK_DIR_NORM" == "$REPO_ROOT/"* || "$REPO_ROOT" == "$WORK_DIR_NORM/"* ]]; then
        echo "ERROR: LIBRE_BUILD_DIR ('$STAGING_DIR') must not overlap with repository root ('$REPO_ROOT')." >&2
        exit 1
    fi
    STAGING_MARKER="$WORK_DIR_NORM/.libre_build_staging.marker"
    if [[ -d "$WORK_DIR_NORM" ]]; then
        EXISTING_ENTRY="$(find "$WORK_DIR_NORM" -mindepth 1 -maxdepth 1 2>/dev/null | head -n 1 || true)"
        # The script's own default folder, filled before there was a marker.
        IS_OLD_DEFAULT=0
        if [[ -z "${LIBRE_BUILD_DIR:-}" ]] && grep -q 'rootProject.name = "LibreProject"' "$WORK_DIR_NORM/settings.gradle.kts" 2>/dev/null; then
            IS_OLD_DEFAULT=1
        fi
        if [[ -n "$EXISTING_ENTRY" && ! -f "$STAGING_MARKER" ]] && (( IS_OLD_DEFAULT == 0 )); then
            echo "ERROR: Refusing to overwrite non-empty directory '$WORK_DIR_NORM' without staging marker (.libre_build_staging.marker)." >&2
            exit 1
        fi
    fi
    mkdir -p "$WORK_DIR_NORM"
    # Before copying, so that an interrupted copy is recognized next time.
    printf 'staged-from=%s\n' "$REPO_ROOT" > "$STAGING_MARKER"
    WORK_DIR="$WORK_DIR_NORM"
    if command -v rsync >/dev/null 2>&1; then
        rsync -a --delete \
            --exclude='.git' \
            --exclude='dist-apk' \
            --exclude='.gradle' \
            --exclude='build' \
            --exclude='*/build' \
            --exclude='*/*/build' \
            --exclude='.kotlin' \
            --exclude='*/.kotlin' \
            --exclude='*/*/.kotlin' \
            --exclude='core/lok-engine/src/main/jniLibs' \
            --exclude='core/lok-engine/src/main/assets' \
            --exclude='*.keystore' \
            --exclude='*.jks' \
            --exclude='keystore.properties' \
            --exclude='local.properties' \
            --exclude='.libre_build_staging.marker' \
            "$REPO_ROOT/" "$WORK_DIR/"
    else
        find "$WORK_DIR" -mindepth 1 -maxdepth 1 ! -name 'local.properties' ! -name '.libre_build_staging.marker' -exec rm -rf {} + 2>/dev/null || true
        (cd "$REPO_ROOT" && tar \
            --exclude='./.git' \
            --exclude='./dist-apk' \
            --exclude='./.gradle' \
            --exclude='./build' \
            --exclude='./*/build' \
            --exclude='./*/*/build' \
            --exclude='./.kotlin' \
            --exclude='./*/.kotlin' \
            --exclude='./*/*/.kotlin' \
            --exclude='./core/lok-engine/src/main/jniLibs' \
            --exclude='./core/lok-engine/src/main/assets' \
            --exclude='*.keystore' \
            --exclude='*.jks' \
            --exclude='./keystore.properties' \
            --exclude='./local.properties' \
            -cf - .) | (cd "$WORK_DIR" && tar -xf -)
    fi
    echo "    Staged clean sources on native filesystem: $WORK_DIR"
else
    WORK_DIR="$REPO_ROOT"
fi

write_local_properties_if_missing "$WORK_DIR" "$ANDROID_HOME"

# Optional signing config lookup (never print secrets; auto-removed if temporarily staged)
SIGNING_CANDIDATE=""
if [[ ! -f "$WORK_DIR/keystore.properties" ]]; then
    for cand in \
        "$REPO_ROOT/keystore.properties" \
        "${LIBRE_KEYSTORE_PROPERTIES:-}" \
        "$HOME/.libre-signing/keystore.properties" \
        "/home/droid/.libre-signing/keystore.properties"; do
        if [[ -n "$cand" && -f "$cand" ]]; then
            SIGNING_CANDIDATE="$cand"
            break
        fi
    done
    if [[ -n "$SIGNING_CANDIDATE" ]]; then
        cp "$SIGNING_CANDIDATE" "$WORK_DIR/keystore.properties"
        TEMP_KEYSTORE_PROPS=1
    fi
fi

echo "==> [2/5] Compiling liblok_bridge.so (16KB ELF aligned) and staging native engine..."
NDK_BIN="$NDK_PREBUILT/bin"
STRIP_BIN="$NDK_BIN/llvm-strip"
[[ -x "$NDK_BIN/llvm-strip.exe" ]] && STRIP_BIN="$NDK_BIN/llvm-strip.exe"

CPP_DIR="$WORK_DIR/core/lok-engine/src/main/cpp"
JNI_LIBS_DIR="$WORK_DIR/core/lok-engine/src/main/jniLibs"
UNSTRIPPED_SYM_DIR="$(mktemp -d)"

IFS=',' read -r -a TARGET_ABIS <<< "$ABI_LIST"
for raw_abi in "${TARGET_ABIS[@]}"; do
    abi="${raw_abi//[[:space:]]/}"
    [[ -n "$abi" ]] || continue
    case "$abi" in
        arm64-v8a)
            triple="aarch64-linux-android"
            clang_bin="$NDK_BIN/aarch64-linux-android26-clang++"
            ;;
        x86_64)
            triple="x86_64-linux-android"
            clang_bin="$NDK_BIN/x86_64-linux-android26-clang++"
            ;;
        *)
            echo "ERROR: Unsupported ABI '$abi' (64-bit arm64-v8a / x86_64 only)." >&2
            exit 1
            ;;
    esac

    if [[ ! -f "$clang_bin" ]]; then
        echo "ERROR: NDK clang++ wrapper not found: $clang_bin" >&2
        exit 1
    fi
    sysroot_cpp="$NDK_PREBUILT/sysroot/usr/lib/$triple/libc++_shared.so"
    if [[ ! -f "$sysroot_cpp" ]]; then
        echo "ERROR: NDK libc++_shared.so not found: $sysroot_cpp" >&2
        exit 1
    fi

    abi_out="$JNI_LIBS_DIR/$abi"
    mkdir -p "$abi_out" "$UNSTRIPPED_SYM_DIR/$abi"
    "$clang_bin" \
        -shared -fPIC -std=c++20 -fvisibility=hidden -O2 -g \
        -Wall -Wextra -Wno-unused-parameter \
        -Wl,-soname,liblok_bridge.so \
        -Wl,-z,max-page-size=16384 \
        -Wl,-z,common-page-size=16384 \
        -Wl,--no-undefined \
        -I"$CPP_DIR" \
        "$CPP_DIR/lok_bridge_jni.cpp" \
        -landroid -ljnigraphics -llog -ldl \
        -o "$abi_out/liblok_bridge.so"
    cp "$abi_out/liblok_bridge.so" "$UNSTRIPPED_SYM_DIR/$abi/liblok_bridge.so"
    "$STRIP_BIN" --strip-unneeded "$abi_out/liblok_bridge.so"
    cp "$sysroot_cpp" "$abi_out/libc++_shared.so"

    if (( USE_FULL_LOK == 1 )); then
        for so in "${LOK_REQUIRED_SOS[@]}"; do
            cp -f "$RESOLVED_PREBUILT/jniLibs/$abi/$so" "$abi_out/$so"
        done
    fi
done

if (( USE_FULL_LOK == 1 )); then
    STAGED_ASSETS="$WORK_DIR/core/lok-engine/src/main/assets"
    STAGED_MARKER="$WORK_DIR/core/lok-engine/.staged_lok_assets.marker"
    rm -rf "$STAGED_ASSETS"
    mkdir -p "$STAGED_ASSETS"
    cp -R "$RESOLVED_PREBUILT/assets/." "$STAGED_ASSETS/"
    printf '%s' "$RESOLVED_PREBUILT" > "$STAGED_MARKER"
    echo "    Staged Full LibreOfficeKit $LOK_PINNED_VERSION (.so x ${#LOK_REQUIRED_SOS[@]} per ABI + runtime assets) from: $RESOLVED_PREBUILT"
else
    echo "    Compiled & stripped liblok_bridge.so + libc++_shared.so for: $ABI_LIST (Preview-Only)"
fi

echo "==> [3/5] Running quiet Gradle packaging (log redirected to temp file)..."
if [[ "$IS_WIN_BASH" -eq 0 ]]; then
    chmod +x "$WORK_DIR/gradlew"
fi

declare -a GRADLE_TASKS=()
if [[ "$MODE" == "release" ]]; then
    GRADLE_TASKS+=(":app:assembleRelease")
else
    GRADLE_TASKS+=(":app:assembleDebug")
fi
if (( BUILD_AAB == 1 )); then
    GRADLE_TASKS+=(":app:bundleRelease")
fi

GIT_VERSION_CODE="$(git -C "$REPO_ROOT" rev-list --count HEAD 2>/dev/null | tr -d '\r\n[:space:]' || true)"
[[ -n "$GIT_VERSION_CODE" ]] || GIT_VERSION_CODE="1"
GIT_COMMIT_SHORT="$(git -C "$REPO_ROOT" rev-parse --short HEAD 2>/dev/null | tr -d '\r\n[:space:]' || true)"
[[ -n "$GIT_COMMIT_SHORT" ]] || GIT_COMMIT_SHORT="local"

declare -a GRADLE_ARGS=(
    "${GRADLE_TASKS[@]}"
    "-PskipExternalNativeBuild=true"
    "-PabiList=$ABI_LIST"
    "-PappVersionCode=$GIT_VERSION_CODE"
    "-PappGitCommit=$GIT_COMMIT_SHORT"
    "-Dkotlin.compiler.execution.strategy=in-process"
    "--no-daemon"
    "--console=plain"
)

# Cap JVM heap on constrained RAM Linux VMs (< 8 GiB, e.g., Android AVF 5.6 GiB VM)
if [[ "$UNAME_S" == "Linux" && -r /proc/meminfo ]]; then
    TOTAL_MEM_KB="$(awk '/^MemTotal:/ {print $2}' /proc/meminfo || echo 0)"
    if (( TOTAL_MEM_KB > 0 && TOTAL_MEM_KB < 8000000 )); then
        GRADLE_ARGS+=(
            "-Dorg.gradle.jvmargs=-Xmx3072m -XX:MaxMetaspaceSize=768m -Dfile.encoding=UTF-8"
            "--max-workers=4"
        )
    fi
fi

if ! (cd "$WORK_DIR" && run_gradlew "${GRADLE_ARGS[@]}" >"$BUILD_LOG" 2>&1); then
    BUILD_FAILED=1
    echo "ERROR: Gradle build failed (${GRADLE_TASKS[*]}). Last 80 lines of log:" >&2
    tail -n 80 "$BUILD_LOG" >&2 || true
    exit 1
fi
echo "    Gradle succeeded: ${GRADLE_TASKS[*]}"

echo "==> [4/5] Verifying 16KB ELF alignment, signature, and collecting artifact into dist-apk/..."
APK_OUT_DIR="$WORK_DIR/app/build/outputs/apk/$MODE"
BUILT_APK=""
APK_UNSIGNED=0
if [[ "$MODE" == "release" ]]; then
    if [[ -f "$APK_OUT_DIR/app-release.apk" ]]; then
        BUILT_APK="$APK_OUT_DIR/app-release.apk"
    elif [[ -f "$APK_OUT_DIR/app-release-unsigned.apk" ]]; then
        BUILT_APK="$APK_OUT_DIR/app-release-unsigned.apk"
        APK_UNSIGNED=1
    fi
else
    if [[ -f "$APK_OUT_DIR/app-debug.apk" ]]; then
        BUILT_APK="$APK_OUT_DIR/app-debug.apk"
    fi
fi

if [[ -z "$BUILT_APK" || ! -f "$BUILT_APK" ]]; then
    echo "ERROR: Expected APK not found in $APK_OUT_DIR" >&2
    exit 1
fi

declare -a VERIFY_TARGETS=("$BUILT_APK")
BUILT_AAB="$WORK_DIR/app/build/outputs/bundle/release/app-release.aab"
if (( BUILD_AAB == 1 )); then
    if [[ ! -f "$BUILT_AAB" ]]; then
        echo "ERROR: Expected AAB not found: $BUILT_AAB" >&2
        exit 1
    fi
    VERIFY_TARGETS+=("$BUILT_AAB")
fi

LIBRE_ALLOWED_ABIS="$ABI_LIST" bash "$WORK_DIR/scripts/verify_16kb_elf_alignment.sh" "${VERIFY_TARGETS[@]}" | grep -E '^(PASS:|FAIL:)'

if (( USE_FULL_LOK == 1 )); then
    for vt in "${VERIFY_TARGETS[@]}"; do
        vt_entries="$(unzip -l "$vt")"
        for raw_abi in "${TARGET_ABIS[@]}"; do
            abi="${raw_abi//[[:space:]]/}"
            [[ -n "$abi" ]] || continue
            if ! grep -Fq "lib/$abi/liblo-native-code.so" <<< "$vt_entries"; then
                echo "FAIL: Missing lib/$abi/liblo-native-code.so in $vt" >&2
                exit 1
            fi
        done
        if ! grep -Fq "assets/program/fundamentalrc" <<< "$vt_entries" || ! grep -Fq "assets/unpack/program/sofficerc" <<< "$vt_entries"; then
            echo "FAIL: Missing LibreOffice runtime assets in $vt" >&2
            exit 1
        fi
    done
    echo "    PASS: Verified Full LibreOfficeKit $LOK_PINNED_VERSION engine + runtime assets packaged"
fi

if (( APK_UNSIGNED == 0 )); then
    APKSIGNER_JAR="$(find "$ANDROID_HOME/build-tools" -name 'apksigner.jar' -type f 2>/dev/null | sort -V | tail -n 1 || true)"
    if [[ -n "$APKSIGNER_JAR" ]]; then
        "$JAVA_HOME/bin/java" -jar "$APKSIGNER_JAR" verify --verbose "$BUILT_APK" >/dev/null
        echo "    PASS: APK v2 signature verified via apksigner.jar"
    fi
else
    echo "    INFO: Unsigned release APK (place keystore.properties to enable automatic v2 signing)."
fi

APP_VERSION="$(sed -n 's/^[[:space:]]*versionName[[:space:]]*=[[:space:]]*"\([^"]*\)".*/\1/p' "$WORK_DIR/app/build.gradle.kts" | tr -d '\r' | head -n 1)"
[[ -n "$APP_VERSION" ]] || APP_VERSION="1.0.0"

ABI_TAG=""
[[ "$ABI_LIST" == "arm64-v8a" ]] && ABI_TAG="-arm64"
[[ "$ABI_LIST" == "x86_64" ]] && ABI_TAG="-x86_64"
PREVIEW_TAG=""
(( USE_FULL_LOK == 0 )) && PREVIEW_TAG="-preview"
SUFFIX="${MODE}${PREVIEW_TAG}"
(( APK_UNSIGNED == 1 )) && SUFFIX="release${PREVIEW_TAG}-unsigned"

DIST_DIR="$REPO_ROOT/dist-apk"
mkdir -p "$DIST_DIR"

BUILD_STAMP="$(date +%Y%m%d-%H%M%S)"
GIT_SHORT="$(git -C "$REPO_ROOT" rev-parse --short HEAD 2>/dev/null | tr -d '\r\n[:space:]' || true)"
BUILD_TAG="$BUILD_STAMP"
[[ -n "$GIT_SHORT" ]] && BUILD_TAG="${BUILD_STAMP}-${GIT_SHORT}"

publish_dist_artifact() {
    local src="$1"
    local dist_dir="$2"
    local variant_glob_prefix="$3"
    local ext="$4"
    local final_path="$5"
    local tmp_path="${final_path}.tmp.$$"

    # Stage via dd (pure read/write — avoids GNU cp/cat copy_file_range/FICLONE which crashes
    # Android AVF crosvm virtiofs on same-fs copies), flush, remove stale artifacts of the same
    # variant, then atomically rename to a unique filename so MediaStore never serves stale size cache.
    DIST_TMP_FILE="$tmp_path"
    rm -f "$tmp_path"
    dd if="$src" of="$tmp_path" bs=4M status=none
    if command -v sync >/dev/null 2>&1; then
        sync "$tmp_path" 2>/dev/null || sync || true
    fi
    find "$dist_dir" -maxdepth 1 -type f \( \
        -name "${variant_glob_prefix}.${ext}" -o \
        -name "${variant_glob_prefix}-[0-9]*.${ext}" \
    \) ! -path "$final_path" -delete 2>/dev/null || true
    mv -f "$tmp_path" "$final_path"
    DIST_TMP_FILE=""
    if command -v sync >/dev/null 2>&1; then
        sync "$final_path" "$dist_dir" 2>/dev/null || sync || true
    fi
}

APK_VARIANT_PREFIX="LibreProject-*-android${ABI_TAG}-${SUFFIX}"
FINAL_APK="$DIST_DIR/LibreProject-${APP_VERSION}-android${ABI_TAG}-${SUFFIX}-${BUILD_TAG}.apk"
publish_dist_artifact "$BUILT_APK" "$DIST_DIR" "$APK_VARIANT_PREFIX" "apk" "$FINAL_APK"

FINAL_AAB=""
if (( BUILD_AAB == 1 )); then
    AAB_SIGN_SUFFIX=""
    (( APK_UNSIGNED == 1 )) && AAB_SIGN_SUFFIX="-unsigned"
    AAB_VARIANT_PREFIX="LibreProject-*-android${ABI_TAG}-release${PREVIEW_TAG}${AAB_SIGN_SUFFIX}"
    FINAL_AAB="$DIST_DIR/LibreProject-${APP_VERSION}-android${ABI_TAG}-release${PREVIEW_TAG}${AAB_SIGN_SUFFIX}-${BUILD_TAG}.aab"
    publish_dist_artifact "$BUILT_AAB" "$DIST_DIR" "$AAB_VARIANT_PREFIX" "aab" "$FINAL_AAB"
fi

# Preserve R8 mapping.txt and unstripped native symbols before wiping build caches (G3).
SYMBOLS_OUT_DIR=""
if [[ "$MODE" == "release" ]]; then
    SYMBOLS_OUT_DIR="$DIST_DIR/symbols/${APP_VERSION}-${BUILD_TAG}"
    mkdir -p "$SYMBOLS_OUT_DIR"
    R8_MAPPING="$WORK_DIR/app/build/outputs/mapping/release/mapping.txt"
    if [[ -f "$R8_MAPPING" ]]; then
        dd if="$R8_MAPPING" of="$SYMBOLS_OUT_DIR/mapping.txt" bs=4M status=none
    fi
    if [[ -d "${UNSTRIPPED_SYM_DIR:-}" ]]; then
        for sym_abi_dir in "$UNSTRIPPED_SYM_DIR"/*; do
            [[ -d "$sym_abi_dir" ]] || continue
            abi_name="$(basename "$sym_abi_dir")"
            mkdir -p "$SYMBOLS_OUT_DIR/$abi_name"
            if [[ -f "$sym_abi_dir/liblok_bridge.so" ]]; then
                dd if="$sym_abi_dir/liblok_bridge.so" of="$SYMBOLS_OUT_DIR/$abi_name/liblok_bridge.so" bs=4M status=none
            fi
        done
    fi
    printf 'versionName=%s\nversionCode=%s\ngitCommit=%s\nabis=%s\n' \
        "$APP_VERSION" "$GIT_VERSION_CODE" "$GIT_COMMIT_SHORT" "$ABI_LIST" \
        > "$SYMBOLS_OUT_DIR/build-info.properties"
fi
[[ -n "${UNSTRIPPED_SYM_DIR:-}" && -d "${UNSTRIPPED_SYM_DIR:-}" ]] && rm -rf "$UNSTRIPPED_SYM_DIR" 2>/dev/null || true

APK_BYTES="$(wc -c < "$FINAL_APK" | tr -d '[:space:]')"
APK_MB="$(awk -v b="$APK_BYTES" 'BEGIN { printf "%.2f", b / 1048576 }')"
APK_SHA256=""
if command -v sha256sum >/dev/null 2>&1; then
    APK_SHA256="$(sha256sum "$FINAL_APK" | awk '{print $1}')"
elif command -v shasum >/dev/null 2>&1; then
    APK_SHA256="$(shasum -a 256 "$FINAL_APK" | awk '{print $1}')"
fi

echo "==> [5/5] Stopping Gradle daemons and cleaning build intermediates..."
SIZE_BEFORE_KB="$(dir_size_kb "$WORK_DIR")"
(cd "$WORK_DIR" && run_gradlew --stop >/dev/null 2>&1) || true
sleep 1
if (( KEEP_CACHE == 0 )); then
    remove_build_caches "$WORK_DIR"
fi
CLEANUP_DONE=1
SIZE_AFTER_KB="$(dir_size_kb "$WORK_DIR")"
FREED_MB="$(awk -v a="$SIZE_BEFORE_KB" -v b="$SIZE_AFTER_KB" 'BEGIN { d = a - b; if (d < 0) d = 0; printf "%.1f", d / 1024 }')"
AFTER_MB="$(awk -v b="$SIZE_AFTER_KB" 'BEGIN { printf "%.1f", b / 1024 }')"
DISK_FREE="$(df -h "$WORK_DIR" 2>/dev/null | awk 'NR==2 {print $4 " free (" $5 " used)"}' || echo "n/a")"

echo ""
echo "=== Build Summary ==="
echo "  Engine     : $ENGINE_SUMMARY"
echo "  APK        : $FINAL_APK ($APK_MB MB / $APK_BYTES bytes)"
[[ -n "$APK_SHA256" ]] && echo "  SHA-256    : $APK_SHA256"
if [[ -n "$FINAL_AAB" ]]; then
    AAB_BYTES="$(wc -c < "$FINAL_AAB" | tr -d '[:space:]')"
    AAB_MB="$(awk -v b="$AAB_BYTES" 'BEGIN { printf "%.2f", b / 1048576 }')"
    echo "  AAB        : $FINAL_AAB ($AAB_MB MB / $AAB_BYTES bytes)"
fi
[[ -n "${SYMBOLS_OUT_DIR:-}" ]] && echo "  Symbols    : $SYMBOLS_OUT_DIR"
echo "  Cache Clean: $( (( KEEP_CACHE == 0 )) && echo "freed ${FREED_MB} MB (work dir now ${AFTER_MB} MB)" || echo "skipped (--keep-cache)" )"
echo "  Disk Space : $DISK_FREE"
