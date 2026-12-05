# PQVault 0.6.3-prototype — UI motion

Android 8.0+ (API 26), version code 10. **Unaudited prototype; synthetic data only.**

## Changes

- Short, eased transitions for screens, lists, dialogs and icons.
- Subtle press feedback, smoothly resizing controls and animated theme changes.
- Password hiding, locking and buffer cleanup remain immediate; outgoing secret
  screens are not retained for animation. Android's animation settings are respected.
- No new dependencies or changes to vault cryptography, storage formats or keys.

## Downloads and checks

**Universal APK** plus separate **arm64-v8a, armeabi-v7a, x86 and x86_64** APKs.
Choose universal if unsure. `SHA256SUMS` covers all five downloads.

Passed: **67 Rust tests, 51 debug + 51 release JVM tests**, JNI smoke, lint,
R8/JNI contracts, signatures and 16 KiB alignment checks. Four new UI regressions
were compiled, not executed on a device. Real-device frame-time profiling is outstanding.

Local Sonar has zero open findings. Its final gate passes against the previously
analyzed motion worktree (only two new metadata lines). Coverage is not imported;
this is not measured coverage or a security audit. The gate was not weakened.

The development signer matches **GitHub 0.6.2**, allowing in-place updates from
that build. Older phone-built APKs use a different certificate and cannot update
in place; keep a verified external encrypted backup before switching.
Production signing and an independent security audit remain outstanding.

[Verification report](https://github.com/HolyDieVer/PQVault/blob/v0.6.3-prototype/docs/APK_0.6.3_VERIFICATION.md).
