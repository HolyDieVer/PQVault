# PQVault

[English](README.md) · [Українська](README.uk.md) · [Español](README.es.md) · [中文](README.zh.md)

Offline Android password-vault prototype: Kotlin/Jetpack Compose UI and a Rust
cryptographic core connected through JNI. The UI is Ukrainian.

**Unaudited prototype. Synthetic data only. Do not store real passwords before
an independent security audit.**

## Current version

Android **0.7.0-pqc-prototype**, `versionCode=12`, Android 26+; compile/target
SDK 35. Universal and arm64-v8a, armeabi-v7a, x86, x86_64 APKs use R8 and resource
shrinking. Main create/open/save now require the local PQC v2 scheme.

The app supports SAF `.pqv` files and an explicit app-private-file action,
search, entry/category CRUD, offline icons, themes, temporary password reveal,
sensitive clipboard copying, a native password generator and verified encrypted
saves with recovery staging. Background auto-lock defaults to 30 seconds,
configurable 0–300; manual lock is immediate. There are no accounts, compulsory
cloud services or INTERNET permission. A selected SAF provider can store files
remotely. Main-vault biometric unlock is unavailable in this version.

## Local PQC protection

Every main `.pqv` v2 save uses **ML-KEM-768 + AES-256-GCM**, with an **ML-DSA-65**
signed key envelope. AES encrypts all model data; ML-KEM protects a fresh random
DEK. New saves have fresh DEKs, nonces and generation IDs. Authenticated context
binds the envelope to the header and ciphertext. Unknown versions/suites,
tampering, missing/wrong keys and the previous development v1 format reject.
There is no v1 reader, migration, password-only bypass or crypto fallback.

Private keys stay outside `.pqv` in a separate, encrypted **320-byte** owner-key
package under `noBackupFilesDir/pqc/`. The master password protects this package
using Argon2id → KEK → random DEK → AES-256-GCM; defaults remain 64 MiB/3/1.
Creation requires fresh repeated password verification and verified atomic
package persistence before creating the vault. Kotlin sees encrypted packages,
public fingerprints and opaque handles; Rust owns seeds/private keys.
Fingerprints from an untrusted file are only lookup hints, never identity trust.

An unlocked Rust session holds the plaintext model and owner keys, without a
permanent master-password copy. Lock invalidates pending operations and closes
key/vault handles. During the configured background grace, these secrets remain
in memory. Erasure is best-effort across Rust, JVM, compiler, IME and OS copies.

## Copies and lost keys

Finish **Зберегти**, then copy the saved `.pqv` with a file manager. The copy
retains the complete v2 envelope and opens with the **same corresponding local
private key**, unlocked using its package master password. It contains no private
seed, password-wrapped DEK bypass or intermediate v1 ciphertext. Recovery staging
and recovery-copy export also contain v2 ciphertext; they do not include keys.
There is no separate ordinary backup-export button.

**Losing the local key package, deleting app data or losing the phone can make
all copies inaccessible. A `.pqv` copy and master password alone cannot recover
the private keys.** This release has no key export/import, migration, escrow or
key-loss recovery workflow. Do not assume that moving a file to another device
provides the matching key. Saved copies exclude unfinished editor input.

Failed saves preserve encrypted pending/previous recovery. Recovery uses a
separate empty destination and verified read-back, retaining source pending data.
Candidates become active only after key/package, signature, AEAD and model
validation. SAF has no universal atomic write/cancel/CAS contract; a provider
write already started may finish with ciphertext after lock.

## Security scope

For a stolen `.pqv` alone, decryption requires the private ML-KEM key absent from
that file. If the attacker also steals the encrypted key package, a weak master
can be guessed offline. A KDBX vault with a separate keyfile offers an analogous
additional factor; this prototype makes no blanket superiority claim.
Static KEM keys provide no forward secrecy. Authentic old files can be replayed;
generation IDs do not prevent rollback. OS/root compromise and open memory remain
outside this protection. The composition and libraries are unaudited; final NIST
algorithms/vector checks do not establish FIPS module validation.

Rust/JNI recipient transfer remains a library API without identity enrollment,
revocation or sharing UI. Hybrid KEM, SLH-DSA, Autofill and synchronization are
not implemented. The earlier [personal-archive proposal](docs/PERSONAL_PQC_BACKUP_SPEC.md)
is historical; its key-package layout was reused, not its recovery workflow.

## Build and verification

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
```

Pinned tools and ARM/proot instructions: [Development](docs/DEVELOPMENT.md).
Builds use native ARM Clang plus the official NDK sysroot and isolated QEMU tools;
ARM system libraries are not replaced. `build-apk.sh` uses optimized host JNI
only for JVM tests, with unchanged source, crypto parameters and production APIs.
Release output: `android/app/build/outputs/apk/release/app-universal-release.apk`
and `app-{arm64-v8a,armeabi-v7a,x86,x86_64}-release.apk`; debug output:
`android/app/build/outputs/apk/debug/app-universal-debug.apk`.

Actual final commands, counts, APK hashes and limits:
[PQC v2 verification](docs/PQC_V2_VERIFICATION.md). Instrumentation is compiled
only; neither instrumentation nor optimized APK runtime was executed on a device.
No automated installation was performed. Device acceptance and independent review
of framing/JNI/storage/crypto composition remain open before real data.

Dependencies remain pinned: Rust 1.94.0, Gradle 8.11.1, AGP 8.9.2, Kotlin 2.1.20,
SDK 35/NDK r27d; `argon2`0.5.3, `aes-gcm`0.10.3, `ml-kem`0.3.4, `ml-dsa`0.1.2,
`hkdf`0.12.4, `sha2`0.10.9, `zeroize`1.8.2, `keepass`0.18.5. Lockfiles/checksum
metadata are versioned. APK bit-for-bit reproducibility is not claimed. APKs use
a development signer, not a production release key; different host certificates
cannot update each other in place. Uninstalling loses private keys/recovery.

## Documentation

- [Crypto specification](docs/CRYPTO_SPEC.md), [local v2 layout](docs/LOCAL_PQC_V2_SPEC.md),
  [threat model](docs/THREAT_MODEL.md), [architecture](docs/ARCHITECTURE.md).
- [File storage/recovery](docs/FILE_STORAGE.md), [auto-lock](docs/AUTO_LOCK.md),
  [password tools](docs/PASSWORD_TOOLS.md), [icons](docs/ICON_LICENSES.md), [R8](docs/R8.md).
- [KDBX compatibility](docs/KDBX_COMPATIBILITY.md), [PQC dependencies/vectors](docs/PQC_DEPENDENCIES.md),
  [security explanation](docs/HOW_IT_WORKS_AND_SECURITY_RU.md).

Historical release evidence remains in its versioned reports. Published releases:
[GitHub Releases](https://github.com/HolyDieVer/PQVault/releases).
License: [MIT](LICENSE); icon/brand notices are documented separately.
