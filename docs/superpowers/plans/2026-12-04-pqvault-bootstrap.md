# PQVault Implementation Plan

> **For agentic workers:** Use subagent-driven-development for independent components; execute environment setup and integration in this session. Track results in `docs/IMPLEMENTATION_STATUS.md`.

**Goal:** Build and verify the Android-first PQVault bootstrap in the supplied specification.

**Architecture:** Six independent Rust crates, a versioned encrypted local file,
a signed ML-KEM key-transfer envelope and a Compose client through JNI.

**Tech Stack:** Rust 1.94.0, Argon2id, AES-256-GCM, RustCrypto ML-KEM and ML-DSA,
Serde, Zeroize, keepass-rs, Kotlin, Compose, JDK 17, Gradle wrapper.

**Spec:** `docs/superpowers/specs/2026-12-04-pqvault-design.md` and the original bootstrap document.

## Global Constraints

- Never use real secrets or claim audited/production-ready security.
- Direct dependencies use exact versions; commit Cargo.lock and Gradle verification inputs.
- Fail closed on unknown versions/algorithms, invalid parameters and oversized input.
- No experimental hybrid crypto for user data; document the deferred standard.
- Keep each worker inside its assigned crates; do not change root dependencies without coordinating.
- Write behavioral tests first, observe failure, implement, verify and self-review.

### Task 1: Local vault model, cryptography and versioned format

**Files:** `crates/pqvault-core/{Cargo.toml,src/lib.rs,tests/model.rs}`,
`crates/pqvault-crypto/{Cargo.toml,src/lib.rs,tests/crypto.rs}`,
`crates/pqvault-format/{Cargo.toml,src/lib.rs,tests/vault.rs}`.

**Interfaces:** Core exports serde-compatible `Entry` with `id: String`,
`title`, `username`, `password`, `url`, `notes`, `category: Option<String>`,
`created_at: u64`, `modified_at: u64`; `Category { id, name }` and
`Vault { entries: Vec<Entry>, categories: Vec<Category> }`. CRUD validates
references and uniqueness, timestamps, lengths and clears secrets on drop.
Format exports `KdfParams::default()`, `seal(&Vault, &[u8], KdfParams) -> Result<Vec<u8>>`,
`open(&[u8], &[u8]) -> Result<Vault>`, and
`change_password(&[u8], &[u8], &[u8]) -> Result<Vec<u8>>`.
Crypto exports `SecretKey` wrapping zeroized `[u8;32]`, validated KDF params,
AES-GCM helpers and random DEK generation; coordinate final API in report.

- [x] Write tests for CRUD, roundtrip, wrong password, tamper, invalid versions,
  unknown algorithms, truncation, input bounds, rotation and fresh salt/nonces.
  Example contract: `assert!(open(&seal(&Vault::default(), b"test-only", KdfParams::default()).unwrap(), b"wrong").is_err());`
- [x] Run `cargo test -p pqvault-format -p pqvault-core -p pqvault-crypto` to observe missing behavior.
- [x] Implement bounded versioned serialization and authenticate all metadata.
  Password rotation must preserve entries and invalidate the old password.
- [x] Run tests and `cargo clippy -p pqvault-core -p pqvault-crypto -p pqvault-format --all-targets -- -D warnings`.
- [x] Report implemented API, validation evidence, known limits and changed files.

### Task 2: Final-standard PQC and authenticated key transfer

**Files:** `crates/pqvault-pqc/Cargo.toml`, `src/{lib.rs,kem.rs,signature.rs,transfer.rs}`, `tests/`, `tests/vectors/`, `docs/PQC_DEPENDENCIES.md`.

**Interfaces:** Standalone crate uses workspace libraries, zeroized key material
and opaque private keys. Expose ML-KEM key generation/encapsulation/decapsulation,
ML-DSA-65 sign/verify, and end-to-end signed DEK sharing. Receiver requires an
externally trusted sender public key; do not trust an envelope's embedded key.

