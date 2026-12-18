# Architecture — local PQC v2

PQVault is an offline Android-first prototype with a UI-independent Rust core.
Android 0.7.0-pqc-prototype uses mandatory main-file PQC v2. It is unaudited and
intended for synthetic data only.

```text
Compose screens → VaultViewModel → NativeBridge JNI → SessionStore
                       │                           ├─ model + OwnerKeys
                       │                           ├─ pending KeyStore
                       │                           └─ pqvault-format
                       │                                ├─ pqvault-pqc
                       │                                └─ pqvault-crypto
                       ├─ PqcKeyStorage: encrypted local owner package
                       └─ VaultFileStorage: selected .pqv + encrypted recovery
pqvault-kdbx: separate external-format compatibility/loss reporting
```

## Rust model, crypto and formats

`pqvault-core` owns validated entries, categories and CRUD. UUIDs are canonical,
non-nil and unique; category references resolve and creation times survive edits.
Passwords and notes are Rust Strings for serialization, zeroized on drop. Debug
representations redact secrets. CRUD/persistence boundaries validate public model
fields; raw construction never establishes validity.

`pqvault-crypto` owns fallible OS randomness, zeroizing KEK/DEK values, Argon2id
and AES-256-GCM adapters. Extension traits do not permit unknown algorithms or
fallback in the current parsers.

`pqvault-format` performs bounded serialization and crypto without filesystem
writes. Every main `.pqv` v2 save encrypts the complete model using AES-256-GCM
with a fresh DEK, nonce and generation ID. A signed ML-KEM-768 envelope protects
the DEK; its authenticated context binds the header and ciphertext. Expected
owner keys come from the authenticated local package, not a file-supplied key.
Signature, wrapping/body AEAD and model validation precede session admission.
Unknown formats/suites, wrong or missing keys, tampering and old development v1
reject. There is no main password-only reader, v1 migration or intermediate v1
save layer. See [CRYPTO_SPEC.md](CRYPTO_SPEC.md) and
[LOCAL_PQC_V2_SPEC.md](LOCAL_PQC_V2_SPEC.md).

The same format crate owns `OwnerKeys` and a separate encrypted 320-byte package.
Argon2id derives a KEK from the master password to protect that package, with
bounded authenticated parameters and defaults of 64 MiB/3/1. It does not add a
password-wrapped DEK bypass to the main file. Seeds/private keys stay Rust-owned;
Kotlin sees package ciphertext, public fingerprints and opaque handles.

`pqvault-pqc` supplies final ML-KEM-768, ML-DSA-65 and recipient-bound authenticated
DEK exchange for both mandatory main-file protection and library transfer. Exact
algorithms/vector evidence are in [PQC_DEPENDENCIES.md](PQC_DEPENDENCIES.md).
Hybrid and SLH-DSA remain unsupported; no experimental substitute is used.
Algorithm/vector compliance is not FIPS module validation or an application audit.

`pqvault-kdbx` treats external KeePass files separately. Tested compatibility and
preservation limits are in [KDBX_COMPATIBILITY.md](KDBX_COMPATIBILITY.md); KDBX
import and sharing/identity management are not current application UI workflows.

## Native ownership and session admission

`pqvault-ffi` stores bounded, opaque positive handles for pending owner keys and
vault sessions. Create/unlock/receiveShare consume the attempted key handle once,
including failures. A successful session retains the validated plaintext model
and `OwnerKeys`, without a permanent master-password copy or working KEK/salt/KDF
context. Every save produces fresh v2 ciphertext using temporary DEK material.
Mutexes serialize stores; panics cannot unwind across JNI.

JNI bounds and wipes password/seed inputs on success and failure; native owners
zeroize secret buffers. Snapshot metadata omits password fields; reveal releases
one selected password as mutable bytes. Sanitized failures contain no password/key
values. Platform Strings, IME and compiler/dependency copies make physical erasure
best-effort rather than guaranteed.

## Android keys, files and lifecycle

CreateDocument/OpenDocument select files; native work and document IO run on
Dispatchers.IO. `PqcKeyStorage` persists only the encrypted owner package under
`noBackupFilesDir/pqc/`, outside `.pqv`, recovery and Android backup. Creation
requires fresh repeated master input and authenticated exact-byte staged/final
read-back with atomic publication before a vault is created. Existing-file open
uses file fingerprints only as untrusted lookup hints, then authenticates the
package, expected owner keys, signature, AEAD and model before accepting a candidate.
Main biometric unlock is unavailable; retained biometric stubs reject and wipe
inputs. They do not authorize v2 or supply a fallback.

`VaultFileStorage` stages encrypted v2 pending/previous recovery, detects observed
external changes and verifies provider writes. Failure locks the session and
permits recovery into a separate empty destination. SAF does not promise atomic
write/CAS/cancellation: an already-started ciphertext write can finish after lock.
Epoch checks prevent late state admission and writes that have not yet started.
An explicit internal-file action remains, but old v1 files are unsupported and
are not automatically converted/deleted. See [FILE_STORAGE.md](FILE_STORAGE.md).

`NativeSessionLease` owns pending input/key/vault handles independently of provider
IO. Positive results are adopted before cancellation boundaries; stale or failed
outputs close. Manual lock, ViewModel clearing and pending-operation background
exit invalidate local state immediately and queue native cleanup without waiting
for a provider. A finite independent cleanup scope survives ViewModel clearing to
close late native results. Already-running native work can delay physical close.
Only an established session may retain its model/owner keys for the configured
background grace, default 30 seconds and range 0–300. See [AUTO_LOCK.md](AUTO_LOCK.md).

Copying a saved `.pqv` preserves the same-private-key requirement; it carries no
private package. File plus master alone cannot recover keys after package/phone/
app-data loss. No key export/import or key-loss recovery workflow exists.
The earlier [personal-archive proposal](PERSONAL_PQC_BACKUP_SPEC.md) is historical;
only its packet layout was reused.

No analytics/crash reporter or INTERNET permission is configured. FLAG_SECURE and
backup settings are mitigations, not protection against a compromised OS/keyboard.
Linux UI, Autofill and synchronization remain future work. Current host/static APK
evidence is in [PQC_V2_VERIFICATION.md](PQC_V2_VERIFICATION.md); instrumentation is
compiled only, and device runtime/professional-audit acceptance remains open.
