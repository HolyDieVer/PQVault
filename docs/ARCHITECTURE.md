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
the unlocked model and zeroized master bytes needed for encrypted saves. The
Android caller holds no master password after unlock; JNI overwrites the supplied
bounded byte array. List snapshots omit password fields; reveal releases only one
selected password as mutable bytes. Sanitized exceptions disclose no crypto details.
A mutex serializes native sessions; panics cannot unwind across JNI.

Android runs native work on Dispatchers.IO and file writes through AtomicFile in
application-private storage. On failure to persist a mutation, the session is
closed and the previous disk file can be reopened. Background lock immediately
clears UI state and invalidates pending operations by generation, then disposes
native sessions after any in-flight operation completes. No analytics, crash
reporter or network permission is configured. Screenshot capture and platform
backup are disabled. Runtime checks remain necessary; these settings do not
protect a compromised OS or keyboard.

DeviceKey provisions a reserved auxiliary AES-256 key in Android Keystore. It
does not wrap the vault or store a password in this bootstrap. Device-bound
unlock/biometrics and Autofill are future interfaces, not delivered features.

Linux UI, synchronization and recovery are future consumers of the same crates.
