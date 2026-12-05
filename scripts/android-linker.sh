#!/usr/bin/env bash
set -euo pipefail
task_root="$(cd "$(dirname "$0")/.." && pwd)"
ndk_root="${ANDROID_NDK_HOME:-$task_root/.tools/ndk/android-ndk-r27d}"
if [[ ! -d "$ndk_root" ]]; then
    ndk_root="$task_root/.tools/unpacked/android-ndk-r27d-linux/android-ndk-r27d"
fi
prebuilt="$ndk_root/toolchains/llvm/prebuilt/linux-x86_64"
resource="$prebuilt/lib/clang/18"
if [[ ! -d "$prebuilt/sysroot" || ! -d "$resource" ]]; then
    echo "NDK r27d sysroot/runtime not found; set ANDROID_NDK_HOME." >&2
    exit 1
fi
exec clang --target="${ANDROID_CLANG_TARGET:-aarch64-linux-android26}" --sysroot="$prebuilt/sysroot" \
    -resource-dir="$resource" -fuse-ld=lld -Wl,-z,max-page-size=16384 "$@"
