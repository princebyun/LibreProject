#!/usr/bin/env bash
# LibreProject Pinned LibreOfficeKit 26.2.7.3 Android Prebuilt Fetcher (Linux / ARM64 VM / macOS / Git Bash)
#
# Downloads official open-source (MPL 2.0) LibreOffice 26.2.7.3 Android APKs from F-Droid,
# verifies pinned SHA-256 checksums, extracts liblo-native-code.so + 12 NSS shared libraries +
# LibreOffice runtime assets (program/, share/, unpack/), verifies Android 15+ 16KB ELF PT_LOAD
# alignment on every .so, and stores them OUTSIDE the Git repository.
#
# Usage:
#   bash scripts/fetch-lok-prebuilt.sh [--abi arm64-v8a] [--out <dir>] [--local-arm64-apk <path>] [--local-x86_64-apk <path>] [--force]

set -euo pipefail

LOK_VERSION="26.2.7.3"
LOK_BUILD_ID="08dfbf04dcac895fc3a8d30dbf5a00de1b9dda5e"
LOK_GIT_TAG="libreoffice-26.2.7.3"

ARM64_URL="https://f-droid.org/repo/org.documentfoundation.libreoffice_135.apk"
ARM64_SHA256="e921bfb14170824572eb1e33643538803681226427948c245084f5e6356c3775"
X86_64_URL="https://f-droid.org/repo/org.documentfoundation.libreoffice_133.apk"
X86_64_SHA256="4c1162398ce8d96ff9dad91165945892f7f57428f3a59a08085d9dd39c125469"

REQUIRED_SO_NAMES=(
    liblo-native-code.so
    libfreebl3.so
    libnspr4.so
    libnss3.so
    libnssckbi.so
    libnssdbm3.so
    libnssutil3.so
    libplc4.so
    libplds4.so
    libsmime3.so
    libsoftokn3.so
    libsqlite3.so
    libssl3.so
)

ABI_LIST="arm64-v8a"
OUT_DIR=""
LOCAL_ARM64_APK=""
LOCAL_X86_64_APK=""
FORCE=0

while [[ $# -gt 0 ]]; do
    case "$1" in
        --abi) ABI_LIST="$2"; shift 2 ;;
        --out) OUT_DIR="$2"; shift 2 ;;
        --local-arm64-apk) LOCAL_ARM64_APK="$2"; shift 2 ;;
        --local-x86_64-apk) LOCAL_X86_64_APK="$2"; shift 2 ;;
        --force) FORCE=1; shift ;;
        -h|--help) sed -n '2,12p' "${BASH_SOURCE[0]}"; exit 0 ;;
        *) echo "ERROR: Unknown argument: $1" >&2; exit 1 ;;
    esac
done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

if [[ -z "$OUT_DIR" ]]; then
    if [[ -n "${LIBRE_LOK_PREBUILT_DIR:-}" ]]; then
        OUT_DIR="$LIBRE_LOK_PREBUILT_DIR"
    else
        OUT_DIR="$HOME/.libre-lok-prebuilt/$LOK_VERSION"
    fi
fi

sha256_file() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    else
        shasum -a 256 "$1" | awk '{print $1}'
    fi
}

TMP_DIR="$(mktemp -d)"
cleanup() { rm -rf "$TMP_DIR"; }
trap cleanup EXIT

mkdir -p "$OUT_DIR"
ASSETS_DIR="$OUT_DIR/assets"
ASSETS_EXTRACTED=0

