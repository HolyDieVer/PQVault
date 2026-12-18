# Background auto-lock — local PQC v2

Android 0.7.0-pqc-prototype retains an established unlocked vault for 30 seconds
when the final foreground Activity leaves. Settings accept 0–300 seconds; 0
requests immediate background lock. Manual lock invalidates local state immediately.
Only the timeout integer is persisted for this policy, never passwords/handles
or an unlocked session.

## Foreground owners and grace

Every Activity onStop disposes its Compose UI, clearing its editor/master input.
When the final foreground owner leaves, the ViewModel hides revealed passwords,
clears copy/generator buffers and invalidates pending lease epochs immediately.
Stopping an older Activity while a newer owner remains active does not suspend
the shared foreground session. Activity owner tokens prevent an older Activity
from locking a newer active one during recreation.

Only an established native session and its unlocked UI metadata remain during
grace. The native session holds the plaintext model and `OwnerKeys`: the private
KEM/signing keys required for main `.pqv` v2. It has no permanent master-password
copy or working KEK/salt/KDF context. Pending key preparation/verification, unlock,
creation, save or busy provider work is ineligible for grace and locks immediately.
Finishing the final Activity, ViewModel clearing and current-operation file/save
failures also invalidate local ownership immediately.

The deadline uses Android elapsedRealtime, including device sleep. A main-thread
timer attempts lock at expiry; foreground return checks the deadline synchronously
before composing an unlocked screen. Timer generations reject old callbacks;
manual lock/foreground return invalidate timers, and repeated background events
do not extend the same deadline. Process suspension can delay cleanup until
execution resumes.

## Keys, cold starts and cleanup

Cold starts require the master password to authenticate the matching encrypted
local owner-key package, then expected keys, signature, AEAD and model validation
for the selected v2 file. Main biometric unlock is unavailable; a former v1 KEK
slot cannot authorize v2. There is no password-only main-file or v1 fallback.

The encrypted 320-byte package persists under `noBackupFilesDir/pqc/` independently
of grace. Grace never persists plaintext keys/model, pending inputs or handles to
resume after process death. A copied file needs the same private key; file plus
master alone cannot recover a lost package. See [FILE_STORAGE.md](FILE_STORAGE.md).

Lock immediately wipes owned input/UI buffers, invalidates epochs and detaches
key/vault handles. Native closure is queued independently of provider IO. The
cleanup scope remains available after ViewModel clearing for late native results;
already-running bounded native work may delay physical close. Already-started SAF
writes may finish with ciphertext after lock, while epochs prevent late admission
and writes that have not started. No provider-specific atomic cancellation is
promised.

During grace the model/private keys remain exposed in process memory longer.
This is the requested convenience/security tradeoff. Zeroization is best-effort
across native, JVM, compiler, IME and OS copies. No service/alarm or saved-state
secret is used to preserve grace. Clipboard cleanup retains its separate
30-second best-effort policy.

## Current verification and historical context

Current deadline/old-timer/sleep/reentry, lease/secret wiping and lifecycle/provider
host checks are recorded in [PQC_V2_VERIFICATION.md](PQC_V2_VERIFICATION.md).
Instrumentation is compiled only; device execution and optimized release runtime
acceptance remain open. Host/static checks do not prove physical memory erasure.

The sections below describe retired v1/backup/biometric behavior, not current v2
access. Original Android 0.5.0 evidence remains historical:
[APK_0.5.0_VERIFICATION.md](APK_0.5.0_VERIFICATION.md).

## Historical Android 0.6.0

Устойчивая сессия удерживает модель и KEK, без постоянного master; временные DEK
создаются при сохранении. Интервал по умолчанию30 секунд и предел0–300 сохранены.
Подготовка backup — busy native operation, поэтому background/lock немедленно
отвергают её поздний результат. После принятой подготовки приложение намеренно
блокируется **до** SAF; ciphertext-снимок можно экспортировать без native session.
На provider boundary epoch проверяется после чтений/перед записью; уже начатый
provider write может закончиться после lock, но callback не открывает UI и не
сменяет текущую базу. Отмена сохраняет encrypted recovery. Backup/restore
Android-тесты компилируются; JVM-тесты гонок native/provider выполняются отдельно.

## Historical pending biometric operations — 2026-12-07

Enrollment/unlock provider reads, prompt and native callbacks are busy work:
background/manual lock/destruction cancel them immediately and wipe temporary
password/KEK material. Lease/request generation and source identity reject delayed
results; stale native handles close. Enrollment requires fresh master verification
and cannot publish a slot after cancellation. Normal stable-session grace remains
30seconds by default,0–300 configurable. The encrypted no-backup biometric slot
is separate from grace; process death never preserves pending plaintext/prompt state.
See [biometric format](BIOMETRIC_FORMAT.md).

Biometric capability is cached and refreshed on IO, not queried through Binder
while publishing locked UI. Local cancellation and UI/lease clearing precede
asynchronous platform cleanup; already-running crypto may finish before its
internal temporary copies can be released.
