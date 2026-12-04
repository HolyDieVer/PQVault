# Roadmap

The initial foundation is evaluated by executed tests, not by interfaces alone.
IMPLEMENTATION_STATUS.md records its actual capabilities and environment results.

1. Finish device validation: install a test APK manually, exercise all screens,
   rotation/background races, maximum font sizes, light/dark/landscape, IME and
   accessibility behavior; run instrumentation on a disposable synthetic vault.
2. Harden import: enforce KDBX decompression/KDF budgets, independent 3.x/4.x
   feature-rich fixtures, attachments/history preservation and explicit loss UI.
3. Native `.pqv` creation/opening and encrypted recovery export now use SAF.
   Add KDBX warning/import UI and routine backup/export; verify recovery across
   more providers and device lifecycle transitions.
4. Build audited sharing workflows around final ML-KEM/ML-DSA APIs: sender key
   enrollment, fingerprints, identity recovery/revocation and replay protection.
5. Adopt a reviewed standardized hybrid KEM and SLH-DSA only with independent
   vector evidence, compatibility/version IDs and explicit migrations.
6. Design opt-in Keystore-bound wrapping/biometric unlock, with a portable
   master-password recovery path. Provisioning a key alone is not that feature.
7. Implement Autofill Framework and safe clipboard behavior with device tests.
8. Fuzz untrusted parsers/JNI, dependency audit, independent application audit,
   release-signing/reproducible-build checks and an explicit security policy.
9. Add Linux UI without coupling cryptographic crates to Compose or Android.

Until independent audit: synthetic passwords only. No cloud synchronization,
production recovery mechanism or production-ready security is promised.
