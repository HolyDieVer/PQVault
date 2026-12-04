# PQVault Android0.4.0 verification

2026-12-04, aarch64 Arch Linux ARM under proot in Oma Launcher.

APK: `/sdcard/Download/PQVault-0.4.0-debug-85fc1d5d.apk`
VersionName: `0.4.0-prototype`; versionCode: `4`; minSDK26 / targetSDK35; arm64-v8a.
SHA-256: `85fc1d5d80e1ba9179cadd075c3c9ecd7108e68888b8f636db7b374f9a348177`

`apksigner verify --verbose --print-certs` succeeded for the previous0.3.0 APK,
new build and copied APK. APK Signature Scheme v2; Android Debug RSA2048 signer.
Certificate SHA-256: `255ec2d50c442ab6446d1ade278776dd841154329ffc809352f9c90eb56dfc49`. Identical to the previous APK.
Copy SHA-256 matches build output. Offline ISC/CC0 notices are present in the APK;
test-only fixture assets/provider are absent from the distributable app.
AAPT2 verifies package/version, arm64-v8a and absence of network permission.

Executed: `bash scripts/check.sh` — fmt, warnings-denied Clippy,58 Rust tests
(including135 independently checked NIST cases within vector tests), JNI smoke.
Executed: `bash scripts/build-apk.sh` — ARM native build,32 JVM unit tests
(0 failures/errors/skips), APK assembly, Android instrumentation compilation.
JVM tests use real Kotlin/JNI encryption/reopen, icons/membership, a true old
encrypted fixture, closed native handles, clipboard ownership, secret-buffer
wiping, blocked file IO and late-result invalidation.

The separate Android test APK was also assembled with `:app:assembleDebugAndroidTest`;
its provider manifest and matching encrypted fixture asset were verified.
Android tests are COMPILED/PACKAGED ONLY, NOT EXECUTED on a device. `adb devices -l`
lists no connected device. Prepared tests cover a real read-only synthetic
ContentProvider, hidden-copy accessibility/48dp targets, group rename/icon edit
and ungrouped membership, lock and late JNI results. The layout matrix covers
320×480 and640×320dp, font scales1 and2, in both actual vault themes, but has
not been rendered/executed here. No physical-device, emulator, TalkBack, IME,
screenshot/FLAG_SECURE or clipboard timing validation is claimed.

`codegraph sync` and `codegraph status` succeeded: index up to date.

Prototype for synthetic data only until independent audit. Dependencies and
cryptographic algorithms/header format remain pinned and unchanged.0.4.0 reads
old vaults; earlier app versions may reject new icon fields after a0.4.0 save.
