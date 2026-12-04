# PQVault Android0.5.0 verification

2026-12-04, Arch Linux ARM/aarch64 under proot in Oma Launcher.

APK: `/sdcard/Download/PQVault-0.5.0-debug-0aba1380.apk`
VersionName: `0.5.0-prototype`; versionCode: `5`; minSDK26, targetSDK35, arm64-v8a.
SHA-256: `0aba13807e0ca8022fb704441687ac7328e23ba6125f11d2e200c406e1c53dd4`
APK Signature Scheme v2 verified for the build and copied APK.
Certificate SHA-256: `255ec2d50c442ab6446d1ade278776dd841154329ffc809352f9c90eb56dfc49` — identical to the preceding0.4.0 APK.
Copied file digest matches the build. Icon notices are bundled offline; the
production manifest/APK contain no test provider/fixture assets or network permission.

Implemented: settings beside lock at the upper right; fixed bottom add-entry/group
actions; compact search replacing Groups/All entries headings, with all records
available through the compact Записи control. Targets remain at least48dp.
Background auto-lock defaults to30seconds, configurable0–300;0 and the manual
lock close immediately. Stable native sessions survive a quick return/rotation,
while revealed/generated/input buffers are cleared and old lease epochs rejected
as soon as the final foreground owner leaves. Busy unlock/create/save closes
immediately. Foreground expiry uses elapsedRealtime including device sleep.
Only the timeout integer persists; no saved-state/password/key persistence.

Executed: `bash scripts/check.sh` — fmt, Clippy with warnings denied,58 Rust tests
and JNI smoke including the existing135 NIST vector cases.
Executed: `bash scripts/build-apk.sh` — native build,38 JVM tests,0failures/errors,
app APK assembly and Android test compilation. Final UI assembly also succeeded
with `:app:assembleDebug :app:assembleDebugAndroidTest`.
JVM tests verify default/edited/deep-sleep deadlines, stale timer cancellation,
lease invalidation retaining an established native handle while wiping buffers,
plus the existing file/recovery/icon/membership/generator/clipboard tests.

Android tests are COMPILED AND PACKAGED ONLY, NOT EXECUTED. ADB lists no connected
device. Prepared cases include real MainActivity stop/start/recreate/expiry using
the read-only synthetic provider; hidden-copy accessibility and48dp bounds;
late JNI results after background/quick return; settings and fixed action positions.
The320×480/640×320dp, font scales1/2, actual light/dark theme matrix is compiled
but not rendered here. No physical-device/emulator UI, IME, TalkBack, screenshot
or clipboard-timing validation is claimed.

CodeGraph sync/status: up to date. Prototype for synthetic data only until
independent audit. Native keys/metadata intentionally remain in process memory
during the grace period; process suspension/native mutex contention can delay
physical cleanup. See AUTO_LOCK.md and THREAT_MODEL.md. Dependencies, encryption
and file serialization are unchanged from0.4.0.
