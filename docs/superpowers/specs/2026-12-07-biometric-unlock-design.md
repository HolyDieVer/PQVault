# Біометричне відкриття PQVault — дизайн 2026-12-07

Статус: конкретизація погодженого plan.md перед реалізацією. Не підтверджує device security; synthetic data only, unaudited prototype.

## Рішення та альтернативи

Використовуємо локальний зашифрований KEK-slot і native platform BiometricPrompt на API 30+. Кеш DEK не переживає save із ротацією DEK; digest усього файла потребував би небезпечного автоматичного оновлення shortcut. Вбудований slot змінював би portable v1. API 26–29 залишаються password-only: minSdk 26 збережено, нових залежностей немає.

## Native контракт

Два нових JNI методи:

- `biometricEnroll(handle: Long, data: ByteArray, password: ByteArray): ByteArray` (`(J[B[B)[B`). Потребує чинної сесії, файла з тим самим key context та свіжого правильного master. Спершу перевіряє контекст і автентифікує wrapper під KEK чинної сесії; потім повністю відкриває файл через переданий master (Argon2id, обидва AEAD, model validation). Повертає тільки тимчасовий фіксований binary material. Не експортує ключ із handle без master, не вставляє сесію, не змінює БД/модель.
- `biometricUnlock(data: ByteArray, material: ByteArray): Long` (`([B[B)J`). Перевіряє exact material layout/context та весь existing bounded v1 header, wrapper AEAD, body AEAD і модель. Лише після цього реєструє сесію з KEK/salt/KDF. Парольний unlock і v1 не змінюються.

Format API: `biometric_material(file, password, expected_key: &VaultKey)` повертає `Zeroizing<Vec<u8>>`; `open_biometric_session(file, material)` повертає `(Vault, VaultKey)`. Спільний helper для wrapper/body/model validation виключає розходження password/biometric читачів. `VaultKey` не має general export/Clone/Debug/Serialize.

Material — рівно 96 bytes, little endian:

| Offset | Length | Value |
|---|---:|---|
| 0 | 8 | ASCII `PQBIOKEY` |
| 8 | 2 | material version 1 |
| 10 | 2 | scheme 1 (KEK context) |
| 12 | 2 | cipher 1 (AES-256-GCM) |
| 14 | 2 | KDF 1 (Argon2id) |
| 16 | 48 | exact existing .pqv bytes 0–47 |
| 64 | 32 | KEK32 |

Контекст містить magic, v1/scheme/cipher/KDF/KEM/signature IDs, bounded KDF costs і salt16. Ці bytes незмінні при session save, але змінюються при password/key context change. AEAD wrapper автентифікує їх під KEK. Файли з тим самим контекстом є криптографічними копіями однієї БД: v1 не має stable UUID або monotonic rollback protection. Штучне копіювання контексту іншою БД без відповідного KEK не проходить wrapper AEAD.

JNI читає/очищує password/material перед іншими fallible перевірками; native secret copies zeroizing на всіх виходах. Oversized/short secret input відхиляється й original JVM array очищується; bounded chunk wiping не виділяє oversized scratch. Material length exactly 96, password 1–1024, vault existing max 16 MiB+144, максимум 8 native sessions. JNI output матеріалу живе тільки в opt-in operation і очищується Kotlin `finally`, cancellation/lock cleanup та native zeroizing. Секрети не передаються через JSON, Bundle, preferences або logs.

## Локальний slot

`application.noBackupFilesDir/biometric/` — app-private, поза Android auto backup/device transfer і поза .pqv/export/recovery. Manifest allowBackup=false зберігається. Filename — SHA-256(ASCII `pqvault/biometric-locator/v1\0` + UTF-8 VaultLocation.id), фіксований hex, locator обмежений 8192 bytes. Locator — лише вибір slot; криптографічна прив'язка — context в AAD/native material. Перенесений файл на новому URI/device відкривається master, без автоматичного enrollment.

Slot — рівно 204 bytes, little endian:

| Offset | Length | Value |
|---|---:|---|
| 0 | 8 | ASCII `PQBIOSLT` |
| 8 | 2 | slot version 1 |
| 10 | 2 | cipher 1 (AES-256-GCM) |
| 12 | 16 | random key ID |
| 28 | 48 | exact .pqv context bytes 0–47 |
| 76 | 12 | Keystore-generated random IV |
| 88 | 4 | ciphertext length 112 |
| 92 | 112 | encrypted 96-byte material + 16-byte GCM tag |

AAD = ASCII `pqvault/biometric-slot/v1\0` + complete header bytes 0–91. No trailing bytes, unknown versions/algorithms/policy fields or lengths. Bounded stream reader reads at most 205 bytes, rejects everything except 204. Header is untrusted until doFinal authenticates it. Context compared with candidate file and decrypted material; native independently checks full file. No fingerprint templates/images/hashes.

Atomic encrypted write: fixed ciphertext staged locally, fsync, atomic replace. Commit serialized with operation generation/cancellation check so stale enrollment cannot publish a slot. Cancellation guard contains only local ownership/generation changes and the short atomic publication: Keystore create/init/doFinal/delete, native calls and prompt Binder calls run outside it. Local invalidation/wiping and native lease removal precede platform cancellation; detached alias cleanup runs off the lifecycle thread. Late key/plaintext returns are checked, wiped/cleaned and never published. Cancellation deletes only this request's newly generated key/staging; successful replacement deletes prior slot key after commit. Failed enrollment retains previous slot. Disable deletes selected local slot and its scoped biometric alias; it never touches .pqv. No automatic key creation on unlock, invalidation, missing/corrupt slot or process death.

## Keystore та prompt

