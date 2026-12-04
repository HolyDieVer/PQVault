#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
task_root="$PWD"
if [[ "$(uname -m)" == "aarch64" ]]; then
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$task_root/scripts/android-linker.sh"
else
    : "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK r27d}"
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
fi
rustup target add aarch64-linux-android
cargo build --locked --release --target aarch64-linux-android -p pqvault-ffi
mkdir -p android/app/src/main/jniLibs/arm64-v8a
cp target/aarch64-linux-android/release/libpqvault_ffi.so android/app/src/main/jniLibs/arm64-v8a/
