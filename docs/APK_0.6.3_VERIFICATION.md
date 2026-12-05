# Android 0.6.3 release verification

2026-12-06; Linux x86_64 build host. **0.6.3-prototype**, version code **10**;
Android API 26+, target SDK 35; R8 and resource shrinking retained.
Includes the latest merged `main` base, `e453f92`, without discarding existing changes.

The release adds eased screen/list/dialog/icon transitions, press feedback,
animated sizing and theme changes. Locking, password hiding and cleanup stay
immediate. Android animation settings and existing touch targets are preserved.
No dependency, crypto, storage-format or key-management changes were made.

## Artifacts

| APK suffix | Bytes | SHA-256 |
|---|---:|---|
| universal | 5387206 | `b4d585318c560997f2c03ba2eeac634a3dc7e327ec0bf6e82fc967426913cb2f` |
| arm64-v8a | 2302221 | `e97d6def0d1b7b619995f62f46f861ed22a0bb6c6bbd9bd1c13f63507db69b32` |
| armeabi-v7a | 1976329 | `0e47820f4e73d4b81d7ae03e37134d68bcb5e9048a051490ffe80c6d8b892296` |
| x86 | 2395097 | `8ed09863a8353456792e12fb3328756998955c519b3934f4f721bf661aca2d2e` |
| x86_64 | 2322911 | `561b2cc283d9f00923d7c8f799776a6082dba0c828987d0dfc01eaf5576cc80c` |

Names: `PQVault-0.6.3-prototype-<suffix>.apk`; `SHA256SUMS` covers all five.
Universal contains all four real native builds; each smaller APK has only its
named ABI. All share identical optimized `classes.dex`:
`d41a3ba5790bfe3d39453ba42128e1b714db2bf466ce5f3b56d801479dd8647d`.

## Passed checks

- fmt, warnings-denied Clippy, **67 Rust tests** and actual host JNI smoke.
- **51 debug + 51 release JVM tests**, including three motion regressions.
- Debug/release builds and lint; four new UI regression tests compiled with
  instrumentation. Existing pinned-version and brand-vector warnings remain.
- Every optimized APK: **13 JNI signatures/exports**, public ViewModel factory,
  **10 wipe paths**, offline notices/icons and rejection of **4 damaged DEX cases**.
- Exact ABI sets, expected ELF architecture, **16 KiB native/ZIP alignment** and
  APK signature scheme v2; the native self-check rejects **16 damaged ELF cases**.
- Local Sonar: **zero open findings**. The final gate passes against the previously
  analyzed motion worktree, with only two new version-metadata lines. No coverage
  report is imported; the green gate does not establish coverage or security.

Ignored evidence: `.artifacts/release-0.6.3/{build.log,lint.log,verification.json,sonar-report.json}`.
Motion behavior and safety boundaries: [UI_MOTION.md](UI_MOTION.md).

## Signing and limits

Certificate SHA-256:
`a4be253a609fa1f2b5168b3ba0d050045d1502a043e840a4034f44ef9a9c78ea`.
It matches GitHub 0.6.2, allowing in-place updates from that build. Older phone-built
APKs have another signer and cannot update in place. Keep a verified external
encrypted backup and its master password before switching between signers;
uninstalling deletes app-private vault/recovery data.

The development key remains private and is not a production signer. Device tests
and frame-time profiling were not executed. No independent security audit or
physical-memory erasure guarantee is claimed. Use synthetic data only.
