# Implementation ledger

Plan: `docs/superpowers/plans/2026-12-04-pqvault-bootstrap.md`.

- Environment checked: aarch64 Arch Linux ARM under proot, no systemd, initial Rust/JDK/SDK/NDK absent.
- Bootstrap document read completely; existing directory contained only that document.
- Ruling: implement in this fresh project directory and initialize a bootstrap Git branch; no existing checkout needs worktree isolation.
- Ruling: use the supplied architecture without further approval gates because the user explicitly requests immediate execution without unnecessary questions.
- Ruling: Compose is primary; Iced support must be researched before any claim.
- Tasks 1–5: pending. Verification evidence is added as commands actually complete.

- Rust 1.94.0, rustfmt, Clippy and aarch64-linux-android target installed from official Rust distribution.
- JDK 17, LLVM/Clang/lld installed from Arch Linux ARM signed packages.
- Ruling: isolated subagent model returned HTTP 403 (unavailable for this key); use inherited session model for workers/review.

- Task 1 implemented: commit a635de5, 18 tests, Clippy/fmt passed; review underway.
- JNI sessions: 3 behavior tests passed; actual JDK JVM smoke passed.
- Native arm64 Android .so built with system Clang + NDK r27d sysroot, 16KiB LOAD alignment confirmed.
- Gradle 8.11.1 wrapper SHA256 matched official wrapper checksum; distribution checksum pinned.

- Task2: commit41d6b04, real ML-KEM768/MLDSA65,11 tests including135 independent NIST cases; reviewer rechecked original hashes and exact values, no Critical/Important findings.
- Task3: JNI actual whole-vault transfer added,2 Rust integration tests passed; JVM smoke now also performs authenticated ML-KEM/MLDSA vault transfer using NIST fixture keys.
- Android review fixed remembered form state surviving background, stale reveal requests and cancelled reveal buffer cleanup; scoped re-review approved.
- Final Android rebuild: Gradle BUILD SUCCESSFUL in41s,44 tasks (10 executed,34 cached), includes compileDebugAndroidTestKotlin. No instrumentation execution/device install.
- APK v2 signature verified; native library inAPK matches current release .so; size12163536 bytes, SHA256b19b8f130e9f23ac2324aa4c91835fca684f840ec6594e580e79aded09358212.
- Bootstrap scripts rechecked official Google archives and signed Arch x86 runtime libraries; QEMU AAPT2 version executes successfully.
