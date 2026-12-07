# Cryptographic specification — prototype v1

No production or audit claim. Algorithm implementations follow published
standards; the application's file and transfer protocols require independent review.
No automatic fallback, self-designed cipher or experimental hybrid combiner.

## Local protection

1. Generate independent random salt16, DEK32 and two distinct nonce12 values
   through fallible OS entropy.
2. Argon2id v0x13 derives KEK32 from the nonempty master-password byte sequence.
   Defaults: 65536 KiB, 3 iterations, 1 lane. Parameters are authenticated in
   the file and validated before allocation. Parser ranges: 8192–131072 KiB,
   1–10 iterations, 1–4 lanes. Lower accepted values are compatibility limits,
   not the recommendation for new user vaults.
3. AES-256-GCM encrypts the DEK under KEK with the wrapping nonce and base-header
   AAD, producing32 ciphertext bytes +16 tag bytes.
4. AES-256-GCM encrypts the serialized vault under DEK with the body nonce and
   the entire header (including wrapped DEK) as AAD. Authentication completes
   before JSON is parsed. Master bytes are not Unicode-normalized silently.

```text
Master password → Argon2id → KEK → decrypt wrapped DEK
                                        ↓
                                  AES-256-GCM → Vault
```

Secret keys, decrypted JSON, Argon2 work memory and model Strings use Zeroize
where supported. Plaintext serialization reserves its bounded capacity to avoid
Vec reallocations freeing earlier plaintext copies. These measures are best-effort;
THREAT_MODEL.md lists unavoidable copies and dependency scratch limitations.

## Local wire format

Little-endian fields, exactly one ciphertext body, no trailing bytes:

| Offset | Bytes | Value |
|---|---:|---|
|0|8|ASCII `PQVAULT` followed by NUL|
|8|2|format version1|
|10|2|scheme1 (password-wrapped DEK)|
|12|2|cipher1 (AES-256-GCM)|
|14|2|KDF1 (Argon2id v19)|
|16|2|KEM0 (absent in local scheme)|
|18|2|signature0 (absent in local scheme)|
|20|4|Argon2 memory KiB|
|24|4|Argon2 iterations|
|28|4|Argon2 parallelism|
|32|16|salt|
|48|12|wrapping nonce|
|60|12|body nonce, different from wrapping nonce|
|72|8|body ciphertext length, including GCM tag|
|80|48|wrapped DEK and GCM tag|
|128|variable|encrypted JSON and GCM tag|

Wrapping AAD=bytes0–79; body AAD=bytes0–127. Maximum plaintext16 MiB,
maximum file16 MiB+144 bytes. Empty/truncated files, invalid IDs, impossible
lengths, forbidden KDF costs and unknown algorithms/versions reject before KDF.
Untrusted header inspection is not authentication.

## Password changes and migration

`change_password` authenticates the old file and retains its DEK. A fresh salt
and two fresh nonces rewrap the DEK and reencrypt the body because its AAD changes.
The caller receives a new complete file; the source is untouched. JNI normal saves in Android0.6.0 use the working-key lifecycle described below.

Future algorithm migrations must write a separate destination, keep a backup,
validate every retained record and new crypto configuration, and require explicit
user confirmation. No migration implementation exists; unknown IDs fail closed.
An authentic old file can still be replayed: monotonic rollback detection is absent.

## Сессия без постоянного мастер-пароля — 0.6.0

`open_session` возвращает модель и непрозрачный `VaultKey` только после полной
аутентификации заголовка, тела и проверки модели. `VaultKey` хранит KEK32
(SecretKey/Zeroizing), исходную salt16 и исходные допустимые KDF-параметры.
Пароль не сохраняется в Session; VaultKey не клонируется/не сериализуется/не логируется.
Узкий opt-in biometric API выдаёт временный binary KEK только после fresh master
и проверки контекста текущей сессии; на диске он хранится лишь зашифрованным.
При создании KEK выводится один раз из пароля и новой соли; значения по умолчанию
не меняются. При открытии сохраняются параметры старого файла, без автоматической
смены KDF или перезаписи исходника.

Каждый session save генерирует новый DEK32 и новые wrapping/body nonce12,
строит header0–79 с актуальной payload length, шифрует новый DEK под KEK,
затем тело под DEK с AAD0–127. Соль/KEK при session save остаются прежними.
DEK/JSON нужны временно и zeroizing; постоянные данные сессии — модель и KEK.
Только DEK или прежний wrapped DEK были бы недостаточны: v1 wrapping AAD включает
меняющуюся длину и body nonce. Независимый `seal` и `change_password` сохраняют
свежую соль; `change_password` сохраняет исходный DEK по прежнему контракту.

Wire format остаётся **v1**, KEM0/signature0; читатель0.5.1 с той же моделью может открыть новые
файлы. Миграция не требуется. Утечка KEK даёт доступ к файлам под этим контекстом;
удаление пароля не защищает открытую память от root/OS. Nonce случайные96бит,
уникальность вероятностная; режим не предназначен для неограниченного числа
обёрток под одним KEK. Очистка памяти best-effort, в том числе для временных
парольных Strings/IME и копий библиотек. См. LOCAL_BACKUP_AND_KEYS.md.

## Recipient key exchange