IFS=',' read -r -a TARGET_ABIS <<< "$ABI_LIST"
for raw_abi in "${TARGET_ABIS[@]}"; do
    abi="${raw_abi//[[:space:]]/}"
    [[ -n "$abi" ]] || continue

    case "$abi" in
        arm64-v8a)
            url="$ARM64_URL"
            expected_sha="$ARM64_SHA256"
            local_apk="$LOCAL_ARM64_APK"
            ;;
        x86_64)
            url="$X86_64_URL"
            expected_sha="$X86_64_SHA256"
            local_apk="$LOCAL_X86_64_APK"
            ;;
        *)
            echo "ERROR: Unsupported ABI '$abi' (supported: arm64-v8a, x86_64)" >&2
            exit 1
            ;;
    esac

    jni_abi_dir="$OUT_DIR/jniLibs/$abi"
    already_present=1
    if (( FORCE == 1 )) || [[ ! -f "$ASSETS_DIR/program/fundamentalrc" ]]; then
        already_present=0
    else
        for so in "${REQUIRED_SO_NAMES[@]}"; do
            [[ -f "$jni_abi_dir/$so" ]] || { already_present=0; break; }
        done
    fi

    if (( already_present == 1 )); then
        echo "==> [$abi] Already cached at $jni_abi_dir (verifying 16KB ELF alignment)..."
        bash "$REPO_ROOT/scripts/verify_16kb_elf_alignment.sh" "$jni_abi_dir" | grep -E '^(PASS:|FAIL:)'
        ASSETS_EXTRACTED=1
        continue
    fi

    if [[ -n "$local_apk" ]]; then
        [[ -f "$local_apk" ]] || { echo "ERROR: Local APK not found: $local_apk" >&2; exit 1; }
        apk_path="$local_apk"
    else
        apk_path="$TMP_DIR/lo_${LOK_VERSION}_${abi}.apk"
        echo "==> [$abi] Downloading LibreOffice $LOK_VERSION from $url..."
        curl -fL --retry 3 "$url" -o "$apk_path"
    fi

    actual_sha="$(sha256_file "$apk_path" | tr '[:upper:]' '[:lower:]')"
    if [[ "$actual_sha" != "$expected_sha" ]]; then
        echo "ERROR: SHA-256 mismatch for $abi APK (expected $expected_sha, got $actual_sha)" >&2
        exit 1
    fi
    echo "    PASS: Verified SHA-256 ($actual_sha)"

    mkdir -p "$jni_abi_dir"
    echo "==> [$abi] Extracting liblo-native-code.so + 12 NSS libraries..."
    for so in "${REQUIRED_SO_NAMES[@]}"; do
        unzip -qq -o -j "$apk_path" "lib/$abi/$so" -d "$jni_abi_dir"
    done
    bash "$REPO_ROOT/scripts/verify_16kb_elf_alignment.sh" "$jni_abi_dir" | grep -E '^(PASS:|FAIL:)'

    if (( ASSETS_EXTRACTED == 0 || FORCE == 1 )); then
        echo "==> Extracting LibreOffice $LOK_VERSION runtime assets (program/, share/, unpack/)..."
        rm -rf "$ASSETS_DIR"
        mkdir -p "$TMP_DIR/assets_extract"
        unzip -qq -o "$apk_path" 'assets/*' -x 'assets/dexopt/*' -d "$TMP_DIR/assets_extract"
        mv "$TMP_DIR/assets_extract/assets" "$ASSETS_DIR"
        if [[ -f "$ASSETS_DIR/unpack/etc/fonts/fonts.conf" ]]; then
            sed -i.bak 's|/data/data/org\.documentfoundation\.libreoffice/fontconfig|/data/data/@@APPLICATION_ID@@/fontconfig|g' "$ASSETS_DIR/unpack/etc/fonts/fonts.conf"
            rm -f "$ASSETS_DIR/unpack/etc/fonts/fonts.conf.bak"
        fi
        ASSETS_EXTRACTED=1
        echo "    PASS: Extracted LibreOffice runtime assets into $ASSETS_DIR"
    fi
done

cat > "$OUT_DIR/THIRD_PARTY_LOK_NOTICE.txt" <<EOF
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
EOF
if [[ -d "$ASSETS_DIR/program" ]]; then
    cp -f "$OUT_DIR/THIRD_PARTY_LOK_NOTICE.txt" "$ASSETS_DIR/program/THIRD_PARTY_LOK_NOTICE.txt"
fi

PRESENT_ABIS="$(find "$OUT_DIR/jniLibs" -mindepth 1 -maxdepth 1 -type d -exec basename {} \; | sort | paste -sd, -)"
cat > "$OUT_DIR/lok-prebuilt-manifest.properties" <<EOF
version=$LOK_VERSION
gitTag=$LOK_GIT_TAG
buildId=$LOK_BUILD_ID
abis=$PRESENT_ABIS
source=https://f-droid.org/repo/org.documentfoundation.libreoffice
license=MPL-2.0
EOF

TOTAL_MB="$(du -sm "$OUT_DIR" | awk '{print $1}')"
echo ""
echo "=== LibreOfficeKit Prebuilt Ready ==="
echo "  Version   : LibreOffice $LOK_VERSION ($LOK_GIT_TAG)"
echo "  ABIs      : $PRESENT_ABIS"
echo "  Cache Dir : $OUT_DIR (~${TOTAL_MB} MB)"
echo "  Next Step : bash scripts/build-android-apk.sh --release --abi $ABI_LIST"
