# User-selected vault files

**Goal:** On startup show Create/Open actions; use Android's document picker to
select a new encrypted `.pqv` file location or an existing vault, then persist
edits to that same selected file. The user explicitly requests implementation.

**Architecture:** Keep Rust/JNI crypto unchanged. Introduce a Kotlin document
storage boundary, a ContentResolver adapter and encrypted local recovery copies.
ViewModel owns a selected URI and read-only/new-file state. Activity owns
CreateDocument/OpenDocument launchers. Use the existing design and native controls.

**Constraints:** No broad storage permission, plaintext persistence or automatic
overwrite on open. A picker cancellation returns to the initial screen. Master
password entry follows file selection so no password survives a picker/background
transition. Existing private-vault users retain an explicit legacy open action.
External document saves cannot promise atomic replacement for every provider:
retain encrypted original/pending recovery copies, reject observed concurrent changes and
verify the write; never automatically overwrite third-party data on failure. On failed save lock the native session and retain recovery data.

- [x] Write executable JVM storage tests first: creation in selected file,
  open without mutation, save same file, wrong/oversized input, refusal to
  overwrite a nonempty create target, external-change conflict, failed/partial
  write recovery and read-only behavior. Exercise actual temporary files and JNI
  for a full encrypted create/save/reopen roundtrip.
- [x] Run tests against missing implementation to observe failure, implement
  platform-independent storage and run tests to green.
- [x] Add ContentResolver document IO, bounded input, persisted read/write grants,
  display-name metadata and encrypted app-private recovery storage.
- [x] Refactor ViewModel to explicit selected document; retain background lock,
  generation checks, cancellation cleanup and native handles. Opening a file
  never reseals/overwrites it; saving only targets the selected URI.
- [x] Add start Create/Open buttons and system document launchers. Preserve a
  legacy private-file action, show filename/read-only state, disable mutations
  for read-only selections and handle picker cancellation/back navigation.
- [x] Update instrumentation regressions for the new initial flow and selected
  documents, compile them without claiming device execution.
- [x] Run JVM tests, required Rust checks, APK build/signature/native alignment
  verification, CodeGraph sync/status and scoped code review.
- [x] Update README/development/security documentation with external-provider
  save semantics and verification evidence; deliver updated APK in Download.
