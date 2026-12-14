#!/usr/bin/env bash
# Android 15+ Mandatory 16KB ELF Page Alignment CI Verification Script (ARCHITECTURE.md Section 7.5)
# Usage:
#   ./scripts/verify_16kb_elf_alignment.sh                  # Verifies native build config & any built .so artifacts
#   ./scripts/verify_16kb_elf_alignment.sh path/to/app.apk  # Also inspects every .so inside an APK or AAB
#   ./scripts/verify_16kb_elf_alignment.sh path/to/jniLibs/ # Also inspects every .so inside a directory

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_MK="$ROOT_DIR/core/lok-engine/src/main/cpp/Android.mk"
APPLICATION_MK="$ROOT_DIR/core/lok-engine/src/main/cpp/Application.mk"
APP_CONVENTION="$ROOT_DIR/build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt"
NDK_CONVENTION="$ROOT_DIR/build-logic/convention/src/main/kotlin/AndroidNdkConventionPlugin.kt"

echo "==> [1/2] Checking 16KB ELF build flags, 64-bit ABI policy, and uncompressed JNI packaging..."

if ! grep -q -- "-Wl,-z,max-page-size=16384" "$ANDROID_MK"; then
    echo "FAIL: Missing -Wl,-z,max-page-size=16384 in $ANDROID_MK" >&2
    exit 1
fi

if grep -Eq "armeabi-v7a|(^|[[:space:]])x86([[:space:]]|$)" "$APPLICATION_MK"; then
    echo "FAIL: Unsupported 32-bit ABI found in $APPLICATION_MK (64-bit arm64-v8a / x86_64 only)" >&2
    exit 1
fi

for plugin in "$APP_CONVENTION" "$NDK_CONVENTION"; do
    if ! grep -q "useLegacyPackaging = false" "$plugin"; then
        echo "FAIL: Missing useLegacyPackaging = false in $plugin" >&2
        exit 1
    fi
done

if ! grep -q "abiFilters" "$APP_CONVENTION" || ! grep -q "arm64-v8a" "$APP_CONVENTION" || ! grep -q "x86_64" "$APP_CONVENTION"; then
    echo "FAIL: Missing 64-bit abiFilters (arm64-v8a, x86_64) in $APP_CONVENTION" >&2
    exit 1
fi

echo "PASS: Build configuration enforces -Wl,-z,max-page-size=16384, 64-bit ABIs, and uncompressed jniLibs."

find_readelf() {
    local sdk_root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    if [[ -z "$sdk_root" && -f "$ROOT_DIR/local.properties" ]]; then
        sdk_root="$(sed -n 's/^sdk\.dir=//p' "$ROOT_DIR/local.properties" | tr -d '\r' | sed 's/\\:/:/g; s/\\\\/\//g' | head -n 1 || true)"
    fi
    sdk_root="${sdk_root//\\//}"
    if [[ -n "$sdk_root" && -d "$sdk_root/ndk" ]]; then
        local llvm_readelf
        llvm_readelf="$(find "$sdk_root/ndk" \( -name 'llvm-readelf' -o -name 'llvm-readelf.exe' \) \( -type f -o -type l \) 2>/dev/null | head -n 1 || true)"
        if [[ -n "$llvm_readelf" ]]; then
            echo "$llvm_readelf"
            return 0
        fi
    fi
    if command -v llvm-readelf >/dev/null 2>&1; then
        command -v llvm-readelf
        return 0
    fi
    if command -v llvm-readelf.exe >/dev/null 2>&1; then
        command -v llvm-readelf.exe
        return 0
    fi
    if command -v readelf >/dev/null 2>&1; then
        command -v readelf
        return 0
    fi
    return 1
}

check_so_file() {
    local readelf_bin="$1"
    local so_file="$2"
    local load_lines
    load_lines="$("$readelf_bin" -lW "$so_file" 2>/dev/null | tr -d '\r' | awk '$1 == "LOAD" { print $NF }')"
    if [[ -z "$load_lines" ]]; then
        echo "FAIL: No PT_LOAD segments readable in $so_file" >&2
        return 1
    fi
    local align_hex align_dec
    while IFS= read -r align_hex; do
        [[ -z "$align_hex" ]] && continue
        align_dec=$((align_hex))
        if (( align_dec < 16384 )); then
            echo "FAIL: $so_file has PT_LOAD alignment $align_hex ($align_dec bytes < 16384)" >&2
            return 1
        fi
    done <<< "$load_lines"
    echo "  OK  $so_file (PT_LOAD align >= 0x4000)"
    return 0
}