Alias `pqvault.biometric.v1.` + random key ID hex; ніколи `pqvault.device.v1`. Новий ключ створюється лише після успішної fresh native master verification. AES256, GCM, NoPadding, ENCRYPT|DECRYPT, randomized encryption required:

```kotlin
.setUserAuthenticationRequired(true)
.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
.setInvalidatedByBiometricEnrollment(true)
```

KeyInfo перевіряє size/purposes/mode/padding, auth-required, auth-type exactly strong,
enrollment invalidation true та відсутність on-body подовження. Builder timeout0
залишається per-use. Уточнення за AOSP Android11/15: фабрика KeyInfo повертає0
за відсутнього AUTH_TIMEOUT, хоча getter documentation описує-1. Валідатор
приймає0/-1 як per-use та відхиляє всі позитивні timed windows й інші від'ємні
значення. Немає weak/device-credential/phone-PIN fallback; сильна біометрія має бути
доступною через canAuthenticate(BIOMETRIC_STRONG). Перевірка policy не замінює
Keystore auth-bound operation. [Докази й регресія](../../BIOMETRIC_BUGFIX_VERIFICATION.md).

Enrollment ENCRYPT і unlock DECRYPT виконуються через `BiometricPrompt.CryptoObject` з тим самим initialized Cipher, `setAllowedAuthenticators(BIOMETRIC_STRONG)` і кнопкою cancel. Success приймається лише з ненульовим CryptoObject, що містить саме початковий initialized Cipher та актуальним request. Потім справжній `cipher.doFinal` на auth-bound ключі; native registration лише після authenticated decrypt і file validation. Boolean/callback без doFinal не відкриває БД. Новий unconstrained key не розшифровує старий slot.

Уточнення0.6.4: `updateAAD` виконується лише після прийняття авторизованого
початкового Cipher, перед doFinal, поза cancellation guard. До prompt AAD не
надсилається: Android Keystore2 перевіряє auth token уже в updateAad. Ті самі
domain/header bytes залишаються автентифікованими.

## Android межі та lifecycle

Окремі компоненти: bounded pure slot codec/storage; guarded Keystore operations; cancellable lifecycle-aware prompt adapter; operation/controller для ownership/generation; ViewModel лише координує file IO, lease та UI state. Settings має opt-in/повторне налаштування з новим masked master input; Unlock має явну кнопку біометрії для existing slot. New/create databases спершу створюються master. Android API30 code ізольований за runtime SDK check; API26 password startup не торкається platform biometric classes.

Операція enrollment/unlock установлює busy до provider read; кожен IO/native/prompt результат перевіряє lease epoch, source identity, foreground/request generation. Enrollment read перевіряє digest проти чинного save baseline і не оновлює expected baseline; виклик звичайного files.open під час живої сесії заборонений, бо невдала reauthentication не повинна дозволяти наступному save затерти зовнішню підміну файла. Enrollment також перевіряє current handle. Locked кандидат стає active тільки після native handle/snapshot success; stale handle закривається як existing password flow. Під час enrollment існуюча сесія не замінюється.

Cancel/error очищують input/material і request; cancel enrollment може залишити чинну відкриту сесію, але не створює нового доступу. Background/manual lock/ViewModel clear/Activity destruction скасовують prompt і pending bytes до прийняття результатів. Busy enrollment/open на background locks immediately за existing contract. Звичайна відкрита сесія без pending biometric operation зберігає погоджений auto-lock grace. Rotation скасовує prompt; пізній callback не повторює operation. Process death не відновлює plaintext/request; completed encrypted slot зберігається.

KeyPermanentlyInvalidatedException/missing key/corruption/context mismatch/decrypt failure залишають locked unlock без сесії, показують master required і не створюють replacement key. Доступ знову налаштовується лише явною fresh master verification. Звичайний save із fresh DEK не потребує slot refresh. Зміна password/salt/KDF вимагає master та new enrollment.

## Перевірки

Rust RED/GREEN: enrollment fresh wrong master/current unrelated handle rejected; binary strict length/IDs/context; authenticated wrapper/header/body/model rejection; save з новим DEK й довшим/коротшим payload + biometric reopen; v1/password/portable independently reopen; session limits/closed handles; no handle on any error.

JVM/JNI RED/GREEN: реальний native enrollment/reopen з wiping original arrays на success/error; codec bounds/extra bytes/header tampering/wrong source; AES-GCM fixture demonstrates AAD and replacement key rejection; cancel/lock/background/request replacement/late callback/provider read races cannot publish slot or register session. Fake callback/missing CryptoObject must not reach native; mock callbacks do not prove Keystore.

Instrumentation: production KeyInfo policy; doFinal without prompt rejected; fake success cannot decrypt; unconstrained replacement rejects old ciphertext. Interactive opt-in/positive unlock/cancel/rotation and real new fingerprint enrollment invalidation are device acceptance checks. No device execution claim from compilation. Real fingerprint addition requires a disposable test device and human enrollment.

Final checks: check.sh, build-apk.sh incl debug/release tests and optimized R8/ABI/JNI/factory/wipe/ISC contracts, focused lint, codegraph sync/status. Fresh Sonar revision must be the corrected commit; historical green report is not evidence. Publish/push/CI requires concrete checked changes then user approval per agreed plan. Unavailable device/cloud checks explicitly remain unconfirmed.

## Межі довіри

Keystore enforces authorizations; a modified client cannot relax an existing key's policy. A modified trusted-UID APK can steal a master/material during legitimate authorization; trusted APK/signature/Android integrity remain required. Root/OS compromise, unlocked-session memory, IME/platform copies and authentic rollback remain outside this guarantee. All previously enrolled eligible strong biometrics can authorize; Android cannot select a particular finger. Portable password open is recovery and is not a mandatory second factor.
