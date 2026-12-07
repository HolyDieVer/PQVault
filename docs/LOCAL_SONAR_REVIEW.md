# Local SonarQube review — 2026-12-05

Analyzed with SonarQube Community Build **26.12.0.136340**, Rust plugin
**1.8.1.3395**, and **Sonar way comprehensive** for all six detected languages.
The server is loopback-only; telemetry is disabled. No SonarQube Cloud token
or cloud analysis was used.

Local dashboard: <http://127.0.0.1:9000/dashboard?id=pqvault-local>.
Detailed results and review comments: `.artifacts/sonar/report-final.json`,
`post-fix-raw.json`, `reviews.json`, and `analysis.log` (ignored local outputs).

## Results and changes

| Stage | Bugs | Code smells | Security findings |
|---|---:|---:|---:|
| Original review | 2 | 57 | 5 |
| After code changes, before contextual review | 0 | 3 | 4 |
| Open findings after documented review | 0 | 0 | 0 |

Four contextual findings were marked **False Positive**, not silently suppressed;
three scope/fidelity warnings were explicitly **Accepted**. No rules, broad
exclusions, lint baselines or `NOSONAR` comments were added to hide findings.

- Recovery cleanup now reports IO failures after a verified provider save, without
  rolling back the saved document; missing recovery files remain harmless.
- KDBX and ViewModel logic was split into bounded, meaningful steps. Existing
  validation, authentication, lease epochs, cancellation and wipe paths remain.
- Dispatcher injection preserves the public Android ViewModel factory constructor.
- Dependency declarations use Gradle's version catalog; versions, lockfiles and
  strict verification checksums are unchanged.
- JNI test sources match their Java package; the DEX verifier retains its ABI,
  factory, wipe and damaged-artifact checks.
- Missing application icon and cleartext declaration were fixed; unused icons
  were removed without deleting required license notices or selectable icons.
- Android native outputs now have 16 KiB LOAD alignment on both build hosts;
  the AAPT2 helper also uses the pinned native SDK tool on Linux x86_64.

## Contextual review, not cryptographic substitutions

- DEX SHA-1 signatures/checksums are required by that file format; they are not
  vault encryption or APK authenticity checks. APK signatures are verified separately.
- `generatePassword` in the verifier is a JNI method name, not a hardcoded credential.
- The reserved auxiliary Keystore key neither wraps nor unlocks vault data.
  Authentication binding must be revisited before adding device/biometric unlock.
- ChromeOS/x86_64 app support is outside the current arm64-v8a product scope.
- Discord/Steam vector geometry and attribution are retained exactly. Simplification
  requires rendering/performance evidence rather than arbitrary precision loss.

Android Lint still reports newer available versions of deliberately pinned
dependencies/plugins (debug: 24 version notices; release: 16), plus the three
accepted ABI/vector warnings. Catalog migration changed their attribution; not
all version notices appear as Sonar issues. They were not fixed by upgrading,
and absence from the Sonar issue list is not proof of dependency security.

## Verification and limits

- fmt, warnings-denied Clippy, **67 Rust tests**, actual host JVM/JNI smoke: passed.
- **48 debug + 48 release JVM tests**, Android lint, debug/release APK builds,
  and debug instrumentation compilation: passed.
- R8 verifier: **13 JNI methods, 10 wipe paths**, public factory constructor,
  offline notices/icons and rejection of **4 damaged DEX variants**: passed.
- Release APK signature v2, ZIP 16 KiB alignment and LOAD alignment of both bundled
  native libraries: passed.
- Release APK SHA-256: `1f543b1f642519ebc187417f6010a15d6a458b038c23cbaf88d5f843ebc090ad`.

Coverage reports are not imported; displayed 0% is not measured test coverage.
The first-baseline green Quality Gate is not an independent cryptographic audit.
Device instrumentation and optimized APK runtime were not executed on a device.
The unaudited-prototype, synthetic-data-only policy remains unchanged.

Server binaries are retained under ignored `.tools/sonarqube-local`. The index/H2
data uses `/tmp/opencode` because the workspace disk does not meet Elasticsearch's
free-space percentage requirement; a restart may reset the UI database. The
exported reports remain in `.artifacts/sonar`.

## Subsequent 0.6.2 release

The release adds all four Android ABIs at the user's request. The historical
arm64-only scope acceptance above no longer applies; x86_64 is now packaged.
ChromeOS runtime behavior has not been tested. Current release evidence is in
[APK_0.6.2_VERIFICATION.md](APK_0.6.2_VERIFICATION.md).

The final 0.6.2 analysis indexed 108 files and has **zero open findings**:
four false positives, two accepted brand-vector warnings, and the ABI warning
now fixed by code. The **Quality Gate fails solely on `new_coverage=0`** because
no coverage report is imported. The earlier green first-baseline gate above
does not describe this release. No gate requirements or coverage exclusions were
changed to hide the failure. Final evidence: `.artifacts/sonar/report-release-0.6.2.json`.

## 2026-12-07: cloud findings source removal

The historical local review above is retained. The later Cloud analysis of
`f6afd748f8d57753523ae6cf944c942760968985` reported one `kotlin:S6288` finding
on the unused auxiliary DeviceKey and two `VectorPath` findings on Discord/Steam.
The source changes remove that provisioning/class and both brand assets, while
retaining legacy icon metadata and the full Lucide ISC notice in the APK. The
license dialog and Valve attribution have been removed from Settings. No
`NOSONAR`, baseline or broad exclusion was introduced.

These code changes do not by themselves prove that Cloud issues are closed.
A fresh analysis of the resulting commit and its issue status/revision must be
reported separately; no new Cloud analysis or device test is claimed here.


## 2026-12-07 — biometric source and final local checks

The unused key and two VectorPath sources are removed; current lint has no
VectorPath findings. Biometric generation uses explicit strong/per-use/enrollment
invalidation policy. Local build/R8/ABI checks passed; real device policy remains
unconfirmed. Public Cloud API still reports the earlier f6afd74 revision and
the same3OPEN issues; no corrected-revision closure is claimed or manually set.
See [BIOMETRIC_VERIFICATION.md](BIOMETRIC_VERIFICATION.md).
