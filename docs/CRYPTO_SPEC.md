# Cryptographic specification — local PQC v2 prototype

Android 0.7.0-pqc-prototype/versionCode=12. Unaudited; synthetic data only.
Published primitives do not establish an audited application protocol or FIPS
module validation. Dependencies and exact transfer-domain constants remain pinned
in [PQC_DEPENDENCIES.md](PQC_DEPENDENCIES.md).

## Main vault KEM–DEM

The only main create/open/save scheme is ML-KEM-768 / ML-DSA-65 / HKDF-SHA-256 /
AES-256-GCM. Generate independent owner KEM and signing keys with fallible OS RNG.
Private keys never occur in `.pqv`. For each save, validate/serialize the model in
a bounded zeroizing buffer and generate a fresh DEK32, body nonce12 and
generation_id32. Encrypt the complete model under AES-256-GCM with header68 as
AAD. Encapsulate to the owner's public KEM key using the existing `share_dek`
envelope and sign it with the owner's ML-DSA key. Its application context is:

```text
SHA256(ASCII("pqvault/local-vault/v2\0") || header68 || SHA256(ciphertext))
```

The fixed-length context binds outer metadata and ciphertext to the signed
`PQVTRN01` envelope. Its HKDF salt/info, wrapping AES AAD and ML-DSA context
are unchanged from PQC_DEPENDENCIES.md. This is an application protocol using
standard primitives, not a claimed HPKE construction.

## Main wire format

All integers are little-endian; one envelope and one body, no trailing bytes.

| Offset | Bytes | Value |
|---|---:|---|
|0|8|`PQVAULT` + NUL|
|8|2|version2|
|10|2|cipher1 (AES-256-GCM)|
|12|12|body nonce|
|24|4|envelope length4565|
|28|8|body ciphertext length including tag16|
|36|32|generation_id|
|68|4565|`PQVTRN01`, version1, suite1|
|4633|variable|encrypted model and tag16|

Suite1 is ML-KEM-768 / ML-DSA-65 / HKDF-SHA-256 / AES-256-GCM. Minimum framing
4649bytes; maximum plaintext16MiB and complete file16,781,865bytes. There is no
password-wrapped main-file DEK, private seed or intermediate v1 layer.

Check size/magic/version/cipher/envelope length/exact body length before expensive
crypto. Authenticate the local package, obtain expected owner public keys, check
recipient/signer fingerprints and signature, decapsulate and verify wrapping/body
AEAD before parsing/admitting a model/session. File fingerprints are untrusted
lookup hints. A public KEM key alone never authorizes a forged vault. Correct-length
invalid KEM ciphertext retains standard implicit rejection; its pseudosecret
cannot release a DEK without successful AEAD. Wrong/missing keys, modified bytes,
unknown suites and old development v1 reject without fallback or migration.
Opening a file never reseals it automatically.

## Separate owner-key package

Android stores only encrypted 320-byte packages in `noBackupFilesDir/pqc/`, outside
`.pqv`, recovery, Android backup, Bundles, preferences, clipboard and logs.
`PQKEYB01` header128 wraps a random DEK; body176 plus tag16 contains `PQKEYS01`,
schema1/KEM1/signature1/reserved0, KEM seed64, signing seed32 and two SHA256 public
fingerprints. The exact reused packet layout is in
[PERSONAL_PQC_BACKUP_SPEC.md](PERSONAL_PQC_BACKUP_SPEC.md); that archive/recovery
proposal is historical and its product workflow is not implemented.

A nonempty master byte sequence is not silently Unicode-normalized. Argon2id
v0x13 derives KEK32 with independent random salt16; defaults 65536 KiB/3/1,
accepted bounds 8192–131072KiB,1–10 iterations,1–4 lanes, checked before allocation.
AES-256-GCM wraps DEK32 using nonce12 and header0–79 AAD, then encrypts body176
with a different nonce12 and header0–127 AAD. Magic is authenticated, never patched
after encryption. After authentication restore keys and recompute both public
fingerprints before accepting the packet. Lower KDF limits are parser bounds,
not recommendations. A weak master remains guessable if the package is stolen.

Creation uses fresh repeated master input and verified staged/final read-back
plus atomic move before the vault is created. Rust owns seeds/keys; Kotlin holds
only ciphertext, public fingerprints and opaque handles. Key handles are bounded,
consumed once by create/unlock/receiveShare and closed on failed admission.

## Session, copies and lifecycle

Sessions retain plaintext models and PQC owner keys, not permanent master copies
or password-equivalent working KEKs. Every save uses fresh temporary DEK/nonces/
generation ID. JNI secret inputs and native buffers are wiped on success and
failure; lease epochs reject stale results and close key/vault handles. The
established-session background grace0–300seconds (default 30) retains these
secrets; pending operations/manual lock invalidate immediately. Physical erasure
is best-effort across platform/dependency/stack/IME copies.

Copying a successfully saved `.pqv` preserves its v2 protection and requires the
same private keys. Neither the copy nor encrypted save recovery carries keys.
There is no key export/import, loss recovery, v1 support or main biometric unlock.
Deleting app data can destroy access to every copy. Static KEM gives no forward
secrecy; authentic older files remain replayable. generation_id is not monotonic
rollback protection.

## Recipient transfer library

JNI `share(J[B[B[B)[B` encrypts an actual validated model under a fresh transport
DEK. `receiveShare([B[B[B[BJ)J` authenticates it and consumes destination owner
keys; the received session saves using the main v2 scheme. It does not accept a
new password-only destination. Sharing/identity enrollment/revocation UI and
network transport are not implemented.

Outer transfer framing remains `PQSHARE\0`, version1/cipher1, nonce12 at12,
envelope length4565 at24, ciphertext length at28, header36. Payload AAD is
header36, plaintext limit16MiB. Expected context:

```text
SHA256(ASCII("pqvault/vault-transfer/v1\0") || caller_context32 || header36 || SHA256(payload_ciphertext))
```

The trusted sender public key comes from the caller, never an attacker-controlled
envelope. Unknown formats, lengths, context, sender/recipient or tampering reject
before session admission. Transfer version1 is distinct from rejected main `.pqv`
v1. No forward-secrecy or identity-provisioning claim is made.

Hybrid exchange and SLH-DSA remain unsupported. No new algorithm, combiner,
dependency, crypto parameter or fallback was introduced for local v2.
Independent review must cover framing, composition, dependencies, JNI and storage
before real data; [verification](PQC_V2_VERIFICATION.md) separates host evidence
from device execution.
