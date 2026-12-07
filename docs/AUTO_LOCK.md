# Background auto-lock — Android 0.5.0

Requested behavior: a stable unlocked vault remains available for 30 seconds
when the application leaves the foreground. Settings accept 0–300 seconds;
0 means immediate background lock. The manual lock always closes immediately.
Only the timeout integer is persisted in preferences, never passwords/handles.

Security design: every Activity onStop disposes its Compose UI (clearing its
editor/master input). When the final foreground owner leaves, the ViewModel
hides revealed passwords, clears copy/generator buffers and invalidates lease
epochs immediately. Stopping an older Activity while a newer owner is still
active does not suspend the shared foreground session. Only a stable native session and its unlocked metadata remain in
process memory during the grace period. Unlocking, creating, saving or provider
IO in progress locks immediately; it is not eligible for the grace period.
Activity destruction/ViewModel clearing and file/save errors still close at once.

The timeout uses Android elapsedRealtime, including sleep. A main-thread timer
attempts lock at the deadline; foreground return checks expiry synchronously
before composing an unlocked screen. Process suspension can delay physical
cleanup until execution resumes. Cold starts require an authorized unlock:
the master password, or a completed local biometric slot on supported devices.
Manual lock/foreground return invalidate old timers; repeated background events
cannot extend the same deadline. Activity owner tokens prevent an older Activity
from locking a newer active Activity during recreation.

During the grace period native keys/model remain in process memory longer than
in 0.4.0. This is the user-requested convenience/security tradeoff. No service,
alarm, saved-state secret or key persistence is introduced. Clipboard cleanup
has its own unchanged 30-second best-effort policy.

UI: settings beside lock at top-right; add entry/group in a fixed bottom bar.
A compact search row replaces the Groups/All entries headings and large search
field. All entries remain accessible through a compact 'Записи' control.

Verification: JVM deadline/old-timer/sleep/reentry tests, native lease suspension
and secret wiping; Android lifecycle/late-result/layout/settings tests compiled
and packaged, with device execution reported separately.

Final APK, signer/hash and executed versus compiled tests: [APK_0.5.0_VERIFICATION.md](APK_0.5.0_VERIFICATION.md).

## 0.6.0

Устойчивая сессия удерживает модель и KEK, без постоянного master; временные DEK
создаются при сохранении. Интервал по умолчанию30 секунд и предел0–300 сохранены.
Подготовка backup — busy native operation, поэтому background/lock немедленно
отвергают её поздний результат. После принятой подготовки приложение намеренно
блокируется **до** SAF; ciphertext-снимок можно экспортировать без native session.
На provider boundary epoch проверяется после чтений/перед записью; уже начатый
provider write может закончиться после lock, но callback не открывает UI и не
сменяет текущую базу. Отмена сохраняет encrypted recovery. Backup/restore
Android-тесты компилируются; JVM-тесты гонок native/provider выполняются отдельно.

## Pending biometric operations — 2026-12-07

Enrollment/unlock provider reads, prompt and native callbacks are busy work:
background/manual lock/destruction cancel them immediately and wipe temporary
password/KEK material. Lease/request generation and source identity reject delayed
results; stale native handles close. Enrollment requires fresh master verification
and cannot publish a slot after cancellation. Normal stable-session grace remains
30seconds by default,0–300 configurable. The encrypted no-backup biometric slot
is separate from grace; process death never preserves pending plaintext/prompt state.
See [design](superpowers/specs/2026-12-07-biometric-unlock-design.md).

Biometric capability is cached and refreshed on IO, not queried through Binder
while publishing locked UI. Local cancellation and UI/lease clearing precede
asynchronous platform cleanup; already-running crypto may finish before its
internal temporary copies can be released.
