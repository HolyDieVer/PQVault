# Біометричний development source — 2026-12-07

Додано вузькі native KEK enrollment/reopen API з fresh master/context/AEAD/model
перевірками, окремий Android encrypted-slot/Keystore/prompt/lifecycle шлях та
явний opt-in. Portable .pqv v1 і master open збережено. API26–29 password-only;
API30+ просить strong-biometric-only per-use key із enrollment invalidation.
Sonar/UI джерела трьох зауважень прибрано без втрати legacy icon metadata;
ISC notice збережено в APK через targeted resource keep.

Фактичні автоматичні перевірки та APK: [BIOMETRIC_VERIFICATION.md](BIOMETRIC_VERIFICATION.md).
**Device enrollment/invalidation, runtime APK і свіжий Cloud аналіз виправленого
commit не підтверджені**; користувач перевіряє телефон сам за
[сценаріями](BIOMETRIC_DEVICE_CHECKS.md). Це unaudited prototype, synthetic data only.

Нижче збережено історичні звіти попередніх версій.

---

# Оновлення Android 0.2.0 — вибір файлу бази

Реалізовано стартові «Створити базу» / «Відкрити файл» та системний Android
CreateDocument/OpenDocument. Користувач обирає ім'я/папку нової `.pqv` бази
або існуючий файл. Пароль запитується після вибору; зміни зберігаються у вибраний
документ. Скасування вибору не відкриває порожню native-сесію. Попередня
внутрішня база доступна окремою дією та не видаляється.

Додано режим лише читання, відмову від перезапису непорожнього файла при
створенні, контроль вже виявлених зовнішніх змін і зашифроване відновлення
незбережених записів у новий файл. Файловий провайдер не гарантує атомарності;
автоматичний відкат не затирає чужих даних. Блокування очищає очікуваний пароль
і native-сесію незалежно від завислого файлового вводу-виводу.

Перевірено: **16 JVM-тестів** (12 для файлового сховища,4 для native-сесій),
справжній Kotlin/JNI/Rust encrypted roundtrip, **42 Rust-тести**, fmt/Clippy та
JNI smoke із PQC. Спочатку відтворено4 збої recovery/конкурентного запису;
після виправлень тести пройшли. Повторне рев'ю погодило всі3 виправлення.

`bash scripts/build-apk.sh`: **BUILD SUCCESSFUL in6m41s**,49tasks
(10executed,39up-to-date). Android-тести скомпільовано, але на пристрої не
запущено: ADB не бачить підключених пристроїв. APK не встановлювався автоматично.
Підписv2 перевірено; native-бібліотеки та ZIP розміщення мають16KiB alignment.

- APK: `/sdcard/Download/PQVault-0.2.0-debug-d68692d0.apk`
- SHA256: `d68692d0a51062aedf811136dbc21b8c16a9f4ff1927993cc506c000c57638a7`
- Розмір: 11455695байтів
- Android versionCode2,versionName0.2.0-prototype; формат базиv1 без змін.
- Подробиці/обмеження: [FILE_STORAGE.md](FILE_STORAGE.md).

Нижче збережено історичний звіт bootstrap0.1; старі пункти про відсутність
SAF-інтерфейсу стосуються саме версії0.1. Проєкт залишається неаудованим
прототипом для тестових даних.

---

# Итоговый отчёт PQVault — 2026-12-04

Создана и проверена начальная основа проекта по
`PQVault_Android_PQC_Bootstrap.md` в `/root/projects/PQV`.
Это ранний прототип без независимого аудита; настоящие пароли хранить нельзя.

## 1. Реализовано и протестировано

- Cargo Workspace из шести crates, Rust1.94.0, точные версии зависимостей,
  Cargo.lock, MIT LICENSE, README, инструкции агента и CodeGraph.
- Модели записей/категорий, CRUD, проверка UUID/ссылок/размеров/времени,
  редактирование с сохранением даты создания, zeroization и redacted Debug.
- Argon2id → KEK → случайный DEK → AES-256-GCM; аутентифицированный
  версионируемый локальный формат, ограничение параметров/размеров,
  отклонение подмены, неверного пароля и неизвестных алгоритмов.
- Смена мастер-пароля в Rust сохраняет DEK, использует свежие соль/nonce,
  возвращает новый файл и оставляет исходный нетронутым.
- **Реальные финальные FIPS203 ML-KEM-768 и FIPS204 ML-DSA-65**, подпись
  отправителя и инкапсуляция DEK, HKDF-SHA-256/AES-256-GCM, внешнее доверие
  ключу отправителя. Подмена, другой получатель/отправитель/контекст отвергаются.
- Передача целого хранилища через Rust/JNI с открытием у получателя под новым
  мастер-паролем. Проверена настоящей JVM; PQC не ограничивается интерфейсами.
