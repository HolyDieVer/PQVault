# Selected vault files and local keys — Android 0.7.0

Unaudited prototype, synthetic data only. Main create/open/save supports only
`.pqv` v2: mandatory ML-KEM-768 / AES-256-GCM and ML-DSA-65 signed key envelope.
Previous development v1 rejects; no migration, conversion or password-only path.

## Selection and admission

CreateDocument selects a new filename/directory; OpenDocument selects an existing
file or copy. Cancel returns to file actions without a native session. New
nonempty targets refuse overwrite. An explicit internal-file action remains,
but old internal v1 files are unsupported and are not silently rewritten/deleted.
Read-only grants permit viewing and disable mutations. KDBX import/open is not
a product workflow.

Creation prepares a separate owner-key package from the master and requires fresh
repeated input and verified atomic package persistence before native creation.
Opening reads bounded v2 framing, extracts public recipient/signer fingerprints
only as untrusted package-lookup hints, authenticates that package with the master,
then verifies expected keys, envelope signature, AEAD and model. A copied file
requires the same corresponding local private keys. No candidate becomes active
before these checks; wrong/missing package/key/master, tampering or unknown format
leaves the source unmodified and permits returning to the current document.

Opening never reseals a file. Successful edits save to the selected URI. Only
single-document SAF grants are requested, with no broad storage/INTERNET permission.
A selected provider may be local, removable or remote. It receives ciphertext,
not master, keys or plaintext records. Grants can expire. URI/name state lives in
the ViewModel; cold starts do not restore passwords or unlocked sessions.

## Owner-key persistence

`PqcKeyStorage` stores encrypted 320-byte `.pqkeys` packets under
`noBackupFilesDir/pqc/`. Seeds/private keys remain Rust-owned. The package is
protected by Argon2id → KEK → random DEK → AES-256-GCM, defaults 64 MiB/3/1, with
bounded authenticated parameters. Staged bytes are read back, atomically moved,
and final bytes verified against the freshly authenticated package/fingerprints
and current epoch. Atomic move support is required; no unsafe rename fallback.
Candidate filenames are the hex encoding of exactly 64 fingerprint bytes under
the fixed app-private directory. Reads require exactly 320 bytes, no trailing
bytes and `PQKEYB01` magic; native authentication and expected fingerprint checks
remain the trust boundary. Creation checks for an existing target before atomic
publication and rejects mismatched staged/final read-back. Files use ordinary
platform streams; no separate no-follow or file-type policy is imposed.

The packet stays outside `.pqv`, save recovery, Android backup, preferences,
Bundles, clipboard and logs. Kotlin receives encrypted packet/public fingerprints/
opaque handles, never private seeds. There is no key export/import or key-loss
recovery workflow. Main biometric unlock is unavailable.

## Verified saves and encrypted recovery

Complete v2 reads are bounded at16,781,865bytes (16MiB plaintext model plus fixed
framing/envelope/tag); Rust repeats framing and crypto checks. Every save has fresh
DEK/nonces/generation ID and remains v2; no plaintext or intermediate v1 is staged.
Pending ciphertext is atomically staged under `files/vault-recovery/`; previous
ciphertext is retained when available. Filenames use SHA256 URI IDs.

A last-read digest refuses observed external-change overwrites while preserving
pending edits. SAF writes explicitly truncate and require read-back verification.
There is no universal atomic replacement/CAS/cancel contract: another writer can
race the check, or a partial provider write can damage the selected document.
Unknown bytes are never automatically rolled back. Save failure retains encrypted
staging and locks the native session. Cleanup failure after verified save is
reported separately, without rollback; missing staging is harmless.

After **Зберегти**, copy the saved `.pqv` with a file manager. There is no separate
ordinary backup-export button/snapshot. Unfinished editor input is excluded.
`exportRecovery` writes pending v2 ciphertext to a separate empty destination with
verified read-back, without an unlocked model or private package. It does not
change source or remove source pending recovery. Partial/read-back failures are
not success. Reselecting the original URI after restart can discover staging;
losing URI/app data is not a complete recovery workflow.

**File copies and recovery preserve data, not missing private keys.** The same
local key package and its master are required to reopen. Losing the package/phone
or deleting app data can lose access to every copy. File plus master alone cannot
restore keys; moving a file to another device does not provide its private key.

## Lifecycle and verification limits

`NativeSessionLease` owns pending master bytes, key/vault handles and epoch outside
the document mutex. Returned positive keys register before cancellation boundaries;
create/unlock consumes them once. Stale/failing operations close still-owned
outputs. Background exit clears input/reveal state immediately; pending create/
unlock/save locks immediately. Established sessions hold model/PQC keys for the
configured0–300second grace (default 30). Manual lock is immediate.

Epoch checks after provider reads prevent not-yet-started writes and late state
admission. Already-started provider writes can finish with ciphertext after lock.
Native cleanup does not wait for provider IO, though already-running bounded native
work can delay physical close. The independent cleanup scope survives ViewModel
clearing for late native results. UI composition is disposed onStop; secrets are
not rememberSaveable. Physical JVM/Compose/IME/stack erasure is best-effort.

Host JVM tests cover actual files/JNI, provider failure/conflict/read-only/nonempty
cases, key/package authorization, lease races, recovery and copied-file reopening.
Instrumentation is compiled only, not device-executed. Provider UX/lifecycle and
optimized release runtime acceptance remain open; see
[PQC_V2_VERIFICATION.md](PQC_V2_VERIFICATION.md).
