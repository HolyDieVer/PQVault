#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
bash scripts/build-android-native.sh
cargo build --locked --release -p pqvault-ffi
task_root="$PWD"
cd android
extra=("-Ppqvault.nativeLibraryDir=$task_root/target/release")
if [[ "$(uname -m)" == "aarch64" ]]; then
    extra+=("-Pandroid.aapt2FromMavenOverride=$task_root/scripts/aapt2" "-Pandroid.builder.sdkDownload=false")
fi
./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest :app:assembleDebug :app:assembleRelease :app:compileDebugAndroidTestKotlin "${extra[@]}" --console=plain
python3 -m unittest discover -s "$task_root/tests" -p 'test_verify_r8_apk.py' -v
for abi in arm64-v8a armeabi-v7a x86 x86_64 universal; do
    abis=("$abi")
    if [[ "$abi" == "universal" ]]; then abis=(arm64-v8a armeabi-v7a x86 x86_64); fi
    apk="$task_root/android/app/build/outputs/apk/release/app-$abi-release.apk"
    python3 "$task_root/scripts/verify-r8-apk.py" "$apk" --abis "${abis[@]}" \
        --mapping "$task_root/android/app/build/outputs/mapping/release/mapping.txt" --self-test
    printf '%s\n' "Optimized prototype APK: $apk"
done