- JNI: непрозрачные сессии, ограничения входа, очищаемые входные byte arrays,
  скрытые пароли в snapshot, явный reveal, закрытие и ошибки без секретов.
- Проверенные части KDBX: импорт доверенных3.1/4.0/4.1, source immutability,
  сохранённая исходная модель, предупреждения и подтверждение потерь,
  условный4.1 экспорт/повторное открытие поддерживаемых полей.
- Android native библиотека arm64, сборка APK и компиляция Android-тестов.
  Подпись APK проверена; все его native-библиотеки имеют16KiB ELF/ZIP alignment.

### NIST и автоматические проверки

`bash scripts/check.sh` завершился с кодом0:

| Проверка | Результат |
|---|---|
| cargo fmt --all -- --check | Успешно |
| cargo clippy --locked --workspace --all-targets -- -D warnings | Успешно |
| cargo test --locked --workspace | **42 теста,0 ошибок** |
| JVM/JNI smoke | Создание, очистка входа, redaction/reveal, сохранение, блокировка, неверный пароль, reopen и PQC-передача — успешно |

42 Rust-теста: core6, crypto4, format8, ffi5, kdbx8, pqc11.
PQC-тесты включают **135 независимых случаев NIST**: ML-KEM25keyGen,
25encap,10decap,10private-key checks,10public-key checks; ML-DSA25keyGen,
15sigGen,15sigVer. Векторы из usnistgov/ACVP-Server закреплены commitSHA,
URL, tcId/tgId и SHA256. Ревью сверило оригиналы и ожидаемые значения.
Это проверка соответствия выбранным векторам, не сертификация FIPS.
AES-256-GCM также проверен независимым известным ответом NIST.

Последняя сборка `bash scripts/build-apk.sh`: **BUILD SUCCESSFUL in42s**,
44 Gradle tasks:6 выполнено,38 up-to-date. Инструментальные Android-тесты
скомпилированы, но **не запускались на устройстве**. APK не устанавливался.
Визуальная проверка экранов, IME/accessibility, lifecycle и Keystore на телефоне
остаётся отдельным этапом. Rust/native JVM проверки действительно выполнены.

## 2. Реализовано частично

- Android Compose: unlock/create, список/поиск, просмотр, edit/create/delete,
  категории, темы, настройки и блокировка. Проверена сборка; runtime/device QA
  ещё требуется. Формы очищаются при background disposal; устаревшие reveal
  запросы инвалидируются, а создание проверяет наличие файла под IO mutex.
- KDBX: **только доверенные источники**. Upstream распаковывает/XML-парсит без
  общего ограничения выхода, поэтому Untrusted отклоняется до парсинга.
  Проверены конкретные фикстуры; полная совместимость не заявляется.
- KDBX4.1 writer upstream экспериментальный: экспорт требует подтверждения.
  История/вложения сохраняются в retained модели, а переход к основной модели
  требует предупреждения/подтверждения. Независимые внешние клиенты не проверены.
- Keystore: неиспользуемое создание вспомогательного AES-ключа удалено;
  биометрическая разблокировка остаётся отдельной будущей функцией.
  Переносимый `.pqv` открывается мастер-паролем.
- Crypto Agility: версии/IDs/параметры и traits реализованы, неизвестные IDs
  отклоняются. Автоматической или полной миграции алгоритмов нет.
- PQC: реальный API и JNI, но нет экранов обмена, enrolment/revocation ключей,
  учёта повторов и восстановления криптографической идентичности.

## 3. Только предусмотрено архитектурой

- HybridKeyExchange и отдельный SLH-DSA интерфейс: возвращают Unsupported.
- Будущая интеграция Autofill и опциональной Keystore/биометрической защиты.
- Явная миграция с резервной копией, Android SAF import/export/backup UI.
- Linux UI, синхронизация и сценарии совместного доступа/recovery.

## 4. Не реализовано и почему

- Гибридный KEM: X-Wing draft11 безRFC; проверенная библиотека соответствует
  старому draft06 и не аудирована. Экспериментальный combiner не включён.
- SLH-DSA: отдельный следующий этап с NIST-векторами и ревью; отправителя
  сейчас реально аутентифицирует ML-DSA-65.
- Безопасный импорт произвольных hostile KDBX: нужны bounded decompression/XML
  бюджеты или изоляция; текущая библиотека их не предоставляет.
- Production/audit/FIPS certification, защита от rollback, полная гарантированная
  очистка памяти, release signing и побитовая воспроизводимость APK.
- Android device/instrumentation QA: приложение не устанавливалось автоматически.
- Обязательное облако/аналитика отсутствуют согласно заданию.

## Библиотеки и окружение

