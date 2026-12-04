# Android0.5.1 R8 APK verification

APK: `/sdcard/Download/PQVault-0.5.1-r8-4c425d2d.apk`
Version: `0.5.1-prototype`, code6; arm64-v8a, minSDK26/targetSDK35.
SHA-256: `4c425d2d6d8349063efcdef2ad9e67ac01864a69a19d262868ee2bcac3ffc6dd`
Signer SHA-256: `255ec2d50c442ab6446d1ade278776dd841154329ffc809352f9c90eb56dfc49` — identical to0.5.0.
APK Signature Scheme v2 verified before/after copying; copied digest matches.

Size: 11,686,657 → 2,253,893 bytes; **80.71% smaller**.
Binary units: 11.15 → 2.15 MiB.
This comparison includes release exclusion of debug-only Compose tooling and
R8 code/resource shrinking. The release is not debuggable; it intentionally
keeps the existing development signer for local prototype updates.

Executed `bash scripts/check.sh`:58 Rust tests, fmt/Clippy and real JNI smoke.
Executed final `bash scripts/build-apk.sh`:38 JVM tests on each debug/release
classpath (76 executions,0failures/errors), R8, resource shrinking and release
Lint all pass. App library versions/lockfile and existing artifact hashes are
unchanged.26 release-lint build-tool artifacts were independently compared with
publisher HTTPS checksums; their SHA-256 pins/provenance were added explicitly.

Optimized APK checks: all13 JNI methods/signatures and native exports; library
initialization; public ViewModel(Application) constructor; nine explicit byte-array
wipe call paths; ten selectable offline icons and full license notices.
Four in-memory corrupted DEX variants were rejected (JNI class rename, native
flag removal, non-public constructor, removed wipe call). R8 mapping/configuration/
seeds/usage/resource reports are generated under outputs/mapping/release.

Android instrumentation source is **compiled only** for debug, not executed.
ADB lists no connected device; optimized release has not been run on an Android
device/emulator. JVM tests run classfiles, not optimized Android DEX. Static
checks and keep rules do not prove physical memory erasure by ART/JNI/OS.

Prototype for synthetic data only until independent audit. Crypto, native vault
format, clipboard policy and background grace behavior are unchanged.
See [R8.md](R8.md) and [R8_LINT_PROVENANCE.json](R8_LINT_PROVENANCE.json).
