# PQVault bootstrap design

Binding requirements: `PQVault_Android_PQC_Bootstrap.md`, supplied by the user.
The user explicitly requests immediate implementation, safe technical decisions
without questions, source files, tests and an honest APK build attempt.

This is a new architecture. Use the current directory as the project root.
Six Rust crates isolate model, local crypto, PQC, format, KDBX and JNI. Compose
is the Android UI; Iced feasibility is researched and recorded, not assumed.
No cloud, analytics, network permission or plaintext persistence.

Local format v1 uses Argon2id, a random 32-byte DEK, AES-256-GCM key wrapping
and body encryption with distinct random nonces, versioned algorithm IDs,
authenticated metadata and strict size/KDF caps. Password rotation rewraps
the DEK and reencrypts the payload if its authenticated header changes.
Unknown IDs fail closed; migration requires a separate new file and backup.

ML-KEM-768 must be executable, pinned and tested against independent final
FIPS 203 NIST ACVP vectors. Sender authentication uses ML-DSA-65 if available
in a final FIPS 204 implementation; no unauthenticated release of a shared DEK.
HKDF-SHA-256 (RFC 5869) derives the DEK-wrapping key with explicit versioned
context. The overall application protocol is a prototype requiring review.
Hybrid and SLH-DSA interfaces reject use until a vetted compatible implementation
and independent vectors are available. No custom hybrid combiner.

KDBX imports never modify their source. Keep the parsed original database
available for preservation; flattening to PQVault entries produces explicit
loss warnings. Export is gated by caller acknowledgement when features cannot
be preserved. Only tested versions/features are claimed supported.

JNI uses opaque positive session handles and mutable password byte arrays.
One application-private vault file is written atomically. Blocking crypto runs
off the UI thread. Lock invalidates native sessions, clears UI secrets and
occurs on background entry; screenshots and backups are disabled. Keystore
protects an auxiliary local device key, not the master password or recovery.
Autofill is a future extension with no fake service declaration.

Validation: Rust fmt, Clippy with warnings denied, workspace tests, native JNI
smoke test with a JVM if possible, Android target build and APK attempt. Missing
host-supported SDK tools are reported explicitly. No production security claim.
