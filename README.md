# PQVault

[English](README.md) · [Українська](README.uk.md) · [Previous Russian overview](README.ru.md)

An offline Android password-vault prototype with a Kotlin/Jetpack Compose UI
and a Rust cryptographic core connected through JNI.

**Unaudited prototype. Synthetic test data only. Do not store real passwords
until an independent security audit.**

## Current version

Android **0.6.4-biometric-fix-prototype**, `versionCode=11`. Android 26+; arm64-v8a,
armeabi-v7a, x86 and x86_64 (universal and per-ABI APKs);
compile/target SDK 35. Release builds use R8 and resource shrinking.

This development build corrects biometric key-policy validation, adds safe
failure-stage diagnostics and shorter messages, and removes the separate backup
export workflow. Copy a saved `.pqv` with a file manager and open it through
**Відкрити файл**. Save-failure recovery remains available.

The app supports:

- Creating and opening encrypted `.pqv` files through Android Storage Access
  Framework (SAF), plus opening the previous app-private vault.
- Master-password unlock, search, viewing, adding/editing/deleting entries,
  category-based groups, offline vector icons, and light/dark themes.
- Background auto-lock: 30 seconds by default, configurable 0–300;0 locks
  immediately. Manual locking is immediate.
- Temporarily revealing passwords, copying hidden passwords with a sensitive
  clipboard hint and a 30-second best-effort cleanup attempt.
- A native password generator, verified encrypted saves and save-failure recovery.

The application UI is Ukrainian. There are no accounts, mandatory network
connections or cloud service. The development source adds optional biometric
unlock on Android 30+; actual Keystore/device acceptance remains unconfirmed.
The app has no INTERNET permission. A SAF provider chosen by the user may itself store documents remotely.

## Local protection and session keys

Local `.pqv` protection uses **Argon2id → KEK → random DEK → AES-256-GCM**.
The default KDF cost is 64 MiB, 3 iterations, 1 lane. File parsers and KDF costs are
bounded; both header layers, including payload length, are authenticated.
Local format **v1 uses KEM=0 and signature=0**.

An unlocked Rust session holds the decrypted model and a working KEK, together
with its salt/KDF context. It no longer retains a permanent master-password copy.
Each save generates a fresh temporary DEK and fresh nonces and rebuilds both
AAD layers. Session saves retain the original salt and KDF parameters. Opening
an old vault does not automatically rewrite or migrate it.

The KEK remains a sensitive, password-equivalent secret for its context.
Removing the stored password does not protect unlocked memory from a compromised
OS/root. Buffer erasure is best-effort; platform Strings, IME and temporary copies
may remain. The unused auxiliary Keystore provisioning has been removed.
The separate biometric path uses a local encrypted KEK slot with a new
strong-biometric-only, per-use Keystore key. Fresh master-password verification
is required for each enrollment or reconfiguration; adding biometrics invalidates
the old key. The slot is excluded from portable exports and Android backup.
See the [biometric design](docs/superpowers/specs/2026-12-07-biometric-unlock-design.md)
and [manual device checks](docs/BIOMETRIC_DEVICE_CHECKS.md). This policy still
needs real-device confirmation.

## Backups and losing a phone

Finish **Зберегти**, then copy the selected `.pqv` with a file manager to an
independent location. Unfinished editor input is excluded from the saved file.
The application has no separate backup button, picker or retained snapshot.
If a save fails, encrypted pending/previous staging and recovery-copy export
remain available. Recovery requires a separate empty destination and read-back
verification; it preserves the original pending recovery copy. Restored
files remain candidates until password, AEAD and model checks succeed; the
current file is not overwritten. SAF does not provide universal atomic writes
or cancellation; an already-started provider write can finish after locking.

**A backup only on the same phone does not protect against losing that phone.**
Keep an independent copy of the file and its master password. Open the file on
another compatible device using **Відкрити файл**.
The previous phone's Keystore is not required. A forgotten master password
cannot currently be recovered. An old snapshot still needs the password used
when that snapshot was created, even after the live vault's password changes.

## Post-quantum scope

The Rust/JNI libraries implement final **ML-KEM-768** and **ML-DSA-65** for
recipient vault transfer. 135 independent cases from final NIST vectors have been
checked. This is not FIPS certification or an independent audit.

There is no complete user-facing identity/key-management or sharing workflow.
ML-KEM is not part of the local password-protected `.pqv` format, and we do not
claim post-quantum protection for the whole application.

Personal owner-key backups are a **proposal only**:
[Personal PQC backup specification](docs/PERSONAL_PQC_BACKUP_SPEC.md).
It covers independent private-key backups and restoration after phone loss;
no new archive format or master-password bypass is implemented in this APK.

## Build and test

