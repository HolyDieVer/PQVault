# Selected vault files (Android 0.2.0)

The initial screen always offers Create and Open. CreateDocument lets the user
choose a filename/directory for a new `.pqv` document; OpenDocument selects an
existing PQVault file. Password entry follows selection. Cancelling the picker
returns to the file actions without opening a native session.

Opening never writes/reseals the file. Successful edits save to the selected
document URI. Nonempty creation targets refuse overwrite. Read-only grants
allow viewing but disable mutations. Older private-storage vaults remain
available through an explicit legacy action and are not deleted/moved.
Direct KDBX opening/import is not part of this change.

Only document-specific Android grants are requested; no broad storage permission.
Providers may represent local, removable or user-selected remote storage. The
application has no network permission or mandatory cloud service. Providers
receive encrypted bytes, never master passwords or decrypted records. Grants
can expire/be revoked. URI/name state lives in the ViewModel; cold starts return
to Create/Open and do not persist password state.

## Save failures

Reads are bounded at16MiB+144bytes; Rust also validates the authenticated format,
versions/algorithms and KDF. Before external reads/writes, pending ciphertext is
atomically staged under app-private `files/vault-recovery/`. Previous ciphertext
is staged when available. Both copies are encrypted; filenames use SHA256 URI IDs.

The last-read ciphertext digest detects observed external changes and refuses
overwrite while preserving pending local edits. Writes truncate explicitly and
are read back/verified before success. Single-document SAF grants provide no
universal atomic replacement or compare-and-swap. Another writer can race the
check, and a partial/failed write can damage the selected file.

There is **no automatic rollback over unknown bytes**: third-party updates are
left alone. Encrypted staging remains on failure and the native session locks.
Save recovered copy opens CreateDocument for a separate destination, exports
pending ciphertext without a plaintext session, and then asks for its existing
master password. Nonempty destinations refuse overwrite.

Re-selecting a damaged original URI after restart offers recovery when its
staged copy exists. Discovery currently requires that original document URI;
loss of the URI/app data is not a complete recovery workflow. Encrypted staging
can remain after crashes/failed writes and should be treated as protected backups.
CreateDocument may leave an empty placeholder if password entry is abandoned;
externally selected documents are not automatically deleted.

## Lifecycle and validation

NativeSessionLease owns pending password bytes, native handle and epoch outside
the document mutex. Background lock immediately wipes pending master/entry input
and invalidates registration. Native handles register before provider persistence;
late cancelled handles close. Native cleanup does not wait for provider IO; an
in-flight bounded Rust operation can finish before its mutex permits close.

The UI composition is disposed onStop; secret state is never rememberSaveable.
Edit callbacks release their captures before provider IO. Blocking providers can
still delay file operations; no provider-specific timeout is promised. Physical
erasure of all Java/Compose/IME/stack copies remains best-effort.

JVM tests use real temporary files, interrupted/unavailable writers, conflicts,
encrypted recovery/export, read-only/nonempty targets and a real Kotlin JNI/Rust
encrypted roundtrip. Lease tests cover pending erasure, stale registration and
native close while a controlled file writer remains blocked. Android tests cover
startup actions, cancellation, background clearing and legacy preservation;
they are compiled, with device execution/provider UX QA still required.
