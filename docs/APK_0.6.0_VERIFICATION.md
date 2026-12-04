# Проверка Android0.6.0

APK: [PQVault-0.6.0-r8-1bb6e3a8.apk](/sdcard/Download/PQVault-0.6.0-r8-1bb6e3a8.apk)
SHA-256: `1bb6e3a8ca8c1204364e8e2c0c9bb47d04a8ff22b4d58a6f086946d973e1443b`
Файл контрольной суммы: `/sdcard/Download/PQVault-0.6.0-r8-1bb6e3a8.apk.sha256`.
Версия: **0.6.0-prototype**, versionCode7; arm64-v8a, minSDK26/targetSDK35.
Размер: 2,271,973 байт (около2.17МиБ; 0.5.1 — 2,253,893байта).

Подпись APK Signature Scheme v2 проверена до/после копирования.
Сертификат SHA-256: `255ec2d50c442ab6446d1ade278776dd841154329ffc809352f9c90eb56dfc49` — совпадает с
`PQVault-0.5.1-r8-4c425d2d.apk`. Это прежний development/Android Debug signer,
не production-ключ. Копия APK совпадает с результатом сборки по полному SHA-256.
Все3 ELF LOAD-сегмента имеют alignment16KiB; APK не debuggable и без INTERNET.

## Реализовано

Зашифрованный fixed snapshot текущей модели до SAF, с видимым временем фиксации,
только завершённые записи после «Зберегти»; незавершённый редактор не включён.
База намеренно блокируется перед выбором места. Ошибки/повтор экспорта не меняют
source и его pending recovery. Create-only, bounded IO, encrypted staging и
полная проверка чтением продолжают существующий путь сохранения.

Open/recovery/legacy выбирают кандидата до успешной аутентификации/проверки модели;
старый документ не перезаписывается, доступен возврат. Введённый неотправленный
master очищается при возврате/смене кандидата. Проверки epoch после native save
и provider reads запрещают запоздалую передачу ещё не начатой записи и принятие
результатов после lock; уже начатый provider write может завершиться.

Rust Session удерживает модель и KEK32 с исходным salt/KDF вместо постоянного
master. Каждый save создаёт временный новый DEK и новые nonce, перестраивая обе
полные AAD v1, включая payload length. Формат v1/KEM0/signature0 сохранён,
открытие не пишет/не мигрирует файл. Независимый seal/change_password сохраняют
прежние контракты. Биометрия/облако/аккаунты/аппаратная привязка не добавлены.

## Выполнено на ARM/proot

- `bash scripts/check.sh`: **62 Rust-теста**, fmt, Clippy с warnings denied,
  реальный JVM/JNI smoke, включая существующую PQC-передачу и синтетические векторы.
- `bash scripts/build-apk.sh`: успешно; **44 JVM-теста на каждой конфигурации**,
  debug и R8/resource-shrunk release APK, release lint, компиляция instrumentation.
- После добавления последнего теста отмены экспорта: финальный Gradle-run выполнил
  **45 debug +1 release** тест. Release44 ранее выполнены на том же коде приложения;
  дополнительный1 проверен в release. Итого проверены45 уникальных сценариев для
  каждой конфигурации,0failures/errors. Последнее изменение затрагивало только тест.
- R8 verifier: все13 JNI signatures/native exports, публичный
  ViewModel(Application), **10 путей byte-array wipe**, offline icons/notices;
  отвергнуты4 намеренно повреждённых DEX. R8/resource shrinking сохранены.
- Проверены версия/сертификат/подпись/SHA-256, ELF alignment и отсутствие INTERNET.

Новыми тестами покрыты snapshot/повторное открытие/провайдер/неверный пароль,
повреждение, исходная и pending recovery, native save и provider read после lock,
обёртка DEK с исходным KDF и меняющейся длиной, growing/shrinking legacy-модель,
аутентификация обоих AAD. Старые проверки групп, значков, генератора и clipboard
сохранены и входят в выполненные проверки.

## Только скомпилировано

Android instrumentation, включая BackupRestoreStateTest/RestorePasswordUiTest,
существующие lifecycle/groups/password/clipboard тесты. Компиляция не означает
выполнение UI, SAF или оптимизированного DEX на Android. JVM исполняет classfiles
и host JNI, а не оптимизированный Android DEX.

## Реальные проверки на устройстве

**Не выполнены.** `adb devices` не показал подключённых устройств. APK не
устанавливался/не запускался агентом; optimized release runtime, реальная
доставка SAF-результата внутри super.onStart, UI/IME/clipboard/провайдеры,
малый экран/крупный текст/фон и физическое стирание требуют device QA.
Статический R8-verifier и review кода этого не заменяют.

## Ограничения и следующий этап

Только синтетические данные до независимого аудита. В открытой памяти остаются
модель и опасный при утечке KEK; очистка best-effort. Grace30секунд (0–300)
сохранён. SAF не даёт универсального atomic replace/cancel; rollback старой
подлинной базы не обнаруживается. Для потери телефона нужен независимый файл и
master на момент снимка; забытый master не восстанавливается.

[Личные PQC-архивы](PERSONAL_PQC_BACKUP_SPEC.md) — **только проверенная на
согласованность спецификация**, без parser/UI/нового крипторежима в APK.
Размеры, seeds, существующие API и context-binding сверены с кодом; независимый
security audit отсутствует. [Как работает защита](HOW_IT_WORKS_AND_SECURITY_RU.md).

CodeGraph sync/status выполнены после изменений; индекс актуален.
На момент проверки исходные незакоммиченные изменения были сохранены;
коммит/установка в ходе сборки APK не выполнялись.
