# KeePass exchange: tested scope and limits

Dependency: `keepass = 0.18.5`, MIT, exact version in the crate manifest and
workspace lockfile. Upstream README describes KDB/KDBX3/KDBX4 parsing and
**experimental KDBX 4.1 writing**. This prototype does not claim full KeePass
compatibility or audited security. No PQC metadata is inserted into standard KDBX.

## Executable API

`import(bytes, password, ImportPolicy::TrustedSource)` parses a previously vetted
source, validates its projection and returns `ImportedDatabase`. `Untrusted`
explicitly refuses parsing. Input bytes are borrowed and never modified; the
crate performs no filesystem writes. Caller owns file permissions and backups.

`ImportedDatabase::preserved()` retains the parsed KeePass `Database` with fields,
groups, attachments, history and metadata supported by the dependency.
`vault()` exposes a borrowed preview of the primary-model projection.
`warnings()` lists losses; `project(true)` returns a clone only after explicit
acknowledgement. A UI must display those warnings before confirming conversion.
There is no automatic merge of subsequent PQVault edits back into the retained
KeePass model.

`export(vault, password, true)` writes the supported primary fields to a new KDBX
4.1 byte vector. The boolean acknowledges the upstream experimental-writer
status; false refuses export. It uses AES-256-CBC, protected password/notes,
ChaCha20 inner protection and Argon2id v19 (64 MiB, 3 iterations, 1 lane), with
fresh dependency-generated randomness. Categories become direct child groups.
Identifiers and creation/modification timestamps survive the tested roundtrip.
Exported bytes are uncompressed; no source path is overwritten.

`export_preserved(password, true)` saves the retained parsed model only when its
source is already KDBX 4.1. The tested rich model retains history and attachments.
KDBX 3.1/4.0 sources refuse this operation instead of silently upgrading their
format. Unknown fields dropped by the dependency cannot be reconstructed, so
original source bytes must always be kept as the authoritative backup.

## Compatibility evidence

Independent upstream fixtures are vendored under `tests/fixtures/kdbx/`, pinned
to commit `27f250c306a1487430ed7d1829f0253fa31de378` of
https://github.com/sseemayer/keepass-rs . URLs, SHA-256 values, public synthetic
fixture password and upstream MIT license are included there. Expected 3.1/4.0
entry counts and attachment bytes are based on upstream fixture assertions;
4.1 contains two synthetic entries. A separate programmatic fixture exercises
history and attachments and a primary-model export exercises every supported field.

| Input/output | Verified behavior | Limits |
|---|---|---|
| KDBX 3.1, AES-KDF/AES | Six-entry sample; correct/wrong password; source immutability | Trusted origin required; output upgrade not implicit |
| KDBX 3.1 attachments | `a.txt` = `alpha`; two entries; loss warning and acknowledgement | Attachments stay in retained model, not PQVault entries |
| KDBX 4.0, Argon2id/AES | Two entries; correct/wrong password | Trusted origin required; preserved export refuses version change |
| KDBX 4.1, AES-KDF/AES | Two-entry upstream fixture; retained parsed model equality after export/reopen | Writer remains experimental; no external client validation |
| KDBX 4.1 export, Argon2id/AES | UUID, title, login, password, URL, Unicode/newline notes, category and timestamps | Primary-model fields only |
| KDBX 4.1 history/attachments | Old/current password and attachment bytes retained; warning gate; parsed-model equality after reexport | Synthetic programmatic fixture, not a comprehensive interoperability suite |
| Other KDB/KDBX minors/ciphers, keyfiles, hardware challenge response | Not enabled/tested | Fail closed or outside this API |

## Explicit projection warnings

Projection does not preserve database/plugin/custom-icon metadata, group settings
or parent hierarchy, arbitrary custom entry fields, attachments, entry history,
tags/autotype/icons/expiry/custom data/advanced entry settings, recycle-bin and
deleted-object status. Nested groups become flat categories. Recycled entries
can appear as ordinary category entries: the corresponding warning must be shown.
Missing titles receive an explicit imported label; missing, pre-epoch or reversed
timestamps are normalized and flagged. Invalid/duplicate/noncanonical identifiers
or oversized primary fields refuse conversion rather than silently losing data.

## Resource and secrecy limitations

Before invoking the dependency, preflight enforces:

- Encrypted input <=16 MiB and outer header <=64 KiB.
- Only tested KDBX 3.1/4.0/4.1 with AES outer cipher; valid TLV lengths and no duplicate fields.
- Valid bounded variant dictionaries, exact numeric widths/types and no duplicate keys.
- Recognized AES-KDF or Argon2d/Argon2id IDs, 32-byte salts, AES rounds1–1,000,000,
  Argon memory8 KiB–128 MiB, iterations1–10, lanes1–4, versions0x10/0x13.

Preflight is unauthenticated metadata checking, not a trust/authentication result.
The upstream implementation still decompresses GZip and inline compressed
attachments using unbounded allocation and parses complete XML/plaintext buffers.
Therefore arbitrary hostile files are **not supported**: `ImportPolicy::Untrusted`
refuses them. A filename, successful authentication or a user-supplied password
alone does not establish safe origin. Android import is not exposed until bounded
decompression/XML budgets or isolation have been implemented.

Primary-model export additionally caps1000 entries,100 categories and1 MiB of
aggregate field/category text before dependency serialization; returned output is
capped16 MiB. Preserved-model export inherits the trusted-source memory limits.

Primary passwords/notes are zeroized on drop, and the wrapper additionally clears
current unprotected KeePass entry fields/attachment buffers it can mutate.
Upstream protected values use secrecy/zeroize. Complete erasure of upstream XML,
unprotected historical fields, metadata, key-derivation memory and intermediate
copies is not guaranteed. Do not log `preserved()` or its upstream Debug output.

Remaining work: safe hostile-file parsing; Android warning/SAF import-export UI;
keyfile/challenge-response coverage; external KeePass/KeePassXC interoperability;
unknown-field retention beyond the upstream parsed model; security audit.
