# Усунення зауважень SonarQube — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Усунути одну security-знахідку та два попередження про іконки з актуального аналізу `main`, прибрати текст ліцензій значків з інтерфейсу, зберегти сумісність `.pqv` і зафіксувати окремий етап біометрії із захистом від додавання чужого відбитка.

**Architecture:** Прибрати невикористане створення допоміжного Keystore-ключа. Видалити ресурси Discord/Steam та їхні пункти з picker; для старих збережених IDs застосувати наявні стандартні іконки `key`/`folder`. Прибрати ліцензійний діалог і текст зі Settings; обов'язкові notices для решти Lucide-іконок зберігати у bundled raw resource без UI.

Біометричне відкриття — окрема наступна функція з auth-bound Android Keystore-ключем. Її політику примусово забезпечує Keystore; збережений у файлі прапорець не замінює цієї гарантії. Вимоги й сценарії приймання наведено в етапі B нижче.

**Tech Stack:** Rust 1.94.0, Kotlin 2.1.20, Jetpack Compose, AGP 8.9.2, Gradle 8.11.1, Android SDK 35 / NDK r27d; SonarQube Cloud та Android Lint.

**Spec:** Запит користувача на план і пояснення трьох знахідок; вимоги `AGENTS.md`, `PQVault_Android_PQC_Bootstrap.md`, `README.md`, `docs/THREAT_MODEL.md`, `docs/ICON_LICENSES.md`.

**Уточнення користувача:** відмовитися від двох проблемних SVG, не створювати PNG, прибрати текст ліцензії значків. Видалення ліцензійного тексту стосується інтерфейсу Settings; notices, потрібні для розповсюдження решти іконок, зберігаються в APK.

**Уточнення щодо біометрії:** додавання нового відбитка після ввімкнення біометричного доступу має робити старий ключ непридатним. Код блокування телефона не відкриває БД; повторне налаштування біометрії вимагає перевірки майстер-пароля БД. Шаблони/зображення відбитків у `.pqv` не зберігаються.

## Межі цього документа

Це план, а не виконане виправлення. Під час підготовки прочитано код і публічний звіт; application-код, ресурси та статуси Sonar не змінено. Запуск тестів/збірки належить до виконання плану.

## Вихідні дані

