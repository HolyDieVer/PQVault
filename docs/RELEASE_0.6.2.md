# PQVault 0.6.2-prototype

Android 8.0+ (API 26), version code 9. **Unaudited prototype; synthetic data only.**

## Changes

- Universal APK plus separate **arm64-v8a, armeabi-v7a, x86 and x86_64** APKs.
- Fixed recovery-file cleanup errors; simplified bounded KDBX parsing and Android
  state handling, with regression tests.
- Cleaned up Gradle declarations and unused resources; added an application icon
  and explicit cleartext denial. Dependency versions and vault cryptography are unchanged.
- Preserved 0.6.1's removal of duplicate restore buttons: open backups through
  **Open file**.
- Extended native verification to every ABI, including 16 KiB alignment.

## Downloads and checks

Choose **universal** if unsure; per-ABI APKs are smaller. `SHA256SUMS` covers all five APKs.
Passed: **67 Rust tests, 48 debug + 48 release JVM tests**, JNI smoke, lint,
R8/JNI contracts, APK signatures and alignment checks. Local Sonar findings were
fixed or explicitly reviewed, without disabling rules.
**Sonar Quality Gate fails only on missing imported new-code coverage** (displayed
as 0%); it is not reported as passed.

**Signing warning:** these APKs use a development certificate different from the
earlier phone-built 0.6.1 APK. They cannot update that installation in place.
Keep a verified external encrypted backup and its master password before switching;
uninstalling deletes app-private vault/recovery data.

Device runtime tests, production signing and an independent security audit are not completed.
[Verification report](https://github.com/HolyDieVer/PQVault/blob/v0.6.2-prototype/docs/APK_0.6.2_VERIFICATION.md).
