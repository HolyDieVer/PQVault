# Виправлення біометрії та спрощення0.6.4 — 2026-12-07

> Остання UI-збірка з незмінними versionCode11/versionName: [кругла кнопка біометрії](/sdcard/Download/PQVault-biometric-circle-0.6.4-81fa59bfb394.apk). Подробиці оновлення — наприкінці звіту.

Development build `0.6.4-biometric-fix-prototype`, versionCode11. Лише synthetic
дані, без незалежного аудиту. Перевірений code revision:
`753efdf12fa23bbe15060e4dae75537893c57dd1`, база `5e4b442`. Документація
зафіксована окремо; push/merge/tag не виконано.

## Установлені дефекти й межа висновку

Попередній валідатор вимагав KeyInfo timeout-1 після створення ключа з Builder
timeout0. Реальні фабрики AOSP повертають0 для ключа без AUTH_TIMEOUT, тому
правильний per-use ключ відхилявся до ENCRYPT Cipher init і системного prompt.
Документація getter описує-1, але не відповідає перевіреним реалізаціям:

- [Android11 KeymasterUtils](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-11.0.0_r1/keystore/java/android/security/keystore/KeymasterUtils.java):
  `addUserAuthArgs` за duration0 не додає AUTH_TIMEOUT.
- [Android11 KeyInfo factory](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-11.0.0_r1/keystore/java/android/security/keystore/AndroidKeyStoreSecretKeyFactorySpi.java):
  `getUnsignedInt(KM_TAG_AUTH_TIMEOUT, 0)` передає0 в KeyInfo без нормалізації.
- [Android15 KeyInfo factory](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r1/keystore/java/android/security/keystore2/AndroidKeyStoreSecretKeyFactorySpi.java):
  timeout починається з0; лише наявний AUTH_TIMEOUT змінює його.

Валідатор приймає реальне0 та документоване-1; позитивні timed windows та інші
від'ємні значення відхиляються. Builder залишається auth-required, timeout0,
AUTH_BIOMETRIC_STRONG, enrollment invalidation=true; PIN/DEVICE_CREDENTIAL
fallback немає. Початковий CryptoObject/Cipher, auth-bound doFinal, native
AEAD/model validation, fresh master і lifecycle/wipe guards збережені.

Другий дефект: обидва prepare paths викликали `Cipher.updateAAD` до системної
авторизації. В Android15 GCM AAD streamer надсилає AAD одразу, а Keystore2
`update_aad` перевіряє per-operation auth token. Без токена повертається
KEY_USER_NOT_AUTHENTICATED; Cipher кешує помилку, тому подальший doFinal може
відмовити навіть після успішного prompt. Keystore2 також відкидає операцію після
помилки, тому challenge початкового Cipher може посилатися на вже закриту
операцію. AAD переноситься після прийняття
початкового авторизованого Cipher, безпосередньо перед doFinal і поза
cancellation guard. Domain/header AAD не змінюються.
Після авторизації Keystore2 кешує токен у стані Token й повторно використовує
його для finish; коректний AAD не споживає дозвіл, потрібний doFinal.

- [GCM AAD stream](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r1/keystore/java/android/security/keystore2/AndroidKeyStoreAuthenticatedAESCipherSpi.java),
  [eager chunking](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r1/keystore/java/android/security/keystore2/KeyStoreCryptoOperationChunkedStreamer.java)
  та [Cipher cached exception](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-15.0.0_r1/keystore/java/android/security/keystore2/AndroidKeyStoreCipherSpiBase.java).
