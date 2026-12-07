# PQVault — Implementation Plan і завдання для нового чату

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Виконати погоджені Sonar/UI-виправлення та реалізувати окреме біометричне відкриття зі збереженням portable `.pqv` і захистом від нового enrollment.

**Architecture:** Спочатку виконати незалежні Sonar/UI-зміни. Потім визначити вузький native-контракт для отримання/відновлення password-equivalent робочого ключа, обгорнутого auth-bound Android Keystore-ключем у локальному зашифрованому сховищі. `.pqv` v1 та відкриття майстер-паролем залишаються сумісними.

**Tech Stack:** Rust 1.94.0, Kotlin 2.1.20, Jetpack Compose, AGP 8.9.2, Gradle 8.11.1, minSdk 26 / targetSdk 35, NDK r27d. `MainActivity` — `ComponentActivity`; `androidx.biometric` зараз не оголошено в version catalog.

**Spec:** [Докладний погоджений план](2026-12-07-sonarqube-findings.md), зокрема Tasks 1–4 та етап B. Цей файл переносить контекст, вимоги й порядок виконання до нового чату; точні Sonar/UI snippets і перевірки містяться в докладному плані.

## Готове завдання

Працюй у `/root/projects/PQV`. Виконай описані нижче етапи в коді й перевір їх. Спілкуйся українською. Рутинні рішення в погоджених межах приймай самостійно. Не змінюй security-вимоги заради простішої реалізації або зеленого звіту.

### Поточний стан

