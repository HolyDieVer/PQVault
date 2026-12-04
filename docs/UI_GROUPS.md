# Compact UI, groups and icons — Android 0.4.0

Prototype for synthetic data only. This change extends existing categories; it
creates no second grouping model, no nesting and no group deletion operation.

Design: the vault opens a group list, with All entries and Ungrouped destinations.
A compact action bar exposes Settings, Add entry and Add group. Inside a group,
Back returns to the group list; entry editing chooses a category ID or null.
Group editing keeps the ID and membership stable. Password copy sits beside the
hidden/revealed password and stays available in read-only mode. Generator actions
wrap on narrow screens; all controls have at least 48dp targets and Ukrainian
labels. Existing light/dark semantic theme colors remain in use.

Icons: local vector assets with stable icon_id strings inside encrypted JSON.
Missing IDs default to key (entry) and folder (group). Unknown IDs render the
context default. IDs have bounded validation; no network icon fetching.
Brand asset provenance and license notices live in docs/ICON_LICENSES.md.

Implementation/checklist:
- [x] Rust: defaulted icon fields, category upsert retaining entries, bounded JNI;
  model tests, encrypted save/reopen and missing/unknown icon tests.
- [x] Android: snapshot models, ID-based membership, protected category mutation;
  group navigation/editor, local icon picker, compact copy and generator actions.
- [x] Verification: JVM JNI roundtrip and membership tests; Compose accessibility,
  48dp, read-only, lock and responsive/theme instrumentation tests.
- [x] Release: versionCode 4 / 0.4.0-prototype; check.sh, build-apk.sh;
  verify signature and previous signer, copy APK into /sdcard/Download;
  codegraph sync/status and document actual device-test availability/results.

Existing document/recovery persistence, lease epochs, secret-buffer cleanup,
clipboard ownership and lock handling are retained. No pinned dependency changes.

Compatibility is backwards reading: 0.4.0 reads older .pqv JSON without icon_id.
Older app versions with deny_unknown_fields may reject vaults saved by 0.4.0.
There is no cryptographic algorithm/header version change and no schema downgrade.
Icon IDs allow1–64 ASCII letters, digits, underscores or hyphens. Unknown valid
IDs are retained in the encrypted model and safely resolved only for display.

The read-only test provider is included only in the separate test APK, serves
synthetic ciphertext and refuses write modes. The distributable app has no such
provider or fixture assets.

Final evidence and exact APK/hash/signer: [APK_0.4.0_VERIFICATION.md](APK_0.4.0_VERIFICATION.md).
58 Rust tests + JNI smoke and32 JVM tests passed. Android instrumentation
compiled/packaged only; viewport/theme/font tests were not executed or rendered
on a device because ADB has no connected device.
