# Architecture

PQVault is an offline Android-first prototype with a UI-independent Rust core.
The original requirements are preserved in PQVault_Android_PQC_Bootstrap.md.

```text
Compose screens → VaultViewModel → NativeBridge JNI → SessionStore
                                                   ├─ pqvault-core
                                                   └─ pqvault-format → pqvault-crypto
pqvault-pqc: authenticated recipient key transfer
pqvault-kdbx: migration with preservation/loss reporting
```

`pqvault-core` owns validated entries, categories and CRUD. UUIDs are canonical,
non-nil, unique; category references resolve; creation times survive edits.
Passwords and notes are normal Rust Strings for serialization, zeroized on drop.
Debug representations redact secrets. Public model fields are validated at CRUD
and persistence boundaries; raw construction never implies validity.

`pqvault-crypto` owns fallible OS randomness, zeroized KEK/DEK, Argon2id and
AES-256-GCM adapters. KDF/cipher traits are extension points; they cannot enable
unknown algorithms in the current file parser.

`pqvault-format` implements a fixed, bounded v1 envelope around encrypted JSON.
It performs no filesystem writes. Password rotation returns a new file and keeps
the DEK; all changed authenticated metadata is reencrypted. See CRYPTO_SPEC.md.

`pqvault-pqc` is separate from local password unlocking. It is responsible for
final FIPS 203 ML-KEM-768, sender signatures and recipient-bound DEK exchange.
Supported operations and actual vector evidence are in PQC_DEPENDENCIES.md.
Hybrid and SLH-DSA capabilities are not silently substituted with weaker schemes.

`pqvault-kdbx` handles external KeePass databases separately from the primary
format. Preservation and tested compatibility are in KDBX_COMPATIBILITY.md.

`pqvault-ffi` owns opaque positive random session handles. Native sessions keep
the unlocked model and a zeroizing KEK with its salt/KDF context (Android0.6.0).
Master bytes are no longer retained by Session; each save generates a temporary
fresh DEK and nonces and rebuilds both authenticated v1 headers. JNI overwrites
the supplied bounded password byte array; platform String/IME copies remain
best-effort, not an absolute erasure guarantee. List snapshots omit password fields; reveal releases only one
selected password as mutable bytes. Sanitized exceptions disclose no crypto details.
A mutex serializes native sessions; panics cannot unwind across JNI.

Android0.2.0 selects vault files with CreateDocument/OpenDocument. Native work and
document IO run on Dispatchers.IO. VaultFileStorage stages encrypted recovery,
detects observed external changes and verifies writes; provider writes are not
universally atomic. Failure locks the session and permits recovery to a new file.
The legacy private vault and recovery staging use app-private atomic writes.
NativeSessionLease owns pending input/handles independently of provider IO, so
background lock wipes waiting passwords and closes native sessions without waiting
for a blocked document provider. See FILE_STORAGE.md. No analytics, crash
reporter or network permission is configured. Screenshot capture and platform
backup are disabled. Runtime checks remain necessary; these settings do not
protect a compromised OS or keyboard.

The unused auxiliary Keystore provisioning has been removed. The development
source has a separate optional API30+ biometric path: native biometricEnroll
requires the current session/file key context plus a fresh master password,
then releases a temporary fixed binary KEK record. A local no-backup slot
wraps it with an auth-bound strong-biometric-only Keystore key. BiometricPrompt
uses the initialized Cipher in a CryptoObject; real decrypt and complete native
AEAD/model validation are required before a handle/candidate is accepted.
Slot codec/storage, Keystore operations, prompt adaptation and request/secret
ownership are separate components. Epoch/source/foreground checks cancel stale
work; busy biometric operations lock immediately on background. Stable-session
auto-lock grace is unchanged. Missing/invalidated keys never regenerate access
automatically; the master path and portable v1 remain available. Autofill is future.
See the [biometric design](superpowers/specs/2026-12-07-biometric-unlock-design.md)
and [device checks](BIOMETRIC_DEVICE_CHECKS.md); actual device policy is unconfirmed.

Локальные копии/восстановление используют существующий `.pqv` и SAF.
Кандидат файла аутентифицируется до смены текущего выбора; fixed ciphertext
экспортируется отдельно. Linux UI и синхронизация остаются будущими потребителями.
Личные PQC-архивы — только PERSONAL_PQC_BACKUP_SPEC.md, без внедрения.