- Базовий commit: `f6afd748f8d57753523ae6cf944c942760968985`, гілка `main` на момент передачі.
- У попередньому чаті змінено **тільки два документи плану**, вони ще не закомічені. Application-код, ресурси й Sonar statuses не змінено; виправлення та біометрія не реалізовані. Збережи наявні зміни; на старті перевір actual HEAD/status.
- [Actions](https://github.com/HolyDieVer/PQVault/actions/runs/47653843157/job/146127201404) веде на [SonarQube Cloud](https://sonarcloud.io/dashboard?id=HolyDieVer_PQVault&branch=main). Зафіксований аналіз від `2026-12-06T15:03:11+0000` мав **3 відкриті issues**, з яких лише **1 security**. Актуальний звіт перед закриттям перевір повторно.
- `kotlin:S6288`: `DeviceKey.kt:18`, issue `AaJL4fLGSbZruZ2gBjw5`. Допоміжний AES/GCM Keystore-ключ не вимагає user authentication. Єдиний production-виклик — `VaultViewModel.openSnapshot()`, результат відкидається; він не захищає DEK/KEK і не відкриває `.pqv`.
- Два `external_android-lint:VectorPath`: Discord, 1263 символи, issue `AaJL4fLBSbZruZ2gBjw4`; Steam, 927 символів, issue `AaJL4fJtSbZruZ2gBjw3`. Це maintainability/performance warnings, не витоки секретів.
- Зелений Quality Gate перевіряв new code і не доводить закриття цих старих issues. Історичний local Sonar review — окремий аналіз, його reviewed statuses не переносяться в Cloud.

## Global Constraints

- Прочитай `AGENTS.md`, `PQVault_Android_PQC_Bootstrap.md`, `README.md`, `docs/THREAT_MODEL.md`, `docs/CRYPTO_SPEC.md`, `docs/DEVELOPMENT.md` і обидва документи плану.
- До phone/launcher work або environment troubleshooting прочитай `~/.config/omalauncher/AGENTS.md`. Це Arch Linux ARM/proot; не припускай systemd, Docker чи binfmt і не підміняй ARM системні бібліотеки x86-бінарниками.
- Якщо `.codegraph/` існує, використовуй CodeGraph до пошуку/читання коду. Не індексуй інший clone без дозволу. Після правок — `codegraph sync`, потім `codegraph status`.
- Unaudited prototype, тільки synthetic data. Секрети не потрапляють у JSON metadata, логи, analytics, crash reports або fixtures із реальними даними.
- Зберегти existing pinned dependency versions, lockfiles/strict verification, bounded parsers та authenticated metadata. Не вводити неперевірені crypto fallback, `NOSONAR`, широкі exclusions або lint baseline.
- `.pqv` v1 і Argon2id → KEK → DEK → AES-256-GCM залишаються сумісними. Збереження/backup/recovery, wipe/lease/lock contracts та всі Android ABI/R8 checks зберігаються.
- PNG не створювати. Прибрати лише проблемні бренд-іконки Discord/Steam; решту стандартних іконок зберегти.
- Прибрати ліцензійний текст із UI. Обов'язковий повний ISC notice retained Lucide-іконок зберегти всередині release APK.
- Наявність біометрії не замінює master password для перенесення, втрати телефона, інвалідації ключа або нового налаштування. Біометричні шаблони/зображення/хеші у файлі не зберігати.

## Етап 1 — Sonar та UI

- [ ] Прибрати невикористаний `DeviceKey.kt` і provisioning-виклик з `VaultViewModel.openSnapshot()`. Не перевикористовувати старий alias `pqvault.device.v1` для біометрії. Новий biometric-only ключ створюється окремо лише в явному enrollment flow.
- [ ] Прибрати `pq_icon_discord.xml`, `pq_icon_steam.xml`, їхні labels у `VaultGroups.kt` і drawable mappings/brand tint у `VaultControls.kt`.
- [ ] Зберегти старі IDs у native-моделі: `discord`/`steam` залишаються допустимими metadata. У UI вони resolve в `key` для записів і `folder` для груп. Не робити автоматичну міграцію або перезапис `.pqv` під час відкриття.
- [ ] Актуалізувати existing `VaultGroupsTest.kt` і `GroupIconsJniTest.kt`; зберегти Rust/JNI round-trip coverage старих IDs.
- [ ] Прибрати `licensesOpen`, кнопку/діалог «Ліцензії значків», Valve/Steam copyright text і відповідний divider із `SettingsScreen`; видалити `IconLicensesDialog.kt`. Зберегти prototype notice, autoblock, backup, manual lock.
- [ ] Зберегти потрібний ISC notice у `pq_icon_licenses.txt`, додати `res/raw/pqvault_keep.xml` з точковим `tools:keep="@raw/pq_icon_licenses"`, щоб resource shrinker не прибрав його після видалення UI caller. Не послаблювати `verify-r8-apk.py` notice check.
- [ ] Оновити актуальну документацію; зберегти історичні release/verification records як історичні. Виконати focused tests і full checks з докладного плану.

## Етап 2 — завершити security design біометрії

**Design output:** `docs/superpowers/specs/2026-12-07-biometric-unlock-design.md`. До implementation визначити wire layout локального зашифрованого блоку, native interfaces, state transitions і test cases; перевірити узгодженість з вимогами нижче.

**Code touchpoints:** `crates/pqvault-format/src/lib.rs`, `crates/pqvault-ffi/src/lib.rs`, `NativeBridge.kt`, `VaultViewModel.kt`, `NativeSessionLease.kt`, `MainActivity.kt`, Android manifest/backup configuration, `scripts/verify-r8-apk.py`. Нові Android компоненти розділити на Keystore operations, bounded encrypted-slot storage та lifecycle-aware prompt/controller; не збирати все у ViewModel.

- [ ] Зафіксувати, що саме обгортається: у нинішній сесії `VaultKey` містить KEK32 із salt/KDF context, а master password не утримується. Це password-equivalent секрет. Сам DEK недостатній для нинішнього save-контракту: кожне збереження створює новий DEK і перебудовує обидва AAD layers.
- [ ] Визначити мінімальний тимчасовий binary/byte-array native-контракт для explicit enrollment після свіжої перевірки master password і для authenticated biometric reopen. Не додавати загальний JSON-експорт ключа або постійний plaintext cache. Нові JNI buffers мають bounded length, ownership і wipe-on-all-exits.
- [ ] Зберегти `.pqv` v1: biometric slot локальний і device-bound, містить тільки зашифрований матеріал доступу. Він не входить до portable vault backup/export. Копіювання slot на інший телефон не дає доступу без оригінального Keystore-ключа.
- [ ] Визначити authenticated binding slot до конкретного vault/key context. Врахувати, що v1 не має окремого stable vault UUID, а після звичайного save salt/KDF/KEK зберігаються й DEK змінюється. Простий cache старого DEK або digest повного file без lifecycle refresh не забезпечує потрібного save/reopen.
- [ ] Описати version/algorithm IDs, поля, точні size limits, AAD/domain separation, nonce generation, atomic slot write і поведінку при corruption. До створення native handle виконуються header/wrapper/body AEAD та model checks; невідомі конфігурації відхиляються.
- [ ] Описати slot lifecycle для create/open/save, перенесеного/підміненого файла, зміни password/key context, missing/invalidated key, cancel/background/manual lock, вимкнення біометрії й process death. Невдача не переписує `.pqv` і не робить current candidate active.
- [ ] Врахувати minSdk 26: native `BiometricPrompt` доступний з API 28; `setUserAuthenticationParameters` — з API 30. Зберегти запуск password-only застосунку на API 26. Використовувати native platform APIs, де вони забезпечують потрібну політику без нових залежностей; на пристроях без еквівалентної сильної політики біометрія недоступна. Не підвищувати minSdk і не додавати weak/device-PIN fallback.

## Етап 3 — реалізація біометрії

- [ ] Спочатку додати meaningful failing Rust/JVM tests для native/slot/state contracts, потім мінімальну реалізацію. Нові тестові файли: `crates/pqvault-format/tests/biometric.rs`, `crates/pqvault-ffi/tests/biometric.rs`, `android/app/src/test/java/org/pqvault/app/BiometricUnlockTest.kt`; device checks — `android/app/src/androidTest/java/org/pqvault/app/BiometricKeystoreTest.kt`.
- [ ] Додати явне opt-in увімкнення й повторне ввімкнення тільки після свіжої перевірки master password цієї БД. Уже відкрита сесія, код телефона або новий відбиток не замінюють її. Master password на диску не зберігається.
- [ ] Створювати AES-256-GCM Keystore-ключ із randomized encryption та biometric-only per-use authorization. Для API 30+:

```kotlin
.setUserAuthenticationRequired(true)
.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
.setInvalidatedByBiometricEnrollment(true)
```

Не включати `AUTH_DEVICE_CREDENTIAL`, не встановлювати positive authentication timeout, не вимикати enrollment invalidation. Потрібну політику задавати при створенні нового ключа; не приймати раніше створений unconstrained key за alias без перевірки його авторизацій.

- [ ] Виконувати операцію через `BiometricPrompt.CryptoObject` із тільки сильною біометрією. Сесію дозволяє успішний auth-bound decrypt та native authentication/model validation; сам callback чи Boolean не відкриває БД.
- [ ] `KeyPermanentlyInvalidatedException`, missing key, corrupted/mismatched slot або failed decrypt залишають БД заблокованою й вимагають master password. Не створювати новий ключ/slot автоматично без свіжої перевірки master.
- [ ] Cancel/error/late result після lock/background invalidation не відновлюють сесію. Тимчасові bytes очищуються; prototype native model/KEK cleanup і factory constructor залишаються коректними.
- [ ] Не змінювати поточний auto-lock grace мовчки. Захист від додавання нового відбитка перевіряється для заблокованої БД; доступ до вже відкритої сесії — окремий чинний lifecycle-контракт.
- [ ] Оновити threat model, crypto/architecture, development, README та implementation status. Нові JNI signatures/exports і wipe paths включити в R8/ABI verifier, зберігши всі старі contracts.

## Етап 4 — перевірки й критерії приймання

- [ ] Позитивні сценарії: master open; явне ввімкнення біометрії; biometric open; edit/save/lock/biometric reopen після ротації DEK; старий `.pqv`; export/restore на іншому пристрої через master password.
- [ ] Відкрити телефон кодом із заблокованою БД: БД не відкривається. Додати новий відбиток після enrollment: старий ключ інвалідовано, потрібен master password. Видалити всі відбитки й додати інший: той самий результат.
- [ ] Re-enrollment із неправильним master відхиляється; правильний master і нове явне налаштування відновлюють biometric shortcut. Missing key/slot і вимкнення біометрії не пошкоджують password-open.
- [ ] Fake successful callback, пропущений prompt та модифіковані policy metadata не дають auth-bound decrypt/native session. Новий unconstrained key не розшифровує старий slot. Підміна slot/file/key context і пошкоджені/oversized records відхиляються.
- [ ] Перевірити cancel, lock/background/rotation/process death під час prompt, native open та provider read; stale callbacks і handles не відкривають/не зберігають БД.
- [ ] Перевірити defaults legacy icons, відсутність Discord/Steam picker items, відсутність license UI/PNG та наявність повного ISC notice в optimized APK.

З кореня виконати:

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
codegraph sync
codegraph status
```

Device instrumentation із `android/` на явно доступному тестовому пристрої:

```bash
./gradlew :app:connectedDebugAndroidTest --console=plain
```

На ARM використовуй AAPT2 override з `docs/DEVELOPMENT.md`. Enrollment invalidation перевірити **реальним додаванням нового відбитка на тестовому пристрої**; mock/JVM test не доводить політику Keystore. Якщо пристрій недоступний, продовжити всі незалежні implementation/build checks і явно залишити цей acceptance пункт непідтвердженим. Instrumentation compilation не називати device execution.

- [ ] Перевірити свіжий Sonar-аналіз правильного commit: три зафіксовані issues більше не відкриті, нові security issues розглянуті. Публікація/запуск remote CI — після передачі конкретних перевірених змін у погоджений процес; green Actions без відповідного analysis revision не є доказом.

## Межі захисту, які потрібно зберегти в поясненні

- Умови біометрії забезпечує Android Keystore, а не поле `.pqv` і не прихований source code.
- Переписаний клієнт не може прибрати авторизації вже створеного ключа; новий ключ не розшифровує старий slot.
- Підмінений APK може викрасти пароль/секрети, якщо власник вводить пароль або легітимно відкриває БД у ньому. Довірені збірка/підпис APK й цілісність Android необхідні; OS/root compromise та вже відкрита сесія не покриваються enrollment invalidation.
- Android не дозволяє вибрати конкретний палець; усі зареєстровані до налаштування підтримувані сильні біометрії можуть авторизувати ключ.
- Власник правильного master password може відкрити portable `.pqv` сумісною програмою без біометрії. Це погоджений password recovery/open path; обов'язкового другого фактора для portable файла цей план не вводить.

## Очікуваний результат нового чату

Завершені code changes, оновлена документація й звіт українською: що реалізовано; які Rust/JVM/build/R8/Sonar/device checks фактично виконані; що лишилося непідтвердженим. Не оголошувати device-bound біометрію реалізованою/захищеною лише через UI prompt або green build. Не використовувати реальні секрети для перевірок.


## Запис виконання 2026-12-07

Локальні Sonar/UI code changes та біометричний native/Android шлях внесено;
фактичні перевірки й артефакт — [BIOMETRIC_VERIFICATION.md](../../BIOMETRIC_VERIFICATION.md).
Device enrollment/runtime і свіжий Cloud analysis виправленого commit
залишаються непідтвердженими; початковий стан вище — історична передача до реалізації.
