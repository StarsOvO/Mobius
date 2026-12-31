#!/usr/bin/env bash
# Build the bundled NekoZygisk engine for the Android ABIs Mobius ships and
# stage the immutable asset set consumed by apd's rust-embed declaration.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
NDK_VERSION="${NDK_VERSION:-29.0.14206865}"
NDK_PATH="${NDK_PATH:-$ANDROID_HOME/ndk/$NDK_VERSION}"
API_LEVEL="${API_LEVEL:-25}"
BUILD_TYPE="${BUILD_TYPE:-release}"
ARCHS="${ARCHS:-arm64-v8a armeabi-v7a}"

if [[ ! -d "$NDK_PATH" ]]; then
    echo "Android NDK not found at $NDK_PATH" >&2
    exit 1
fi

# Google ships the NDK's host tools for x86_64 only. If they cannot run on
# this host (for example an aarch64 phone), drive the sysroot with host clang.
HOST_LLVM="$NDK_PATH/toolchains/llvm/prebuilt/linux-x86_64"
MAKE_ARGS=(
    BUILD_TYPE="$BUILD_TYPE"
    ARCHS="$ARCHS"
    API_LEVEL="$API_LEVEL"
    NDK_PATH="$NDK_PATH"
)
if ! "$HOST_LLVM/bin/clang" --version >/dev/null 2>&1; then
    if ! command -v clang >/dev/null 2>&1; then
        echo "NDK host clang is unusable and no host clang is installed" >&2
        exit 1
    fi
    export ANDROID_NDK_HOME="$NDK_PATH"
    MAKE_ARGS+=(
        TOOLCHAIN=/usr
        SYSROOT="$HOST_LLVM/sysroot"
        CC="$ROOT/scripts/android-clang-fallback.sh"
        AR="$(command -v llvm-ar)"
        STRIP="$(command -v llvm-strip)"
    )
fi

make -C "$ROOT/apd/nekozygisk_engine" "${MAKE_ARGS[@]}"

STAGE="$ROOT/apd/nekozygisk_engine/build/stage/$BUILD_TYPE"
TMP="$(mktemp -d "$ROOT/apd/.nekozygisk-assets.XXXXXX")"
trap 'rm -rf "$TMP"' EXIT

python3 "$ROOT/apd/nekozygisk_engine/package.py" \
    --stage "$STAGE" \
    --assets "$TMP" \
    --target aarch64

mkdir -p "$ROOT/apd/nekozygisk_assets"
find "$ROOT/apd/nekozygisk_assets" -mindepth 1 -maxdepth 1 ! -name README.md -exec rm -rf {} +
cp -a "$TMP/nekozygisk/." "$ROOT/apd/nekozygisk_assets/"
echo "Staged NekoZygisk engine assets into apd/nekozygisk_assets"