- [Keystore2 update_aad](https://android.googlesource.com/platform/system/security/+/refs/tags/android-15.0.0_r1/keystore2/src/operation.rs)
  та [auth-token enforcement](https://android.googlesource.com/platform/system/security/+/refs/tags/android-15.0.0_r1/keystore2/src/enforcements.rs).

Це доведені дефекти коду, але без runtime trace телефона не встановлено, який
із них спричинив повідомлений користувачем збій. Реальний позитивний enrollment,
unlock та invalidation потребують ручної перевірки нового APK.

## Зміни

Короткі повідомлення розрізняють етапи enrollment/unlock; cancel не показує
помилку. Settings і master-діалог скорочені, повторне налаштування потребує
нового master. Маскування, paste,48dp controls та очищення збережені.
Несекретна діагностика `PQVaultBiometric` містить етап, class exception,
окремі promptCode/keystoreCode, class Keystore exception і policy flags.
Числовий getter Keystore використовується лише на API33+; пошук cause обмежено
вісьмома рівнями, включно з циклічними chains. Постійний lockout просить
розблокувати телефон кодом і повторити Strong-біометрію, без PIN fallback для БД.
Паролі, KEK/DEK, записи, файл, ключові IDs,
exception messages/stack traces та біометричний текст не записуються.

Окремий backup picker, callbacks, retained snapshot і допоміжний код видалені.
Збережений `.pqv` копіюється файловим менеджером. Save, password/legacy open,
baseline checks, pending/previous staging і recovery після невдалого provider
write залишаються. Encrypted save snapshot helper стає private; його очищення
залишається перевірюваним у живому save path. JNI/wipe/ABI/ISC перевірки
збережено. Dependency pins/lockfiles і signer не змінені.

## Фінальні перевірки й APK

| Перевірка | Фактичний результат |
|---|---|
| `bash scripts/check.sh` | exit0: fmt, Clippy warnings-denied,77 Rust tests, doc-tests і реальний host JVM/JNI smoke з PQC |
| `bash scripts/build-apk.sh` | exit0, Gradle10m10s;4 ABI, debug/release tests/APK, instrumentation compilation і verifier усіх5 release APK |
| Повні JVM debug/release |89/89 на кожній конфігурації;178 виконань,89 унікальних сценаріїв,0failures/errors/skips |
| `lintDebug` + `lintRelease` з ARM AAPT2 override | exit0,52s;0errors/fatal,25debug/17release warnings, VectorPath0 |
| R8/ABI/ISC |15 JNI methods/exports і15 явних wipe paths на кожному APK;4 ABI,16KiB alignment, public ViewModel factory,8 іконок і exact ISC;5 пошкоджених DEX mutations відхилено |
| `apksigner verify --verbose --print-certs` | exit0 для всіх5APK; APK v2, один незмінний development signer |
| AAPT2 badging | package org.pqvault.app, versionCode11, versionName0.6.4-biometric-fix-prototype, minSdk26/target35 |
| CodeGraph sync/status | exit0,93files/2043nodes/6107edges; index up to date |
| Source/spec review | Обидва дефекти AOSP підтверджено незалежно; full review і scoped re-review погоджено, усі3 findings закрито |
| Diff/pins | `git diff --check` exit0; native code, dependency versions, lockfiles та verification metadata не змінені |

Lint warnings:24debug/16release про зафіксовані версії інструментів/залежностей
та по одному InlinedApi для AUTH_BIOMETRIC_STRONG. `javap -c -p` підтвердив
inlined literal2 у pure policy validator, без runtime KeyProperties access;
реальний Keystore adapter залишається за API30 gate. Попередження не приховано.

RED/GREEN до виправлення: AOSP timeout0 (1fail/3tests), передчасний AAD у
обох flows (2fails/2tests), silent cancel/context actions (2fails/6tests),
permanent lockout і bounded nested diagnostics (3fails/9tests). GREEN включає
реальний JCE GCM/native slot roundtrip, auth-gated AAD, blocked-AAD cancellation
для enrollment і unlock,8-level/cyclic cause bounds та secret suppression.
Перший combined test/compile command мав exit1 через аргументи instrumentation
`saveEntry`; виклик виправлено й compilation повторно пройшла. Навмисно зупинена
проміжна filtered test invocation exit130 не є успішною перевіркою.
Фінальний повний build вище завершився exit0.

Універсальний APK для ручної перевірки:
[PQVault-biometric-fix-0.6.4-b5e7e0321361.apk](/sdcard/Download/PQVault-biometric-fix-0.6.4-b5e7e0321361.apk)

SHA-256: `b5e7e0321361ee3f79d53f1c8a930229653d33bc64ae169a5a50c42632996d1d`. Розмір:5390378bytes.
Файл у Download перевірено повторним SHA-256. DEX відрізняється від попереднього
APK і містить нові promptCode/keystoreCode та permanent-lockout instruction.

Certificate SHA-256: `255ec2d50c442ab6446d1ade278776dd841154329ffc809352f9c90eb56dfc49` — той самий signer,
що в попередньому APK ef63b5bd8766. Приватний ключ не публікується.

| ABI | Bytes | SHA-256 |
|---|---:|---|
| arm64-v8a | 2310081 | 188aa4c5031eef43abba7f5705f659ca763f2db9b69c4618a3a228c14d2da422 |
| armeabi-v7a | 1991513 | e1b6a98f39b0da23bd6028c7e7185b9f67f98dbf307707fd99b780308901e2fa |
| x86 | 2415557 | d473a034cc5d01520787879b898a26cffc93e40ba2c66b1647377b9fbe1e6a0f |
| x86_64 | 2326083 | 6bc10818081c340537789f306b9cf9083c49be45c587ce3a72a1a4c25fbe7a9c |
| universal | 5390378 | b5e7e0321361ee3f79d53f1c8a930229653d33bc64ae169a5a50c42632996d1d |

Локальні logs/artifact metadata:
`.superpowers/sdd/2026-12-07-biometric-bugfix-handoff/` — `check.log`, `build.log`,
`lint.log`, `apk-results.json`, `apk-badging.log`, `signing-*.log`, RED/GREEN logs,
`evidence-review.md`, `final-review.md`, `final-re-review.md`.

Device instrumentation/позитивна авторизація не запускалися. Застосунок не
встановлювався, системні відбитки й дані телефона не змінювалися. Push/merge
та новий cloud analysis не виконувалися. [Ручні сценарії](BIOMETRIC_DEVICE_CHECKS.md).

## Оновлення UI: кругла кнопка, версія без змін

За прямим побажанням користувача видимий текст «Прототип» прибрано зі стартового
екрана, Unlock і Settings. Біометрична дія — кругла72dp кнопка з Lucide fingerprint
унизу по центру; назва залишилася для TalkBack. У низькому viewport/з клавіатурою
форма й кнопка прокручуються разом; звичайний layout має окремий нижній footer.
Busy/capability guards, masked input, очищення та callbacks не змінені.

Версія лишилася `0.6.4-biometric-fix-prototype`, versionCode11, signer незмінний.
[Оновлений APK](/sdcard/Download/PQVault-biometric-circle-0.6.4-81fa59bfb394.apk)
SHA-256: `81fa59bfb3942c8ae80b361d651156af1f55d8bd6416364db9f0cff35b98c991`, 5391238bytes.

Для цього UI-only оновлення виконано тільки релевантні перевірки:
`:app:assembleRelease :app:compileDebugAndroidTestKotlin :app:lintRelease`
з ARM AAPT2 override — exit0,3m7s; lint0errors/17 попередніх warnings, VectorPath0.
Після конкретного зауваження про нульову висоту форми адаптивний layout виправлено
та повторно зібрано; scoped re-review погоджено. Універсальний APK перевірено
verifier-ом R8/JNI/wipe/ABI/ISC без повторних mutation self-tests; підпис v2,
version/SDK і наявність fingerprint drawable перевірено в самому APK.
CodeGraph sync/status і git diff --check пройшли.

Rust і повна debug/release JVM матриця не запускалися повторно: їхній код не
змінений. Android instrumentation лише скомпільовано, на телефоні не запускалося.
Локальні logs/metadata: `.artifacts/biometric-button/`.
