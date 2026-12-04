# Legacy vault fixture without icon fields

`legacy-icons-0.3.pqv` was generated on 2026-12-04 with the unchanged pre-icon
`pqvault-core` Entry/Category models and `pqvault-format::seal`, before adding
`icon_id` to either model. The serializer therefore omitted both icon fields.
It is a real authenticated encrypted local-format v1 file, not JSON modified
after sealing. No production cryptographic code was changed to generate it.

Synthetic master password: `legacy-test-only`.
Synthetic entry: `Synthetic account`, password `fixture password`, username
`fixture user`, URL `https://example.invalid/fixture`.
Category: `Synthetic group`, ID `33333333-3333-4333-8333-333333333333`.
KDF for the test fixture only: Argon2id, memory_kib=8192, iterations=1,
parallelism=1. Production save parameters remain unchanged.

The format test opens this historical file, checks default key/folder IDs,
keeps group membership/password, and saves/reopens it with the new model.