| Библиотека | Версия | Назначение / лицензия |
|---|---|---|
| argon2 |0.5.3| Argon2id, MIT OR Apache-2.0 |
| aes-gcm / aes |0.10.3 /0.8.4| AES-256-GCM и zeroized schedule, MIT OR Apache-2.0 |
| ml-kem |0.3.4| Финальный FIPS203, MIT OR Apache-2.0; нет независимого аудита |
| ml-dsa |0.1.2| Финальный FIPS204, MIT OR Apache-2.0; нет независимого аудита |
| hkdf / sha2 |0.12.4 /0.10.9| RFC5869/SHA256, MIT OR Apache-2.0 |
| zeroize |1.8.2| Best-effort очистка, MIT OR Apache-2.0 |
| keepass |0.18.5| KDBX, MIT;4.1 writing experimental |
| jni |0.21.1| JNI, MIT OR Apache-2.0 |
| serde / serde_json |1.0.228 /1.0.145| Сериализация, MIT OR Apache-2.0 |
| thiserror / rand / uuid |2.0.17 /0.8.5 /1.18.1| Ошибки/OS entropy/IDs, MIT OR Apache-2.0 |

Host: aarch64 Arch Linux ARM under proot/Oma Launcher. Из подписанных Arch
пакетов установлены rustup,JDK17,Clang/lld,QEMU,android-tools. Rust1.94.0 и
Android target скачаны из официальной Rust distribution. SDK35/NDKr27d
сверены с официальными Google archive checksums. X86 loader сверяет Arch
signatures и не заменяет ARM system libraries. Systemd/Android Studio не нужны.
Gradle8.11.1,AGP8.9.2,Kotlin2.1.20,Compose BOM2025.04.01.
Iced0.14.0 подтверждён как latest stable; upstream не заявляет Android как
готовую supported platform, поэтому выбран Compose.

## Дерево проекта

```text
PQV/
├── Cargo.toml / Cargo.lock / rust-toolchain.toml / LICENSE / README.md
├── AGENTS.md / .gitignore / .cargo/config.toml / .codegraph/
├── crates/
│   ├── pqvault-core/{src,tests}
│   ├── pqvault-crypto/{src,tests}
│   ├── pqvault-pqc/{src,tests/vectors}
│   ├── pqvault-format/{src,tests}
│   ├── pqvault-kdbx/{src,tests}
│   └── pqvault-ffi/{src,tests}
├── android/
│   ├── app/src/{main,androidTest}
│   ├── app/gradle.lockfile
│   ├── gradle/{wrapper,verification-metadata.xml}
│   └── gradlew / build.gradle.kts / settings.gradle.kts / gradle.properties
├── scripts/{check.sh,jni-smoke.sh,build-apk.sh,build-android-native.sh,...}
├── tests/{jni,fixtures/kdbx}
└── docs/{ARCHITECTURE,THREAT_MODEL,CRYPTO_SPEC,ROADMAP,DEVELOPMENT,
          ANDROID_FEASIBILITY,PQC_DEPENDENCIES,KDBX_COMPATIBILITY,
          IMPLEMENTATION_STATUS}.md
```

CodeGraph создан, sync/status успешны:37files,628nodes,1935edges.
Generated database/logs локальны и не коммитятся. Исходный prompt сохранён.
Локальная ветка `bootstrap/pqvault`; remote/push/PR не создавались.

## Команды и оставшаяся работа

```bash
bash scripts/check.sh
bash scripts/build-apk.sh
codegraph explore "SessionStore seal receive_dek"
```

Установка инструментов и device-test команды: DEVELOPMENT.md.
Оставшиеся этапы: независимый аудит, device QA, безопасный KDBX parser,
внешняя совместимость, SAF backup/migration UI, trust/recovery/replay для PQC,
биометрия/Autofill, финальный проверенный hybrid и SLH-DSA, Linux UI.

Секреты не логируются; исходные KDBX не изменяются. Zeroize не гарантирует
физического удаления всех Serde/JNI/Java/Compose/IME/stack/register копий.
HMAC/HKDF и upstream KDBX scratch не имеют полной гарантии erasure.
Аутентичный старый файл может быть воспроизведён; OS/root/IME compromise вне
модели защиты. Подробности в THREAT_MODEL.md и CRYPTO_SPEC.md.

## Полученный APK

- Project output: `/root/projects/PQV/android/app/build/outputs/apk/debug/app-debug.apk`
- Phone Download: `/sdcard/Download/PQVault-0.1.0-debug-027ab389.apk`
- Size: 12163615 bytes
- SHA256: `027ab38919e6883e712fdb891b39e230bb16987cf99814d18c65a23416dee92e`
- APK signature scheme v2 verified; both native libraries16KiB aligned.