The PQC component implements final FIPS 203 ML-KEM-768, not draft Kyber. It is
used to encapsulate a shared secret for a recipient, then derive a32-byte wrapping
key through HKDF-SHA-256 (RFC5869) with protocol domain separation and recipient/
context binding. AES-256-GCM wraps a DEK; ciphertext, public metadata and a sender
signature form the transfer envelope. ML-KEM alone does not authenticate senders.

Sender authentication is final FIPS 204 ML-DSA-65 where available. Verification
requires an externally trusted sender public key, never trust-on-first-use of a
key embedded in an attacker-controlled envelope. Signature/AAD cover transfer
metadata and encrypted key; malformed or modified input fails before releasing
the DEK. Exact supported APIs, domain labels, key lengths and NIST vector
provenance are specified in PQC_DEPENDENCIES.md and the source.

ML-KEM's implicit rejection of a same-length invalid ciphertext intentionally
returns a pseudorandom secret instead of a validity oracle. An envelope GCM tag
or signature then fails, so that secret cannot release a protected DEK. Invalid
lengths/public-key encodings must fail before library conversions.

The bootstrap does not implement sender identity enrollment, revocation, replay
tracking, network transport, sharing UI or persisted PQC identity recovery.
PQC library functions and integration tests do not make those product workflows
available automatically. Transfer contexts must be unique to their application
purpose and bound to the expected recipient/vault; no forward-secrecy claim for
static receiver keys. Keep key material out of logs.

## Whole-vault transfer framing

JNI `share`/`receiveShare` and SessionStore encrypt an actual vault with a fresh
random transport DEK, then authenticate and wrap that DEK using the PQC envelope.
The receiving session is saved under the recipient's new master password; the
sender's master password is never transmitted. Identity enrollment is a caller
responsibility; the Compose UI does not currently expose these library APIs.

Outer framing: bytes0–7=`PQSHARE\0`; u16 version1 at8, cipher1 at10,
nonce12 at12, u32 wrapped-envelope length4565 at24, u64 payload ciphertext
length at28; header size36. A complete PQC DEK envelope follows, then the
AES-256-GCM ciphertext body. All integers are little-endian. Payload AAD is
the36-byte header. Plaintext is bounded at16MiB and models are validated.

The expected PQC context is derived as
`SHA256(ASCII("pqvault/vault-transfer/v1\0") || caller_context32 || header36 || SHA256(payload_ciphertext))`.
All inputs have fixed size after the domain label. This binds the sender's
signature to the outer metadata/body and the caller's expected purpose. Recipient
verification never obtains identity trust from the envelope. Unknown versions,
inconsistent lengths, trailing data, altered context/body or wrong sender/recipient
fail before a session is created. This is a documented application protocol using
standard primitives, requiring specialist review; it is not claimed to be HPKE.

## Hybrid and alternative signatures

SLH-DSA (FIPS205) has a separate reserved interface and is not implemented.
Hybrid exchange must use independent ML-KEM and classical secrets with a vetted
published combiner and its exact domain separation/test vectors. The intended
candidate is the CFRG X-Wing construction (ML-KEM-768 + X25519), subject to its
current publication status and library audit. It is not the naïve XOR of secrets
and not an ad-hoc concatenation passed into a KDF. Hybrid operations return
Unsupported until a reviewed implementation and final standard are selected;
no experimental construction protects user data here.

Личные PQC-архивы одного владельца: [предложенная спецификация](PERSONAL_PQC_BACKUP_SPEC.md), пока без реализации.

## Local biometric slot — 2026-12-07

The portable v1 bytes, password KDF and both AEAD layers remain unchanged.
biometricEnroll(J[B[B)[B validates the current KEK/file wrapper and freshly
password-authenticates the complete file/model before returning 96 temporary
bytes. biometricUnlock([B[B)J validates that record/context and both complete
file AEAD layers/model before creating a session. All secret JNI inputs are
bounded and wiped, including rejected oversized arrays; native copies zeroize.
This is a narrow opt-in capability, not general JSON key export.

The fixed material/slot offsets, identifiers, 92-byte header AAD, exact size
bounds, nonce/key generation and atomic/cancellable storage are specified in
[the design](superpowers/specs/2026-12-07-biometric-unlock-design.md). The 48-byte
v1 salt/KDF/algorithm context remains stable during ordinary saves with fresh
DEKs; password/key-context changes require fresh master and enrollment.
Keystore creates a new AES256-GCM key for strong biometric authentication on
API30+, timeout0 per operation, enrollment invalidation enabled. Actual AOSP
KeyInfo factories on Android11/15 return0 when the per-use AUTH_TIMEOUT tag is
absent; KeyInfo documentation describes-1. Validation accepts these two per-use
representations and rejects positive timed windows; authentication-required,
Strong-only and enrollment-invalidation checks remain mandatory.
CryptoObject/doFinal is mandatory; phone PIN is not a fallback.
Local slots are device-bound and excluded from portable backups and device transfer.
No new cipher/KDF/dependency or fallback is introduced; real device behavior still
needs [manual acceptance](BIOMETRIC_DEVICE_CHECKS.md). Source evidence and the
pre-prompt policy correction: [bugfix report](BIOMETRIC_BUGFIX_VERIFICATION.md).