- [x] Research exact dependency maturity, license, final FIPS compliance and APIs.
- [x] Download independent NIST ACVP keyGen and encapDecap vectors; record source
  URL, revision, digest, tcId and provenance without changing expected values.
- [x] Write tests for vector keygen, encapsulation, decapsulation, malformed
  length/key, implicit rejection, signed transfer, wrong recipient and tampering.
- [x] Run `cargo test -p pqvault-pqc` to observe failure; implement real algorithms
  and HKDF/AES-GCM authenticated transfer with domain separation and strict bounds.
- [x] Reserve separate SLH-DSA and hybrid interfaces returning Unsupported.
- [x] Run PQC tests/Clippy, report exact supported algorithms and protocol limits.

### Task 3: JNI sessions and Android client

**Files:** `crates/pqvault-ffi/{Cargo.toml,src/lib.rs,tests/}`, `android/`, `scripts/`.

**Interfaces:** Kotlin `object NativeBridge` loads `pqvault_ffi` and declares
`external fun create(password: ByteArray): Long`, `unlock(data: ByteArray, password: ByteArray): Long`,
`snapshot(handle: Long): String`, `upsert(handle: Long, entryJson: String): Unit`,
`remove(handle: Long, entryId: String): Unit`, `save(handle: Long, password: ByteArray): ByteArray`,
`close(handle: Long): Unit`. `snapshot` excludes passwords; `reveal(handle, id): ByteArray`
releases one selected password; JNI errors become sanitized Java exceptions.

- [x] Write Rust tests for sessions, invalid handles, CRUD, locked access,
  password redaction and persisted vault reopening; run to observe failure.
- [x] Implement fallible bounded JNI boundary and test actual JVM linkage.
- [x] Configure pinned AGP/Kotlin/Compose/Gradle wrapper; JVM tools only from
  official upstream. Android minSdk 26, compileSdk 35, arm64-v8a.
- [x] Implement unlock/create, list/search, detail with controlled reveal,
  create/edit, settings, lock and light/dark themes; no real demo secrets.
- [x] Run blocking IO/crypto on Dispatchers.IO; use generation invalidation for
  background lock; never save secret state to bundles or logs.
- [x] Document Iced feasibility, build prerequisites, Keystore and Autofill limits.
- [x] Build native Android library and run `./gradlew :app:assembleDebug`, record
  the exact result and any host-architecture blocker.

### Task 4: KDBX exchange and preservation reporting

**Files:** `crates/pqvault-kdbx/{Cargo.toml,src/lib.rs,tests/}`, `tests/fixtures/`, `docs/KDBX_COMPATIBILITY.md`.

**Interfaces:** Consume the core Entry/Vault model. Export `import`/`export`
functions with explicit warnings and confirmation for lossy conversion.
Use keepass-rs 0.18.5, preserve parsed original data separately where possible.

- [x] Research concrete 3.x/4.x library support and unsupported features.
- [x] Write tests against independent synthetic upstream KDBX fixtures and an
  exported database, including wrong password and source immutability.
- [x] Run tests to observe failure, implement bounded non-destructive import
  and confirmed export; warnings must name fields/groups/history/attachments.
- [x] Verify roundtrip values and actual versions; publish a scoped compatibility table.

### Task 5: Final integration, CodeGraph and evidence

**Files:** `README.md`, `docs/{ARCHITECTURE,THREAT_MODEL,CRYPTO_SPEC,ROADMAP,DEVELOPMENT,IMPLEMENTATION_STATUS}.md`, `.codegraph/`, CI configuration.

- [x] Review integration and security-sensitive data flow with a reviewer.
- [x] Fix actionable findings and run `cargo fmt --all -- --check`,
  `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test --workspace`.
- [x] Initialize CodeGraph after source creation and verify indexed symbols.
- [x] Save toolchain/environment and test/build results; document remaining
  architectural interfaces and unavailable environment components accurately.
- [x] Report tree, versions, tests, APK result, commands and security limitations
  in the four completion categories requested by the bootstrap document.
