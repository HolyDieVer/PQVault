# Development and building

Run from the project root. Tested host: aarch64 Arch Linux ARM in Oma Launcher
under proot; no systemd, Android Studio, Docker or binfmt registration required.

## Rust and JVM

```bash
pacman -S --needed rustup jdk17-openjdk clang lld
rustup toolchain install 1.94.0 --profile minimal --component rustfmt,clippy
bash scripts/check.sh
```

`rust-toolchain.toml` pins Rust 1.94.0; manifests pin direct dependencies and
Cargo.lock pins transitive versions/checksums. `.cargo/config.toml` limits build
concurrency to two jobs and disables HTTP/2 multiplexing after initial TLS resets.
Its Android-target linker flag preserves 16 KiB LOAD alignment on both build hosts.
`check.sh` performs fmt, warnings-denied Clippy, workspace tests and an actual
JVM/JNI smoke test, including PQC sharing with public synthetic NIST fixtures.

## ARM host Android build

Google's Linux SDK/NDK binaries are x86_64. Use the real NDK Android sysroot with
native ARM Clang/lld for Rust, and QEMU for the official AAPT2 executable.

```bash
pacman -S --needed qemu-user android-tools
python3 scripts/bootstrap-android-tools.py
python3 scripts/bootstrap-x86-loader.py
bash scripts/build-apk.sh
```

Google inputs are pinned SDK 35/build-tools35.0.0/NDK r27d and checked against
official repository archive hashes before extraction. ARM platform-tools points
to the actual signed Arch android-tools package. SDK license acceptance is not
fabricated by these scripts. Read and comply with the build-input licenses;
NOTICE/license files remain in the archives.

QEMU uses exact official Arch x86_64 glibc/libgcc packages. Detached signatures
are verified by the installed Arch keyring before extraction under ignored
`.tools/x86_64`; they never replace ARM system libraries. The loader runs
explicitly because proot otherwise selects the wrong interpreter. `-U LD_PRELOAD`
removes the launcher's ARM preload from the guest environment. AGP requires its
AAPT2 override path to end in `aapt2`; `scripts/aapt2` is the corresponding link.
No systemd, kernel/binfmt setup or background service is required.

The native script installs Rust Android targets and builds `libpqvault_ffi.so`
for aarch64/armv7/i686/x86_64, then copies them into matching directories under
`android/app/src/main/jniLibs/`. LOAD segments use 16 KiB alignment.
Optimized universal APK: `android/app/build/outputs/apk/release/app-universal-release.apk`.
The same directory contains `app-{arm64-v8a,armeabi-v7a,x86,x86_64}-release.apk`.
Debug universal output: `android/app/build/outputs/apk/debug/app-universal-debug.apk`.

`build-apk.sh` builds all four Android release native libraries and a host
`cargo build --locked --release -p pqvault-ffi`, then runs Kotlin/JNI JVM unit tests for both
debug/release classpaths, builds debug and R8/resource-shrunk release APKs, compiles
debug instrumentation source and verifies optimized DEX JNI/factory/wipe contracts.
The test-only `-Ppqvault.nativeLibraryDir=/absolute/project/target/release` selects
optimized host JNI from the same Rust source/defaults; the Gradle default remains
`target/debug`. This avoids slow unoptimized host KDF/PQC tests without changing
production crypto or parameter costs. `check.sh` retains its debug-host JNI gate.
`PqcTestVaultNative` belongs only to `src/sharedTest` in test/androidTest source sets;
the verifier rejects its presence in application DEX/mapping.
The verifier checks each release APK's exact ABI set, ELF architecture/alignment
and 17 exact JNI signatures/exports,13 live byte-array wipe methods and license/icons.
Six semantic contract regressions run alongside self-checks rejecting 16 malformed
ELF cases and 10 damaged in-memory DEX copies, including missing new unlock,
wrong key-unlock signature and removed package-password wiping. Disabled biometric
JNI/feature keeps and their obsolete wipe contracts are retired; all current
PQC/lease/secret/clipboard/saver paths remain checked. It does not install
the APK or execute device tests. Both variants use the current build host's
development signer; updates across different build-host keys are not supported.
This is not a production release key. See [R8.md](R8.md).

## Ordinary Linux x86_64 host

