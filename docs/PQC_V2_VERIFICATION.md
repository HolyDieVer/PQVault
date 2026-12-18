# Local PQC v2 verification — Android 0.7.0

Verified on 2026-12-18 from `/root/.codex/worktrees/ae12/PQV`, branch
`feature/local-pqc-v2`, after reviewed Tasks1–5 (base
`f64ea3a463b78b1d690930aa0fc5d37ed3634967`). Version is
**0.7.0-pqc-prototype**, `versionCode=12`, package `org.pqvault.app`, minSdk=26,
target/compile SDK35. Host: aarch64 Arch Linux ARM/Oma Launcher/proot with the
existing pinned tools. No new algorithms/dependencies/pins or production fallback.
This is an unaudited prototype for synthetic data only.

## Executed final commands and results

From the worktree root:

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
python3 -m unittest discover -s tests -p 'test_verify_r8_apk.py' -v
java -Djava.library.path=target/release -cp target/jni-smoke org.pqvault.app.NativeSmoke
```

All exited0. `check.sh` passed Rust fmt, locked warnings-denied workspace/all-target
Clippy, **93 Rust tests** and real Java/JNI smoke using `target/debug`. The 93 include
five final NIST vector tests covering **135 independent cases**: ML-KEM keygen 25,
encapsulation/decapsulation/key checks 55, ML-DSA keygen 25, external deterministic
signatures 15 and external pure verification 15. These are not 135 extra Cargo tests.
JNI smoke exercises the 320-byte package/default KDF, consumed/bounded key handles,
CRUD/categories/generator, v2 save/reopen, same-key file copy, rejected v1/tampering,
wrong package password/owner, transfer and failure input wiping. The same updated
smoke also passed against optimized host release JNI.

`build-apk.sh` passed all four Android release native ABI builds, optimized host
`cargo build --locked --release -p pqvault-ffi`, debug/release APK assembly,
R8/resource shrinking and instrumentation Kotlin compilation. Its Gradle run took
2m49s,107 tasks (24 executed,83 up-to-date). JVM tests/instrumentation compilation
were up-to-date from the current reviewed sources; the JVM tasks were then forced
fresh along with full lint using this exact command from `android`:

```bash
./gradlew :app:testDebugUnitTest --rerun :app:testReleaseUnitTest --rerun \
  :app:lintDebug :app:lintRelease \
  -Ppqvault.nativeLibraryDir=/root/.codex/worktrees/ae12/PQV/target/release \
  -Pandroid.aapt2FromMavenOverride=/root/.codex/worktrees/ae12/PQV/scripts/aapt2 \
  -Pandroid.builder.sdkDownload=false --console=plain --offline
