# Android 0.6.2 release verification

2026-12-05; Linux x86_64 build host. Version **0.6.2-prototype**, code **9**,
Android API 26+, target SDK 35; R8 and resource shrinking enabled.
Includes remote `main` commit `75f0de7` and its duplicate-restore-button fix.

## Release artifacts

| APK suffix | Bytes | SHA-256 |
|---|---:|---|
| universal | 5370822 | `05b9fcb7019c67cfd1cdab302ba1cf75a0959f1059bfde223fcf868c29057ffe` |
| arm64-v8a | 2285837 | `6d1e1538de48785af0a278c29b7f8676d1f5f80caa363da47cc3caa0a653804e` |
| armeabi-v7a | 1959945 | `cd560c9a005390bae413d2a1f84beab8307ac067bfa34d1eeebddd4534b97083` |
| x86 | 2378713 | `36293a03014a3fe0297d24519c4bc4ebd02f27e63d38dc1c785ef953eac7ae32` |
| x86_64 | 2306527 | `d86422d1d245199fbd2d99d77a001a78c46fae9fc418855885191d2a8b734eb1` |

Names are `PQVault-0.6.2-prototype-<suffix>.apk`. Universal contains all four
actual ABI builds; each smaller APK contains only its named ABI. All five share
the same optimized `classes.dex`:
`78cfa0586a65c54e65446ae2e28c36184f538060538989ddf90b4f5626453314`.
The release includes `SHA256SUMS` for independent download checking.

## Passed checks

- `bash scripts/check.sh`: fmt, warnings-denied Clippy, **67 Rust tests** and actual
  host JVM/JNI smoke, including encrypted saves/reopening and PQC transfer.
- `bash scripts/build-apk.sh`: four Rust Android cross-builds, debug/release APKs,
  **48 debug + 48 release JVM tests**, and debug instrumentation compilation.
- Every release APK: exact ABI set, expected ELF class/machine, all **13 JNI
  signatures/exports**, public ViewModel constructor, **10 wipe paths**, offline
  icons/notices and rejection of **4 damaged DEX variants**.
- ELF self-check rejects **16 damaged synthetic cases**; additional checks reject
  a wrong ABI set and an x86 library relabelled as arm64. Mocked native-build host
  branches preserve all four compiler/output mappings and reject an unpinned NDK.
- Both bundled native libraries: 16 KiB LOAD alignment for every ABI; vault libraries
  require only Android `libc.so`/`libdl.so`, without host runtime search paths.
- All APKs: signature scheme v2 and `zipalign -c -P 16 4`; identical optimized DEX
  and absence of the removed duplicate restore label.
- Dependencies, lockfiles, Gradle wrapper and checksum verification remain pinned.
- Final debug/release lint: no errors; pinned-version update notices and two
  accepted brand-vector warnings remain.

Local Sonar: **0 open findings**, four reviewed false positives and two accepted
brand-vector warnings; the previous missing-x86_64 warning is now fixed.
**Quality Gate: failed solely on missing imported new-code coverage (0%).**
The gate and coverage requirements were not weakened. Tests passed, but their
coverage is not measured/imported. See [LOCAL_SONAR_REVIEW.md](LOCAL_SONAR_REVIEW.md).
Ignored local outputs: `.artifacts/release-0.6.2/verification.json` and
`.artifacts/sonar/analysis-release-0.6.2.log`, `report-release-0.6.2.json`.

## Signing and limits

All five APKs use the same **development certificate**:
`a4be253a609fa1f2b5168b3ba0d050045d1502a043e840a4034f44ef9a9c78ea` (SHA-256).
This differs from the phone-built 0.6.1 certificate recorded in its original
verification report. Android cannot update between these signers in place.
Keep a verified external encrypted backup and its master password before switching;
uninstalling deletes app-private vault/recovery files. No private key is published.

No APK was installed or run on a device. Instrumentation was compiled only; the
multi-ABI native ARM-host path was mocked, not executed on an ARM host. Production
signing, measured coverage and an independent security audit remain outstanding.
Use synthetic data only.
