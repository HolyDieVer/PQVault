# Development and building

Run from the project root. Tested host: aarch64 Arch Linux ARM in Oma Launcher
under proot; no systemd, Android Studio, Docker or binfmt registration required.

## Rust and JVM

```bash
pacman -S --needed rustup jdk17-openjdk clang lld
rustup toolchain install 1.94.0 --profile minimal --component rustfmt,clippy
bash scripts/check.sh
```

`rust-toolchain.toml` pins Rust1.94.0; manifests pin direct dependencies and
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

Google inputs are pinned SDK35/build-tools35.0.0/NDKr27d and checked against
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

`build-apk.sh` builds native libraries, runs Kotlin/JNI JVM unit tests for both
debug/release classpaths, builds debug and R8/resource-shrunk release APKs, compiles
debug instrumentation source and verifies optimized DEX JNI/factory/wipe contracts.
The verifier checks each release APK's exact ABI set, ELF architecture/alignment
and JNI exports; its self-check rejects 16 damaged synthetic ELF cases and five
deliberately damaged in-memory DEX copies. It does not install
the APK or execute device tests. Both variants use the current build host's
development signer; updates across different build-host keys are not supported.
This is not a production release key. See [R8.md](R8.md).

## Ordinary Linux x86_64 host

Install JDK17 and official SDK platform35/build-tools35/NDKr27d through your
normal SDK workflow. Set `ANDROID_HOME`/`ANDROID_NDK_HOME`, or
`android/local.properties` with the SDK path; run `bash scripts/build-apk.sh`.
The native script selects the official NDK compiler on x86_64 Linux.
The AAPT2 helper uses SDK build-tools 35.0.0 directly on that host, without QEMU.
All four Android ABIs are cross-built on Linux x86_64. The multi-ABI ARM-host path
uses native Clang with the selected NDK target; it has not been re-tested on ARM.
Other build-host operating systems require explicit linker selection.

Gradle8.11.1 wrapper/distribution SHA256 are fixed; the wrapper jar was checked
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
Check background/rotation during typing/unlocking/saving/revealing, repeated
show/hide, wrong passwords, deletion, light/dark, landscape, large text and
accessibility. Memory erasure, Keystore backing and screenshot/IME behavior need
device validation. The unused auxiliary provisioning has been removed. Optional
API30+ biometric access uses platform APIs without new dependencies; API26–29
remain password-only. Local encrypted slots live under noBackupFilesDir and
never enter .pqv backup/export. Master verification is required for enrollment
and reconfiguration. Biometric instrumentation compilation does not execute
Keystore or new-fingerprint invalidation. The user performs the
[manual device checks](BIOMETRIC_DEVICE_CHECKS.md); automatic build evidence is
in [BIOMETRIC_VERIFICATION.md](BIOMETRIC_VERIFICATION.md).
Native `.pqv` Create/Open and encrypted recovery-copy export use the Android
document picker. Existing private vaults have a legacy open action. Deleting
app data loses private/recovery copies; external documents remain in their selected
provider. KDBX import and PQC identity/sharing screens are not implemented.
See FILE_STORAGE.md for partial-write/recovery and lifecycle semantics.

## CodeGraph

After source changes run `codegraph sync`, then `codegraph status`.
Use `codegraph explore "SessionStore seal receive_dek"` before locating/editing
code. `.codegraph/.gitignore` is versioned; its generated database/logs remain
local. On a fresh clone the user can build the index with `codegraph init --yes .`.
See project AGENTS.md.

Android0.5.1 adds 26 publisher-verified lint build-tool artifacts for the first
release lint run. Existing app dependency versions/lockfile are unchanged.
Publisher URLs, digest types and pinned SHA-256 values: [R8_LINT_PROVENANCE.json](R8_LINT_PROVENANCE.json).

Android0.6.4: отдельный backup snapshot/export workflow удалён. Проверки живых
recovery/create/save paths, независимого JNI-переоткрытия, baseline и lock во
время native save/provider read сохраняются. Биометрическая policy regression
проверяет AOSP per-use KeyInfo timeout0, отклонение timed/weak/PIN keys и safe
stage/error handling. Instrumentation по-прежнему только компилируется без
автоматической установки. [Фактическая проверка](BIOMETRIC_BUGFIX_VERIFICATION.md).
