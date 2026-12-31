#!/bin/sh
# Host clang wrapper for Android NDK sysroots.
#
# Google's NDK ships x86_64 host binaries. On an aarch64 host those cannot be
# executed, but the NDK's sysroot and compiler-rt are architecture-independent.
# This wrapper drives the host clang against that sysroot. The --target and
# --sysroot options are supplied by the engine Makefiles.
set -eu
NDK="${ANDROID_NDK_HOME:?ANDROID_NDK_HOME must point at the NDK root}"
HOST_LLVM="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
CLANG="${HOST_CLANG:-$(command -v clang)}"
RESOURCE_DIR="$(find "$HOST_LLVM/lib/clang" -mindepth 1 -maxdepth 1 -type d | sort | tail -n 1)"
[ -n "$RESOURCE_DIR" ] || { echo "no clang resource directory in $HOST_LLVM" >&2; exit 1; }

compile=0
for arg in "$@"; do
    [ "$arg" = "-c" ] && compile=1
done

if [ "$compile" = 1 ]; then
    exec "$CLANG" -resource-dir="$RESOURCE_DIR" "$@"
else
    exec "$CLANG" -resource-dir="$RESOURCE_DIR" -rtlib=compiler-rt "$@"
fi