echo "==> [2/2] Inspecting compiled shared libraries (.so) for 16KB PT_LOAD alignment..."

TMP_EXTRACT_DIR=""
cleanup() {
    if [[ -n "$TMP_EXTRACT_DIR" && -d "$TMP_EXTRACT_DIR" ]]; then
        rm -rf "$TMP_EXTRACT_DIR"
    fi
}
trap cleanup EXIT

declare -a SO_FILES=()

if [[ $# -eq 0 ]]; then
    while IFS= read -r -d '' f; do
        SO_FILES+=("$f")
    done < <(find "$ROOT_DIR/core/lok-engine/build" "$ROOT_DIR/app/build" -type f -name '*.so' -print0 2>/dev/null || true)
else
    ARCHIVE_IDX=0
    for target in "$@"; do
        if [[ -f "$target" && ( "$target" == *.apk || "$target" == *.aab ) ]]; then
            if [[ -z "$TMP_EXTRACT_DIR" ]]; then
                TMP_EXTRACT_DIR="$(mktemp -d)"
            fi
            ARCHIVE_IDX=$((ARCHIVE_IDX + 1))
            extract_dir="$TMP_EXTRACT_DIR/archive_${ARCHIVE_IDX}_$(basename "$target")"
            mkdir -p "$extract_dir"
            unzip -qq "$target" -d "$extract_dir"
            disallowed_so="$(find "$extract_dir" -type f \( -path '*/lib/armeabi-v7a/*.so' -o -path '*/lib/x86/*.so' \) 2>/dev/null || true)"
            if [[ -n "$disallowed_so" ]]; then
                echo "FAIL: Disallowed 32-bit ABI native library found in $target:" >&2
                echo "$disallowed_so" >&2
                exit 1
            fi
            found_in_archive=0
            while IFS= read -r -d '' f; do
                if [[ -n "${LIBRE_ALLOWED_ABIS:-}" ]]; then
                    abi_dir="$(basename "$(dirname "$f")")"
                    case ",${LIBRE_ALLOWED_ABIS}," in
                        *,"${abi_dir}",*) ;;
                        *)
                            echo "FAIL: Unexpected ABI '$abi_dir' in $target (allowed: $LIBRE_ALLOWED_ABIS): $f" >&2
                            exit 1
                            ;;
                    esac
                fi
                SO_FILES+=("$f")
                found_in_archive=$((found_in_archive + 1))
            done < <(find "$extract_dir" -type f -name '*.so' -print0 | sort -z)
            if (( found_in_archive == 0 )); then
                echo "FAIL: No .so libraries found inside $target" >&2
                exit 1
            fi
        elif [[ -f "$target" && "$target" == *.so ]]; then
            SO_FILES+=("$target")
        elif [[ -d "$target" ]]; then
            while IFS= read -r -d '' f; do
                SO_FILES+=("$f")
            done < <(find "$target" -type f -name '*.so' -print0 | sort -z)
        else
            echo "FAIL: Target not found or unsupported: $target" >&2
            exit 1
        fi
    done
fi

if [[ ${#SO_FILES[@]} -eq 0 ]]; then
    echo "INFO: No compiled .so artifacts found to inspect yet (config verification passed)."
    exit 0
fi

READELF_BIN="$(find_readelf || true)"
if [[ -z "$READELF_BIN" ]]; then
    echo "FAIL: Neither llvm-readelf nor readelf found to inspect ${#SO_FILES[@]} shared libraries." >&2
    exit 1
fi

FAILURES=0
for so in "${SO_FILES[@]}"; do
    if ! check_so_file "$READELF_BIN" "$so"; then
        FAILURES=$((FAILURES + 1))
    fi
done

if (( FAILURES > 0 )); then
    echo "FAIL: $FAILURES shared library alignment violation(s) detected." >&2
    exit 1
fi

echo "PASS: Verified ${#SO_FILES[@]} shared library binary(ies) meet Android 15+ 16KB ELF alignment."