```

Exit 0 in 3m27s,70 tasks (16 executed,54 up-to-date). Actual XML reports contain
**21 classes and 139 tests for each variant**, with 0 failures/errors/skips.
Both lint XML reports have 0 errors and 2 warnings: existing standalone biometric
`InlinedApi` (API 30 constant under minSdk=26) and unused fingerprint icon.
No lint suppression or crypto weakening was added. Host Robolectric uses test-only
Conscrypt OFF/LEGACY graphics on ARM; real PQVault Rust/JNI still executes.
The native-library-dir property is test-only, defaults to `target/debug`, and
selects the same source/production optimization with unchanged KDF costs.

Six semantic verifier regression tests passed. Every one of the five optimized
release APKs passed:

- **17 exact native JNI methods/exports**, including four owner-key APIs,
  create(J)J, unlock([BJ)J and receiveShare([B[B[B[BJ)J; unexpected/obsolete native
  overloads are rejected.
- **13 live wipe methods**, public Application ViewModel constructor and library
  initialization; primary preparePqcKeys/verifyPqcKeys/unlock plus existing
  lease/secret/clipboard/saver paths remain preserved.
- **10 deliberately damaged DEX copies** and **16 synthetic malformed ELF cases**
  rejected, including absent new unlock, wrong pqcUnlockKeys signature and removed
  package-password/primary-path wiping.
- Exact ABI sets, ELF architecture and 16 KiB LOAD alignment, exact offline license
  notice/selectable icons, and no test-only PqcTestVaultNative application code.

The disabled BiometricUnlock feature-specific wipe contracts and broad R8 keeps
were retired because v2 removes main biometric authorization. They were replaced
with the three actual password paths; live cleanup checks were retained.
Fail-closed biometric stub input wiping remains source/host-tested. This is a
change of active feature contract, not an attempt to preserve historical counts.
Debug universal application DEX was also read directly and contained no shared
test helper. The helper exists only in shared test/test-instrumentation source sets.

## APK identity, size and signing

Output directory: `android/app/build/outputs/apk/release/`. Actual sizes and SHA256
were collected with:

```bash
sha256sum android/app/build/outputs/apk/release/*.apk
stat -c '%n %s bytes' android/app/build/outputs/apk/release/*.apk
bash scripts/aapt2 dump badging android/app/build/outputs/apk/release/app-universal-release.apk
bash .tools/sdk/build-tools/35.0.0/apksigner verify --verbose --print-certs android/app/build/outputs/apk/release/app-universal-release.apk
```

All exited0. AAPT2 confirmed the version/package/SDK values above. APK signing
verification also passed separately for all five files. The development signer
is Android Debug, RSA2048, APK Signature Scheme v2, certificate SHA256
`255ec2d50c442ab6446d1ade278776dd841154329ffc809352f9c90eb56dfc49`.
This is not a production signing key or bit-for-bit reproducibility claim.

| APK | Bytes | SHA256 |
|---|---:|---|
| `app-arm64-v8a-release.apk` | 2,313,725 | `e8a63693efa9b2eedf787520cdaecdea9df342d65e4865b19d0ff7dd767d15df` |
| `app-armeabi-v7a-release.apk` | 1,991,369 | `943e3edf7b85587758ed3812f51acb4452b160a16bb174960befaf21fcdb85f8` |
| `app-universal-release.apk` | 5,462,558 | `c1b756915e31680e54ca80703bad695bb0e874c968b55756a0acec393fa55bf0` |
| `app-x86-release.apk` | 2,423,661 | `5366a5ce15a9fd2df6ca68a2b7793ece3dbf79f1f0c9b1874d65dde5d5cd238e` |
| `app-x86_64-release.apk` | 2,332,727 | `4b29cecd0c2ba36cb3e67c2069a7ec8639027f9278d9b0e3f0ae9cc9b32d42ae` |

The official pinned x86 zipalign, through the existing isolated ARM-host loader,
also checked all five files with `-c -P 16 4`, exit 0:

```bash
for abi in arm64-v8a armeabi-v7a x86 x86_64 universal; do
  qemu-x86_64 -U LD_PRELOAD \
    /root/.codex/worktrees/ae12/PQV/.tools/x86_64/usr/lib/ld-linux-x86-64.so.2 \
    --library-path /root/.codex/worktrees/ae12/PQV/.tools/x86_64/usr/lib \
    /root/.codex/worktrees/ae12/PQV/.tools/sdk/build-tools/35.0.0/zipalign \
    -c -P 16 4 "android/app/build/outputs/apk/release/app-$abi-release.apk"
done
```

## Compiled versus executed on Android

**Instrumentation: compiled only. Device execution: not performed. Optimized
release device runtime: not performed.** Controller `adb devices -l` exited0
with only `List of devices attached` and no devices. No app was automatically
installed, phone state overwritten, or external message sent. Host JVM classpaths,
JNI smoke and optimized static DEX checks do not execute the APK on Android.

The pending device gate, on an explicitly connected synthetic-data test device,
is the project `:app:connectedDebugAndroidTest` command with the ARM AAPT2 override.
It was not run:

```bash
android/gradlew -p android :app:connectedDebugAndroidTest \
  -Pandroid.aapt2FromMavenOverride=/root/projects/PQV/scripts/aapt2
```

Optimized release acceptance must also exercise create/save/copy/reopen with the
same key, wrong/missing key/master, rejected v1, lock and provider failure.
Provider UX, lifecycle, IME/accessibility and physical memory cleanup still need
actual device validation.

## Format promise and limits

Every main v2 save encrypts the complete model with AES-256-GCM and a signed
ML-KEM envelope. Maximum model 16 MiB; complete framing 4649–16,781,865bytes, exact
lengths/no trailing data. Private owner seeds/keys are outside `.pqv` and encrypted
v2 recovery/copies, in a separate master-protected 320-byte packet in
`noBackupFilesDir/pqc/`. Copying a saved file preserves the same-key requirement;
there is no password-wrapped DEK bypass or intermediate v1 plaintext/ciphertext
on disk. Wrong keys/tampering/unknown formats fail closed. No main biometric
unlock, v1 reader/migration, key export/import or key-loss recovery exists.

A stolen `.pqv` alone needs the absent private ML-KEM key. With the encrypted
package also stolen, a weak master is guessable offline. KDBX with a separate
keyfile has an analogous extra factor; no blanket superiority is claimed.
Static-key compromise reveals matching captured files and provides no forward
secrecy. Authentic v2 rollback is possible; generation_id is not monotonic
protection. An open session exposes model/private keys to OS/root compromise.
Zeroization is best-effort. Losing the package/phone or deleting app data can
lose access to all copies; file plus master alone cannot recover keys.
SAF writes already started can finish after lock; epochs prevent stale admission
and not-yet-started writes. Independent review of libraries/protocol composition,
framing, JNI and storage is required before real data. No audit or FIPS validation.

`git diff --check` passed. The isolated worktree was never indexed. After the
final documentation re-review, the controller checked out `feature/local-pqc-v2`
in `/root/projects/PQV`, preserving `main` and the managed worktree. Existing
`codegraph sync` and `codegraph status` both passed:114 indexed files,2547 nodes,
7598 edges, index up to date. Historical release evidence was not altered.

The verified universal APK was copied without installation to
`/sdcard/Download/PQVault-0.7.0-pqc-c1b75691.apk` and
`/root/projects/PQV/.artifacts/PQVault-0.7.0-pqc-c1b75691.apk`;
both copies match the SHA256 above. No merge or publication was performed.
