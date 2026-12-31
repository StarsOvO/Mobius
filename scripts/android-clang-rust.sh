#!/bin/sh
# Host clang wrapper used for Rust's aarch64-linux-android target. It supplies
# the target triple, NDK sysroot and compiler-rt that the NDK's x86_64 clang
# would normally provide.
set -eu
NDK="${ANDROID_NDK_HOME:?ANDROID_NDK_HOME must point at the NDK root}"
HOST_LLVM="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
SYSROOT="$HOST_LLVM/sysroot"
CLANG="${HOST_CLANG:-$(command -v clang)}"
RESOURCE_DIR="$(find "$HOST_LLVM/lib/clang" -mindepth 1 -maxdepth 1 -type d | sort | tail -n 1)"
[ -n "$RESOURCE_DIR" ] || { echo "no clang resource directory in $HOST_LLVM" >&2; exit 1; }

compile=0
have_target=0
have_sysroot=0
for arg in "$@"; do
    [ "$arg" = "-c" ] && compile=1
    case "$arg" in
        --target=*) have_target=1 ;;
        --sysroot=*) have_sysroot=1 ;;
    esac
done

set -- "$@" -resource-dir="$RESOURCE_DIR"
[ "$have_target" = 1 ] || set -- "$@" --target=aarch64-linux-android25
[ "$have_sysroot" = 1 ] || set -- "$@" --sysroot="$SYSROOT"
[ "$compile" = 1 ] || set -- "$@" -rtlib=compiler-rt

exec "$CLANG" "$@"
