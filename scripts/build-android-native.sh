#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
task_root="$PWD"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$task_root/.tools/ndk/android-ndk-r27d}"
if [[ ! -d "$ANDROID_NDK_HOME" ]]; then
    export ANDROID_NDK_HOME="$task_root/.tools/unpacked/android-ndk-r27d-linux/android-ndk-r27d"
fi
grep -qx 'Pkg.Revision = 27.3.13750724' "$ANDROID_NDK_HOME/source.properties"
for spec in \
    aarch64-linux-android:arm64-v8a:aarch64-linux-android26 \
    armv7-linux-androideabi:armeabi-v7a:armv7a-linux-androideabi26 \
    i686-linux-android:x86:i686-linux-android26 \
    x86_64-linux-android:x86_64:x86_64-linux-android26; do
    IFS=: read -r target abi compiler <<< "$spec"
    export ANDROID_CLANG_TARGET="$compiler"
    linker="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/$compiler-clang"
    if [[ "$(uname -m)" == "aarch64" ]]; then
        linker="$task_root/scripts/android-linker.sh"
    fi
    variable="CARGO_TARGET_${target^^}_LINKER"
    export "${variable//-/_}=$linker"
    rustup target add "$target"
    cargo build --locked --release --target "$target" -p pqvault-ffi
    mkdir -p "android/app/src/main/jniLibs/$abi"
    cp "target/$target/release/libpqvault_ffi.so" "android/app/src/main/jniLibs/$abi/"
done
