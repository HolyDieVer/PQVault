#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
bash scripts/build-android-native.sh
cargo build --locked -p pqvault-ffi
task_root="$PWD"
cd android
extra=()
if [[ "$(uname -m)" == "aarch64" ]]; then
    extra+=("-Pandroid.aapt2FromMavenOverride=$task_root/scripts/aapt2" "-Pandroid.builder.sdkDownload=false")
fi
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:compileDebugAndroidTestKotlin "${extra[@]}" --console=plain