- GitHub Actions: [Code quality → Checks and SonarQube](https://github.com/HolyDieVer/PQVault/actions/runs/47653843157/job/146127201404).
- [SonarQube Cloud, `HolyDieVer_PQVault`, `main`](https://sonarcloud.io/dashboard?id=HolyDieVer_PQVault&branch=main).
- Аналіз: `2026-12-06T15:03:11+0000`, UUID `4df58cf0-7487-4b06-954f-72dead74ae46`.
- Проаналізований commit і поточний локальний HEAD: `f6afd748f8d57753523ae6cf944c942760968985`.
- API: `issues/search?componentKeys=HolyDieVer_PQVault&branch=main&resolved=false&ps=100` повернув **3 відкриті issues**: **1 VULNERABILITY / SECURITY MEDIUM**, **2 CODE_SMELL / MAINTAINABILITY LOW**.
- `vulnerabilities=1`, `security_rating=3.0` (оцінка C, не кількість проблем), `security_hotspots=0`.
- Quality Gate зараз `OK`: показані умови оцінюють **new code**. Старе відкрите зауваження лишається навіть за зеленого Actions.
- `docs/LOCAL_SONAR_REVIEW.md` описує інший, історичний локальний аналіз. Його рішення про False Positive / Accepted не закривають issues цього cloud-проєкту.

| № | Issue key / rule | Файл і рядок у цьому commit | Класифікація | Пріоритет |
|---|---|---|---|---|
| 1 | `AaJL4fLGSbZruZ2gBjw5` / `kotlin:S6288` | `android/app/src/main/java/org/pqvault/app/DeviceKey.kt:18` | Security, MEDIUM; legacy severity MAJOR | Перший |
| 2 | `AaJL4fLBSbZruZ2gBjw4` / `external_android-lint:VectorPath` | `android/app/src/main/res/drawable/pq_icon_discord.xml:10` | Maintainability, LOW | Після №1 |
| 3 | `AaJL4fJtSbZruZ2gBjw3` / `external_android-lint:VectorPath` | `android/app/src/main/res/drawable/pq_icon_steam.xml:10` | Maintainability, LOW | Разом із №2 |

## Що саме не так

### 1. Keystore без прив'язки до автентифікації користувача

`DeviceKey.provision()` створює AES/GCM-ключ із правами ENCRYPT/DECRYPT. У `KeyGenParameterSpec.Builder` немає вимоги автентифікації користувача. Тому використання цього ключа застосунком не потребує підтвердження PIN/біометрією на рівні Android Keystore. Це предмет правила [S6288](https://rules.sonarsource.com/kotlin/RSPEC-6288/).

Keystore зберігає ізоляцію ключа за UID застосунку: відсутність user authentication сама по собі не дає будь-якому іншому застосунку доступ до ключа. Ризик виникає, якщо код із доступом до ключа використовує його для секретів без потрібного підтвердження користувача.

У поточному PQVault `VaultViewModel.openSnapshot()` спочатку відкриває native-сесію через master password, а потім викликає `runCatching { DeviceKey.provision() }` (`VaultViewModel.kt:319`). Результат відкидається. Ключ не шифрує/не обгортає DEK або KEK і не відкриває `.pqv`. Знайдено лише цей production-виклик. Отже, звіт вказує на слабку політику резервного ключа, але не доводить можливість обійти master password у нинішній реалізації.

**Рекомендація:** прибрати резервний код до появи окремо спроєктованого device/biometric unlock. Це прибирає зайвий криптографічний об'єкт і саме джерело знахідки.

Альтернативи: залишити код із документованим contextual review або реалізувати повну auth-bound Keystore-функцію. Другий варіант потребує UX, політики інвалідації ключів, сумісності API та portable recovery; він значно виходить за межі цієї знахідки. Просте додавання `.setUserAuthenticationRequired(true)` також не змінить вже наявний ключ: `store.getKey(ALIAS, null)` повертає його до виконання Builder.

### 2–3. Довгі контури Discord і Steam

Discord має `pathData` довжиною **1263**, Steam — **927** символів. Android Lint попереджає про можливі витрати парсингу й малювання складних векторів. Це статична евристика; фактичне уповільнення на пристрої під час цього огляду не вимірювалося. Знахідки не стосуються шифрування чи витоку паролів.

`VaultControls.kt:28–29` вибирає ці ресурси, а `VaultIcon()` малює їх у **24dp** з чорним/білим tint залежно від теми. Поточні атрибуції й джерела закріплені в `docs/ICON_LICENSES.md`.

**Рішення за уточненням користувача:** видалити обидва бренд-ресурси та пункти Discord/Steam з вибору іконок. PNG не створювати. У старих файлах `icon_id="discord"/"steam"` залишаються допустимими метаданими; UI відображає `key` для запису й `folder` для групи через наявний `VaultIconIds.resolve()`. Автоматичної міграції чи перезаписування файлу при відкритті не потрібно.

### Додатково: ліцензійний текст у Settings

`MainActivity.kt:355–357` показує кнопку «Ліцензії значків» і текст про торговельні марки Valve/Steam. `IconLicensesDialog.kt` відкриває повний bundled notice. Обидва UI-елементи прибираються за запитом користувача.

Інші іконки — Lucide під ISC: notice вимагає включати copyright і permission text до копій. Тому `pq_icon_licenses.txt` залишається всередині APK, без пункту Settings або діалогу. Після видалення останнього Kotlin-посилання на raw resource потрібен точковий `tools:keep`, щоб release resource shrinker не прибрав notice. `verify-r8-apk.py:318–319` вже перевіряє наявність його точних байтів в APK; цей контракт зберігається.

## Global Constraints

- This is an unaudited prototype; synthetic data only.
- Do not log passwords/keys or introduce unknown/experimental crypto fallback.
- Preserve pinned dependency versions, bounded parsers and authenticated metadata.
- Формат `.pqv` v1, Argon2id → KEK → DEK → AES-256-GCM, поточні wipe/lease/lock/recovery контракти зберігаються.
- Відкриття перенесеного `.pqv` залишається можливим із master password без Keystore попереднього телефона.
- Умови біометрії примусово задаються авторизаціями Keystore-ключа: biometric-only, підтвердження кожного використання, інвалідація після нового enrollment. Поле у файлі не може послабити ці умови.
- Втрата/інвалідація біометричного ключа не знищує `.pqv`; master-password відкриття і portable recovery зберігаються.
- Не додавати `NOSONAR`, широкі exclusions, lint baseline або послаблення Quality Gate для приховування знахідок.
- PNG не створювати. Решта стандартних іконок зберігається; нові icon IDs/формати не вводяться.
- Старі `discord`/`steam` IDs залишаються допустимими в моделі й читаються без втрати записів; тільки UI-вибір цих двох іконок прибирається.
- Зберегти pinned джерела/hashes і повний ISC notice для решти Lucide-іконок в APK; ліцензійний текст у UI видалити.
- Перед змінами користуватися CodeGraph; після змін виконати `codegraph sync` і `codegraph status`.
- Перед роботою на телефоні або troubleshooting ARM/proot прочитати `~/.config/omalauncher/AGENTS.md`; інструкції збірки — `docs/DEVELOPMENT.md`.

## Task 1: Прибрати невикористаний Keystore-код

**Files:**
- Remove: `android/app/src/main/java/org/pqvault/app/DeviceKey.kt`.
- Modify: `android/app/src/main/java/org/pqvault/app/VaultViewModel.kt:317` — прибрати три рядки про auxiliary key та виклик `DeviceKey.provision()`.
- Modify: `README.md:54`, `docs/ARCHITECTURE.md:57`, `docs/DEVELOPMENT.md:98`, `docs/IMPLEMENTATION_STATUS.md:104`, `docs/HOW_IT_WORKS_AND_SECURITY_RU.md:86` — актуалізувати твердження про provisioning.
- Modify: `docs/LOCAL_SONAR_REVIEW.md` — додати датовану cloud-перевірку після виконання, зберігши історичні результати локального аналізу.
- Existing regression coverage: `android/app/src/test/java/org/pqvault/app/VaultBackupTest.kt`, `android/app/src/androidTest/java/org/pqvault/app/BackupRestoreStateTest.kt`.

**Interfaces:** `NativeBridge.create/unlock/save/close` та підпис `openSnapshot()` не змінюються. Публічний Android ViewModel factory constructor зберігається.

- [ ] **1. Перевірити область впливу перед видаленням.**

```bash
codegraph explore "DeviceKey provision openSnapshot"
```

Підтвердити єдиний production-виклик і відсутність обгортання даних цим ключем. Якщо код відрізняється від зафіксованого commit, перевірити нових споживачів перед виконанням.

- [ ] **2. Видалити невикористаний клас і виклик.** Фінал `openSnapshot()` після наявної реєстрації native-сесії має бути:

```kotlin
if (creating) persist(opened, source, epoch, create = true)
return readSnapshot(opened, state.value.copy(screen = Screen.Entries, hasVault = true, busy = false))
```

Уже створений alias `pqvault.device.v1` не видаляти автоматично з пристрою; він не пов'язаний із поточним шифруванням `.pqv`. Прибирання коду зупиняє подальше provisioning/use.

- [ ] **3. Актуалізувати перелічену документацію.** Зміст: допоміжний ключ більше не створюється; master password і portable format забезпечують поточне відкриття; device/biometric unlock залишається окремою майбутньою функцією. Історичні release reports та bootstrap-вимоги не переписувати як поточний результат.

- [ ] **4. Запустити наявні JVM regression-тести обох варіантів** із `android/`:

```bash
./gradlew :app:testDebugUnitTest :app:testReleaseUnitTest --console=plain
```

Очікування: успішні create/open/save, backup/reopen, відхилення неправильного master password і пошкодженого файлу. Окремі тести, що лише перевіряють видалення рядка коду, не додавати.

**Критерій приймання:** компіляція й наявні тести успішні; у наступному cloud-аналізі немає відкритої `kotlin:S6288` на цьому класі.

## Task 2: Видалити іконки Discord/Steam зі збереженням сумісності

**Files:**
- Remove: `android/app/src/main/res/drawable/pq_icon_discord.xml`, `android/app/src/main/res/drawable/pq_icon_steam.xml`.
- Modify: `android/app/src/main/java/org/pqvault/app/VaultGroups.kt:25` — прибрати два пункти з `VaultIconIds.labels`.
- Modify: `android/app/src/main/java/org/pqvault/app/VaultControls.kt:28` — прибрати два drawable mappings і код brand tint.
- Modify existing tests: `android/app/src/test/java/org/pqvault/app/VaultGroupsTest.kt:19`, `android/app/src/test/java/org/pqvault/app/GroupIconsJniTest.kt:8`.
- Existing compatibility coverage: `crates/pqvault-core/tests/icons_groups.rs` — зберегти перевірки старих IDs без змін model validation.

**Interfaces:** модельні `icon_id="discord"/"steam"` зберігаються; `VaultIconIds.resolve(id, group)` використовує наявні `key`/`folder` defaults. Усі 8 стандартних selectable IDs залишаються.

- [ ] **1. Актуалізувати наявні тести перед зміною picker.** У `missingAndUnknownIconsUseSafeContextDefaults()` залишити loop для `key`, `lock`, `folder`, `file`, `browser`, `mail`, `bank`, `gamepad`; додати такі assertions:

```kotlin
for (id in listOf("discord", "steam")) {
    assertFalse(VaultIconIds.labels.containsKey(id))
    assertEquals("key", VaultIconIds.resolve(id, group = false))
    assertEquals("folder", VaultIconIds.resolve(id, group = true))
}
```

У `GroupIconsJniTest.chosenEntryIconAndMembershipSurviveEncryptedReopen()` після наявної перевірки `snapshot.contains("\"icon_id\":\"steam\"")` додати `assertEquals("key", VaultIconIds.resolve("steam"))`. Так тест перевіряє обидва потрібні контракти: encrypted reopen зберігає metadata, UI обирає доступну іконку. Існуючі Rust/JNI tests для `discord`/`steam` не видаляти й не переписувати на інші IDs.

Запуск із `android/`:

```bash
./gradlew :app:testDebugUnitTest --tests org.pqvault.app.VaultGroupsTest --tests org.pqvault.app.GroupIconsJniTest --console=plain
```

Очікування перед production-зміною: падіння assertions для старих brand IDs, які нині ще selectable й resolve у самих себе.

- [ ] **2. Прибрати labels, drawable mappings і два XML.** Фінальна мапа:

```kotlin
val labels = linkedMapOf(
    "key" to "Ключ", "lock" to "Замок", "folder" to "Папка", "file" to "Файл",
    "browser" to "Браузер", "mail" to "Пошта", "bank" to "Банк", "gamepad" to "Ігри",
)
```

`resolve()` не змінювати: його поточний default уже потрібний для видалених IDs. У `iconResource()` прибрати тільки branches `discord`/`steam`. `VaultIcon()` після видалення brand-specific tint:

```kotlin
@Composable
internal fun VaultIcon(id: String?, group: Boolean = false, description: String? = null) {
    val resolved = VaultIconIds.resolve(id, group)
    Crossfade(resolved, modifier = Modifier.size(24.dp), animationSpec = tween(160), label = "vault icon") { icon ->
        Icon(painterResource(iconResource(icon)), description, Modifier.fillMaxSize(), tint = LocalContentColor.current)
    }
}
```

Прибрати невикористаний `Color` import, якщо він більше не потрібний у файлі. Не змінювати Rust validation/serialization і не перезаписувати `.pqv` тільки через відображення старої іконки.

- [ ] **3. Повторити focused JVM-тести й lint** із `android/`:

```bash
./gradlew :app:testDebugUnitTest --tests org.pqvault.app.VaultGroupsTest --tests org.pqvault.app.GroupIconsJniTest :app:lintDebug :app:lintRelease --console=plain
```

Очікування: focused tests проходять; `VectorPath` відсутній для обох видалених XML. На тестовому UI перевірити 8 доступних іконок і defaults для legacy записів/груп у світлій та темній темі.

**Критерій приймання:** brand assets/пункти відсутні, PNG не додано, legacy файли зберігають свої metadata й читаються; обидва `VectorPath` зникають у новому аналізі.

## Task 3: Прибрати ліцензійний UI, зберегти notices в APK

**Files:**
- Modify: `android/app/src/main/java/org/pqvault/app/MainActivity.kt:323`.
- Remove: `android/app/src/main/java/org/pqvault/app/IconLicensesDialog.kt`.
- Create: `android/app/src/main/res/raw/pqvault_keep.xml`.
- Modify: `docs/ICON_LICENSES.md`, `android/app/src/main/res/raw/pq_icon_licenses.txt`.
- Existing release verification: `scripts/verify-r8-apk.py:318` — зберегти перевірку bundled notices.

**Interfaces:** підпис `SettingsScreen(state, vault, onBackup)` і всі security/backup controls зберігаються. Raw notice доступний у пакеті, але не відкривається через UI.

- [ ] **1. Видалити тільки ліцензійний блок Settings.** Прибрати `licensesOpen`, кнопку «Ліцензії значків», текст `©2026 Valve Corporation…`, divider перед цією кнопкою та виклик `IconLicensesDialog`. Видалити файл діалогу після прибирання його єдиного caller. Зберегти решту Settings, зокрема `PROTOTYPE_NOTICE`, autoblock, backup і manual lock.

- [ ] **2. Утримати обов'язковий notice через точковий resource keep.** Створити `pqvault_keep.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<resources xmlns:tools="http://schemas.android.com/tools"
    tools:keep="@raw/pq_icon_licenses" />
```

Це правило resource shrinker для одного legal resource, не suppression Sonar/Lint.

- [ ] **3. Актуалізувати docs і bundled notice для фактично включених іконок.** Зберегти повний ISC copyright/permission/disclaimer, pinned Lucide source та hashes всіх retained іконок. Прибрати з поточного bundled notice розділ Discord/Steam, їхні hashes і CC0-текст, що стосується лише видалених assets. У `docs/ICON_LICENSES.md` зберегти їхню provenance як явно історичну довідку й додати датовану примітку про видалення. Прибрати твердження про доступність Settings license dialog. Notices решти іконок не скорочувати до одного посилання.

- [ ] **4. Зібрати release з resource shrinking та запустити чинний verifier.** Загальний `bash scripts/build-apk.sh` у Task 4 виконує цю перевірку. Очікування: bytes актуального `pq_icon_licenses.txt` присутні в APK; JNI/factory/wipe contracts проходять. На UI Settings немає кнопки, діалогу й Valve-тексту; інші controls працюють. Окремий тест, що лише перевіряє видалення текстового рядка, не додавати.

**Критерій приймання:** ліцензійного тексту немає в інтерфейсі; обов'язковий ISC notice збережений у debug/release APK та підтверджений verifier.

## Task 4: Загальна перевірка й підтвердження в Actions

- [ ] **1. Виконати обов'язкові project checks** із кореня:

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
codegraph sync
codegraph status
```

Підготовку pinned SDK/NDK та ARM AAPT2 виконувати за `docs/DEVELOPMENT.md`. `build-apk.sh` охоплює debug/release JVM-тести, APK, instrumentation compilation і R8/JNI/ABI/notice contracts. Зафіксувати фактичні результати; compilation instrumentation не називати виконанням на пристрої.

- [ ] **2. Перевірити переносимість наявного synthetic `.pqv`.** Create/open/save/export/reopen працюють; неправильний пароль і змінений ciphertext відхиляються; файл із попередньої версії відкривається після оновлення. На іншому сумісному тестовому встановленні файл відкривається з master password без попереднього Keystore. Background/manual lock і recovery поводяться за чинними контрактами.

- [ ] **3. Переглянути diff перед передачею в CI.** Немає PNG, змін dependency pins, lockfiles, authenticated format, широких suppressions чи видалення обов'язкових ISC notices; документація описує виконану, а не заплановану поведінку.

- [ ] **4. Після погодженого опублікування змін запустити поточний `Code quality` workflow.** Цей пункт не є дозволом на push/merge чи зміну станів issues під час підготовки плану. Новий аналіз має посилатися саме на commit із виправленнями.

- [ ] **5. Перевірити результати Sonar за issue keys.** `AaJL4fLGSbZruZ2gBjw5`, `AaJL4fLBSbZruZ2gBjw4`, `AaJL4fJtSbZruZ2gBjw3` більше не відкриті через усунення джерел у коді. Зберегти analysis timestamp/revision, JSON issues/measures і лог CI в `.artifacts/sonar/`; додати актуальний запис до `docs/LOCAL_SONAR_REVIEW.md`.

**Фінальний критерій:** відсутність цих трьох відкритих issues на правильному commit підтверджена новим Sonar-аналізом, relevant checks пройдено, legacy icon defaults і переносимість `.pqv` перевірено. Brand SVG і ліцензійний UI видалено, PNG не додано, ISC notice лишається в APK. Зелений Actions сам по собі недостатній доказ закриття старих issues.

## Етап B — біометричне відкриття із захистом від нового відбитка

Цей етап фіксує погоджені security-вимоги до окремої функції. Tasks 1–4 залишаються самостійним виправленням Sonar/UI; виконання цих tasks не означає реалізацію біометрії. Старий невикористаний `DeviceKey` прибирається за Task 1; його alias `pqvault.device.v1` не перевикористовується для нової функції, бо наявний ключ не має потрібних авторизацій.

### Де забезпечується умова

Android зберігає й перевіряє біометричні шаблони; застосунок не отримує зображення, шаблон або стабільний секрет із відбитка. У `.pqv` їх не записувати, навіть у вигляді хешу.

Вимогу автентифікації та інвалідацію після додавання нового відбитка встановлювати **в авторизаціях Keystore-ключа під час його створення**. Вони не залежать від прапорця у `.pqv`. Зміна metadata у файлі не дає використати ключ без потрібної біометрії й не повертає працездатність інвалідованого ключа.

Файл може містити зашифровані дані для допоміжного відкриття, але вони потребують ключа конкретного пристрою; сам файл не забезпечує біометричну перевірку на довільному телефоні. Поточний `.pqv` v1 у цьому плані не змінюється: для нової функції передбачити окреме локальне зашифроване сховище біометричного доступу. На іншому телефоні спочатку потрібен master password, потім окреме ввімкнення біометрії. Вбудовування нового блоку в portable `.pqv` потребувало б окремого дизайну формату та сумісності.

### Обов'язкові правила реалізації

- [ ] **1. Вмикати й повторно вмикати біометрію тільки після свіжої перевірки майстер-пароля цієї БД.** Успішне розблокування телефона, поточний новий відбиток або сам факт наявності відкритої сесії не замінюють цю перевірку. Не зберігати master password на диску.
- [ ] **2. Створювати новий biometric-only AES/GCM Keystore-ключ.** Для Android API 30+ обов'язкова політика Builder:

```kotlin
.setUserAuthenticationRequired(true)
.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
.setInvalidatedByBiometricEnrollment(true)
```

`0` означає автентифікацію кожного використання ключа. Не включати `AUTH_DEVICE_CREDENTIAL`, не встановлювати позитивний authentication timeout і не вимикати invalidation. Для підтримуваних API нижче 30 перевірити еквівалентну per-use biometric-only політику через `setUserAuthenticationValidityDurationSeconds(-1)` та enrollment invalidation. Якщо пристрій не підтримує потрібну сильну біометрію/політику, функція недоступна; password-open залишається доступним.

- [ ] **3. Виконувати реальну криптографічну операцію через `BiometricPrompt.CryptoObject`.** Prompt дозволяє тільки `BIOMETRIC_STRONG`, без `DEVICE_CREDENTIAL`. Успішного callback без завершення auth-bound decrypt недостатньо для відкриття сесії. Не додавати альтернативний локальний PIN або обхід через код телефона.

Переписування клієнта, видалення prompt або підробка callback не повинні давати доступ до вже створеного ключа: авторизації забезпечує Android Keystore. Новий ключ без обмежень не розшифровує блок, захищений старим ключем. Це не захищає від підміненого APK, якому власник сам вводить master password або в якому легітимно відкриває БД: такий код може викрасти отримані секрети. Довірена збірка/підпис APK та цілісність Android залишаються умовами довіри; біометрія не є обов'язковим другим фактором для password-open переносимого `.pqv`.
- [ ] **4. При `KeyPermanentlyInvalidatedException`, відсутньому ключі чи помилці auth-bound decrypt залишати БД заблокованою.** Біометричний доступ позначити недоступним; показати вимогу master password. Не створювати новий ключ автоматично й не прив'язувати зашифрований блок до нового набору відбитків без перевірки master password.
- [ ] **5. Прив'язати зашифрований блок до конкретного vault/key context і перевіряти authenticated metadata, AEAD, обмеження parser та модель перед реєстрацією native-сесії.** Нові JNI API/схему обгортання робочого ключа описати окремим security design перед реалізацією. Експорт password-equivalent KEK через JSON, логи чи незахищене сховище заборонений.
- [ ] **6. Зберегти lifecycle-захист.** Cancel/error не відкривають БД; late biometric/JNI callback після lock/background invalidation не відновлює сесію. Тимчасові ключові byte buffers очищуються на всіх виходах. Інвалідація/вимкнення біометрії не переписує і не видаляє `.pqv`.
- [ ] **7. Актуалізувати `docs/THREAT_MODEL.md`, `docs/ARCHITECTURE.md`, `docs/AUTO_LOCK.md`, `README.md` після реалізації.** Вказати device-bound nature біометричного доступу та необхідність master password для перенесення/повторного enrollment. Android не дозволяє вибрати конкретний палець: усі підтримувані сильні біометрії, зареєстровані до налаштування функції, можуть пройти перевірку.

### Сценарії приймання

| Сценарій | Обов'язковий результат |
|---|---|
| БД заблокована; телефон відкрили кодом, біометрію не проходили | БД залишається заблокованою; код телефона не авторизує decrypt |
| Після ввімкнення доступу додали чужий відбиток, знаючи код телефона | Старий ключ інвалідовано; новий відбиток не відкриває БД; потрібен master password |
| Видалили всі відбитки й зареєстрували інший | Біометричний доступ недоступний до перевірки master password і нового налаштування |
| Спробували автоматично відновити відсутній/інвалідований ключ | Відновлення не виконується без свіжої перевірки master password |
| Перенесли `.pqv` на інший телефон | Файл відкривається master password; біометрія налаштовується заново |
| Вимкнули біометрію або втратили локальний зашифрований блок | Password-open працює; `.pqv` не пошкоджений |
| Prompt скасовано або його callback прийшов після lock | Сесію не відкрито; тимчасові секрети очищено |
| Змінили збережену policy metadata або підставили блок іншої БД | Авторизації Keystore не послаблено; блок/контекст відхилено |
| Прибрали prompt або підробили successful callback у тестовому клієнті | Немає успішного auth-bound decrypt; native-сесію не відкрито |
| Створили новий ключ без біометричних обмежень замість старого | Старий зашифрований блок не розшифровується новим ключем |
| Немає підтримуваної сильної біометрії | Немає biometric shortcut; доступний master password |

Сценарій додавання нового відбитка перевіряти на реальному тестовому пристрої з synthetic БД: спочатку ввімкнути біометрію, заблокувати БД, відкрити телефон кодом, додати інший відбиток і спробувати відкрити БД. Mock/JVM-тест може перевірити реакцію застосунку на invalidation, але не доводить роботу Keystore enrollment policy. Окремо перевірити позитивний biometric unlock, повторне налаштування з правильним master password і відмову з неправильним.

Захист від нового відбитка стосується **заблокованої БД** за штатної роботи Android/Keystore. Доступ до вже відкритої native-сесії регулює чинний auto-lock; OS/root compromise залишається за межами гарантій прототипу.

**Критерій завершення етапу B:** biometric-only відкриття й усі перелічені сценарії підтверджені, зокрема реальний enrollment invalidation; JNI/R8/format/lifecycle checks пройдено. Кількість нових JNI exports/wipe paths у verifier актуалізовано за реалізацією. До таких перевірок біометрію не оголошувати реалізованою або захищеною від цього сценарію.

**Джерело вимог Android:** [KeyGenParameterSpec.Builder — enrollment invalidation та user authentication](https://developer.android.com/reference/android/security/keystore/KeyGenParameterSpec.Builder#setInvalidatedByBiometricEnrollment(boolean)).

Готове завдання для продовження без історії чату: [2026-12-07-new-chat-handoff.md](2026-12-07-new-chat-handoff.md).


## Запис виконання 2026-12-07

Локальні Sonar/UI code changes та біометричний native/Android шлях внесено;
фактичні перевірки й артефакт — [BIOMETRIC_VERIFICATION.md](../../BIOMETRIC_VERIFICATION.md).
Device enrollment/runtime і свіжий Cloud analysis виправленого commit
залишаються непідтвердженими; початковий стан вище — історична передача до реалізації.
