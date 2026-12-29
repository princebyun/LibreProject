#!/usr/bin/env bash
# Android 15+ Mandatory 16KB ELF Page Alignment Verification Wrapper (ARCHITECTURE.md Section 7.5)
# Delegates to the single source of truth in scripts/Verify16KbElfAlignment.java (#61).
#
# Usage:
#   ./scripts/verify_16kb_elf_alignment.sh                            # Verifies build config & built .so/APK/AAB artifacts
#   ./scripts/verify_16kb_elf_alignment.sh [--expect-full-lok] a.apk  # Inspects explicit APK/AAB/.so/dir targets

set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
VERIFIER_JAVA="$ROOT_DIR/scripts/Verify16KbElfAlignment.java"

JAVA_BIN=""
if [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/java" ]]; then
    JAVA_BIN="$JAVA_HOME/bin/java"
elif [[ -n "${JAVA_HOME:-}" && -x "$JAVA_HOME/bin/java.exe" ]]; then
    JAVA_BIN="$JAVA_HOME/bin/java.exe"
elif command -v java >/dev/null 2>&1; then
    JAVA_BIN="$(command -v java)"
else
    echo "FAIL: java not found (set JAVA_HOME or install JDK 17+)." >&2
    exit 1
fi

to_jvm_path() {
    local p="$1"
    if [[ "$JAVA_BIN" == *.exe ]] && command -v cygpath >/dev/null 2>&1; then
        cygpath -w "$p"
    else
        printf '%s' "$p"
    fi
}

declare -a JVM_ARGS=("$(to_jvm_path "$VERIFIER_JAVA")" "--root" "$(to_jvm_path "$ROOT_DIR")")
for arg in "$@"; do
    if [[ "$arg" == --* ]]; then
        JVM_ARGS+=("$arg")
    elif [[ -e "$arg" ]]; then
        JVM_ARGS+=("$(to_jvm_path "$arg")")
    else
        JVM_ARGS+=("$arg")
    fi
done

exec "$JAVA_BIN" "${JVM_ARGS[@]}"