The development host is Arch Linux ARM inside Oma Launcher under proot, without
systemd, Docker or kernel/binfmt setup. Build scripts use native ARM Clang with
the official Android NDK sysroot and isolated QEMU tools where needed; they do
not replace ARM system libraries with x86 binaries.

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
```

Prepare the pinned tools as described in [Development](docs/DEVELOPMENT.md).
Release output: `android/app/build/outputs/apk/release/app-universal-release.apk`,
plus `app-{arm64-v8a,armeabi-v7a,x86,x86_64}-release.apk` in the same directory.
Debug universal output: `android/app/build/outputs/apk/debug/app-universal-debug.apk`.
Published builds: [GitHub Releases](https://github.com/HolyDieVer/PQVault/releases).

The 0.6.4 development verification covers77 Rust tests, actual host JVM/JNI
smoke and89 unique JVM scenarios on each debug/release classpath. Every optimized
release APK retains15 JNI signatures/exports,15 explicit byte-array wipe paths,
all expected ABI/ELF alignment checks, the ViewModel factory and exact ISC notice;
five damaged DEX variants reject. Debug/release lint has no errors.

**Android instrumentation has only been compiled. It has not been executed on
a device, and the optimized APK has not been run on a device.** JVM classfile
and static DEX checks are not device execution or proof of physical erasure.
Historical release evidence: [0.6.3 report](docs/APK_0.6.3_VERIFICATION.md).
Current bugfix evidence: [biometric bugfix report](docs/BIOMETRIC_BUGFIX_VERIFICATION.md).

## Repository

The [local SonarQube review](docs/LOCAL_SONAR_REVIEW.md) records code fixes,
explicitly reviewed findings and the tested limits without cloud analysis.
The [cloud workflow](docs/SONARQUBE.md) is configured; the recorded main analysis
still refers to the earlier revision. These biometric/Sonar fixes need a fresh
analysis of the published corrected commit. Coverage reports are not imported;
a passing gate is not a security audit. See [current verification](docs/BIOMETRIC_VERIFICATION.md).

| Directory | Purpose |
|---|---|
| `crates/pqvault-core` | Entries, categories, CRUD and password generation |
| `crates/pqvault-crypto` | Argon2id, AES-256-GCM and secret-key ownership |
| `crates/pqvault-format` | Bounded authenticated local format v1 |
| `crates/pqvault-pqc` | ML-KEM/ML-DSA recipient transfer |
| `crates/pqvault-kdbx` | Migration with explicit compatibility/loss reporting |
| `crates/pqvault-ffi` | Native sessions and JNI boundary |
| `android` | Kotlin, Jetpack Compose and Material 3 application |
| `scripts`, `tests`, `docs` | Build/verification, synthetic fixtures and specifications |

Dependencies are pinned: Rust 1.94.0; Gradle 8.11.1; AGP 8.9.2; Kotlin 2.1.20;
SDK 35/NDK r27d; `argon2`0.5.3, `aes-gcm`0.10.3, `ml-kem`0.3.4,
`ml-dsa`0.1.2, `hkdf`0.12.4, `sha2`0.10.9, `zeroize`1.8.2,
`keepass`0.18.5. Lockfiles and verification metadata are versioned.
Bit-for-bit APK reproducibility is not claimed. Current prototype APKs use a
development signer; private signing keys and local vaults are not published.
The 0.6.3 release uses the same development signer as GitHub 0.6.2, allowing
in-place updates from that build. It differs from the earlier phone-built 0.6.1 APK. Android
cannot update between those certificates in place. Keep a verified external
encrypted backup and its master password before switching builds; uninstalling
deletes app-private vault/recovery data.

## Documentation and limits

Some detailed specifications remain in Russian or English.

- [Architecture](docs/ARCHITECTURE.md), [threat model](docs/THREAT_MODEL.md),
  [crypto specification](docs/CRYPTO_SPEC.md).
- [File storage/recovery](docs/FILE_STORAGE.md),
  [working-key design](docs/LOCAL_BACKUP_AND_KEYS.md).
- [Auto-lock](docs/AUTO_LOCK.md), [password tools](docs/PASSWORD_TOOLS.md),
  [icon licenses](docs/ICON_LICENSES.md), [R8](docs/R8.md).
- [UI motion](docs/UI_MOTION.md): animations included since 0.6.3 and their security constraints.
- [KDBX compatibility](docs/KDBX_COMPATIBILITY.md),
  [PQC dependencies/vectors](docs/PQC_DEPENDENCIES.md).
- [Security explanation in Russian](docs/HOW_IT_WORKS_AND_SECURITY_RU.md).

There is no protection against replaying an older authentic vault. Provider
failures, process suspension, malicious keyboards/accessibility services and
OS/root compromise remain important limits. Autofill, synchronization, hybrid
KEM and SLH-DSA are not implemented. Biometric enrollment/invalidation and
optimized APK runtime need device validation; source/build checks are documented
in [the biometric verification report](docs/BIOMETRIC_VERIFICATION.md).

License: [MIT](LICENSE). Icon/brand notices are documented separately.
Original bootstrap requirements: [PQVault_Android_PQC_Bootstrap.md](PQVault_Android_PQC_Bootstrap.md).
