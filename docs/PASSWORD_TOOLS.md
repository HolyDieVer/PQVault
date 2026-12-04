# Password tools (Android 0.5.0)

This remains an unaudited prototype for synthetic data only.

## Copying

The detail screen's compact **Скопіювати пароль** icon beside the password has
an accessible Ukrainian label and a 48dp target. It reads the entry through JNI,
independently of its ten-second reveal state. Read-only files permit copying.
The generator's **Скопіювати** uses the same Android ClipboardManager adapter.
Successful writes show **Пароль скопійовано**, without password text.

Each copy has a fresh UUID in ClipDescription extras and the public
`android.content.extra.IS_SENSITIVE` hint. Android versions supporting that hint
(Android 13+) can suppress the clipboard preview. It does not prevent authorized
clipboard readers, keyboards, accessibility services or the OS from seeing text.

The application schedules a cleanup attempt after 30 seconds. It retains only
the UUID and a monotonic deadline, never a password for comparison. The attempt
reads only the primary clip's description and clears it if the marker still
matches. A replacement with different/missing metadata is left alone, even if
its text equals the copied password. An old timer cannot clear a newer PQVault
copy before that newer copy's own deadline. Android 8 uses an empty clip because
`clearPrimaryClip` is available starting with Android 9.

**Actual guarantees:** Android 10+ restricts clipboard reads to a focused app or
eligible IME. Background checks can return no description or fail; PQVault keeps
only the pending marker/deadline and retries on returning to the foreground or
regaining window focus, including while the vault is locked. This adapter uses
application context and process-scoped ownership, so destroying an Activity or
ViewModel does not lose the pending cleanup marker. Foreground owners are tracked
separately: stopping/destroying an older Activity cannot disable clipboard copying
in a newer active Activity. Owner tokens do not retain Activities or ViewModels.
Handler callbacks
can be delayed by device sleep; retry checks elapsed time including sleep. Process
death loses this in-memory retry state. There is no persistent task/service or
guaranteed 30-second erasure. Android's own auto-clear policy is separate.

Android offers no atomic compare-marker-and-clear API. The marker protects
replacements observed at the check; a cross-process replacement racing the tiny
interval between reading metadata and clearing cannot be ruled out. Copied text
may already have been read or retained elsewhere. Cleanup is best-effort, not a
revocation or physical-memory-erasure guarantee.

## Generation

The editor opens a scrollable secure dialog. Length is an integer from 1 through
30; lowercase, uppercase, digits and special characters can be selected
independently. No types or length below the enabled type count disables generation
with a visible explanation. Length one works with any one type. Settings never
change automatically. Short passwords are not described as strong.

Rust `pqvault-core::password` uses the existing pinned `rand::rngs::OsRng`.
There is no supplied seed or alternative RNG. Character selection rejects the
incomplete tail of the 256-byte sample space before taking a remainder, avoiding
modulo bias. Whole candidates missing any enabled type are rejected, giving a
uniform distribution over valid strings. RNG errors/pathological rejection
exhaustion fail closed. Output is ASCII, exactly the requested length:

- Lowercase: `a` through `z`.
- Uppercase: `A` through `Z`.
- Digits: `0` through `9`.
- Specials: the 32 printable ASCII punctuation characters (no spaces).

JNI returns bytes, not a Java String. Rust temporary random/output buffers use
Zeroizing. Kotlin SecretBuffer owns results before a cancellable dispatch return;
stale results are wiped. New generation/settings, dialog dismissal, navigation,
lock and ViewModel destruction wipe owned buffers and invalidate requests.
Copy requests never set reveal state. Main-thread validation and clipboard write
have no suspension point between them; background/lock invalidation prevents
late JNI results from copying or restoring the generator's display.

**Використати пароль** synchronously transfers the result to the editor and
closes/wipes the generator; it never saves the entry. Temporary clipboard/use byte
arrays are wiped. Secret UI state is not saved with rememberSaveable, saved-state
bundles, preferences or files; no passwords go to logs/analytics. Immutable Java
Strings created for Android clipboard, Compose display and editor/IME input
cannot be reliably erased; these platform copies remain best-effort, as in
THREAT_MODEL.md. Clipboard contents intentionally outlive locking until cleanup.

## Validation

Rust tests cover every valid type/length combination, invalid masks/lengths,
required types, length one, rejection-tail balance and RNG failure. JVM tests
exercise the real Kotlin JNI generator/reveal and shared clipboard policy, plus
controlled late-result invalidation, buffer wiping, replacement protection,
timer ordering, background retry and overlapping foreground-owner release.
Android instrumentation source covers the
hidden/read-only detail button, sensitive metadata, generator use without saving,
invalid settings, delayed real JNI results after lock/dismissal and expiry retry
after Activity finish and a new ViewModel in the same process. APK build
compiles that source; compilation is not device execution. Device clipboard,
provider, background/rotation, small-screen/large-text and accessibility QA remains
required; run connectedDebugAndroidTest on an explicitly connected synthetic-data
test device.

Android0.4.0 retains these checks and adds content-description/48dp assertions,
a real read-only synthetic ContentProvider test, and an instrumentation matrix
for 320×480 and 640×320dp, font scales1 and2, in both existing vault themes.
These Android tests are compiled only on the current proot host: ADB lists no
device. No on-device clipboard or layout validation is claimed.

Android0.5.0 background grace does not retain revealed/generated buffers. On
background exit they are wiped and their requests invalidated immediately.
Returning within the grace period keeps the native vault available but never
restores a shown password/generator or an older copy request. Clipboard expiry
remains an independent30-second best-effort policy. New instrumentation cases
cover controlled late copy/generator results after background/quick return.