Install JDK17 and official SDK platform35/build-tools35/NDK r27d through your
normal SDK workflow. Set `ANDROID_HOME`/`ANDROID_NDK_HOME`, or
`android/local.properties` with the SDK path; run `bash scripts/build-apk.sh`.
The native script selects the official NDK compiler on x86_64 Linux.
The AAPT2 helper uses SDK build-tools 35.0.0 directly on that host, without QEMU.
All four Android ABIs are cross-built on Linux x86_64. The multi-ABI ARM-host path
uses native Clang with the selected NDK target and is covered by the current
ARM/proot build evidence in [PQC_V2_VERIFICATION.md](PQC_V2_VERIFICATION.md).
Other build-host operating systems require explicit linker selection.

Gradle 8.11.1 wrapper/distribution SHA256 are fixed; the wrapper jar was checked
against Gradle's official checksum. `android/gradle/verification-metadata.xml`
records artifact checksums; Android lockfiles pin resolved versions.
Plugin and library declarations are centralized in `android/gradle/libs.versions.toml`.
Intentional dependency changes require review, then regeneration with
`./gradlew :app:assembleDebug --write-locks --write-verification-metadata sha256`.
Initial checksum collection from trusted HTTPS repositories is a reproducibility
measure, not independent supply-chain attestation.

## Device checks

The APK has not been installed automatically. On an explicitly connected test
device with a disposable synthetic vault:

```bash
cd android
./gradlew :app:connectedDebugAndroidTest
```

On ARM add `-Pandroid.aapt2FromMavenOverride=/absolute/project/path/scripts/aapt2`.
Check create/save/copy/reopen with the same local owner key, wrong/missing keys
and master, rejected v1, lock and provider failure in optimized release runtime.
Also check background/rotation during typing/unlocking/saving/revealing, repeated
show/hide, deletion, themes, landscape, large text and accessibility. Screenshot,
IME/lifecycle/provider behavior and memory cleanup need actual device validation.
Main biometric unlock is unavailable in v2. Private owner keys persist only as
encrypted 320-byte master-protected packets under `noBackupFilesDir/pqc/`; they
never enter `.pqv` copies/recovery or Android backup. File plus master alone cannot
recover a lost key. No key export/import, key-loss recovery or v1 migration exists.
Native `.pqv` Create/Open and encrypted recovery-copy export use the Android
document picker. Existing private files have an explicit internal open action;
old development v1 is rejected. Deleting
app data loses local private keys/recovery copies and can make external copies
inaccessible; external documents remain in their selected
provider. KDBX import and PQC identity/sharing screens are not implemented.
See FILE_STORAGE.md for partial-write/recovery and lifecycle semantics.

Android0.5.1 adds 26 publisher-verified lint build-tool artifacts for the first
release lint run. Existing app dependency versions/lockfile are unchanged.
Publisher URLs, digest types and pinned SHA-256 values: [R8_LINT_PROVENANCE.json](R8_LINT_PROVENANCE.json).

## Historical Android0.6.4 checks

Отдельный backup snapshot/export workflow удалён. Проверки живых
recovery/create/save paths, независимого JNI-переоткрытия, baseline и lock во
время native save/provider read сохраняются. Биометрическая policy regression
проверяет AOSP per-use KeyInfo timeout0, отклонение timed/weak/PIN keys и safe
stage/error handling. Instrumentation по-прежнему только компилируется без
автоматической установки. [Фактическая проверка](BIOMETRIC_BUGFIX_VERIFICATION.md).

## Local PQC v2 acceptance —0.7.0

Main v2 create/open/save, encrypted key packages and exact JNI APIs are specified
in [LOCAL_PQC_V2_SPEC.md](LOCAL_PQC_V2_SPEC.md) and [CRYPTO_SPEC.md](CRYPTO_SPEC.md).
Actual final commands/counts/APK hashes and host/device distinction are in
[PQC_V2_VERIFICATION.md](PQC_V2_VERIFICATION.md). Historical release reports are
unchanged and do not establish current device acceptance. Run lint explicitly:

```bash
./android/gradlew -p android :app:lintDebug :app:lintRelease \
  -Pandroid.aapt2FromMavenOverride="$PWD/scripts/aapt2" \
  -Pandroid.builder.sdkDownload=false --console=plain
```

For an existing indexed checkout, run `codegraph sync` and `codegraph status`
after integration. Do not initialize/index a worktree without authorization.
