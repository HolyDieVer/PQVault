# Selected vault files (Android 0.2.0)

The initial screen always offers Create and Open. CreateDocument lets the user
choose a filename/directory for a new `.pqv` document; OpenDocument selects an
existing PQVault file. Password entry follows selection. Cancelling the picker
returns to the file actions without opening a native session.

Opening never writes/reseals the file. Successful edits save to the selected
document URI. Nonempty creation targets refuse overwrite. Read-only grants
allow viewing but disable mutations. Older private-storage vaults remain
available through an explicit legacy action and are not deleted/moved.
Direct KDBX opening/import is not part of this change.

Only document-specific Android grants are requested; no broad storage permission.
Providers may represent local, removable or user-selected remote storage. The
application has no network permission or mandatory cloud service. Providers
receive encrypted bytes, never master passwords or decrypted records. Grants
can expire/be revoked. URI/name state lives in the ViewModel; cold starts return
to Create/Open and do not persist password state.

## Save failures

Reads are bounded at16MiB+144bytes; Rust also validates the authenticated format,
versions/algorithms and KDF. Before external reads/writes, pending ciphertext is
atomically staged under app-private `files/vault-recovery/`. Previous ciphertext
is staged when available. Both copies are encrypted; filenames use SHA256 URI IDs.

The last-read ciphertext digest detects observed external changes and refuses
overwrite while preserving pending local edits. Writes truncate explicitly and
are read back/verified before success. Single-document SAF grants provide no
universal atomic replacement or compare-and-swap. Another writer can race the
check, and a partial/failed write can damage the selected file.

There is **no automatic rollback over unknown bytes**: third-party updates are
left alone. Encrypted staging remains on failure and the native session locks.
Recovery cleanup failures are reported separately after the provider write was
verified; the saved document is not rolled back. Missing staging files are harmless,
and a failed previous-copy cleanup leaves pending ciphertext available for recovery.
Save recovered copy opens CreateDocument for a separate destination, exports
pending ciphertext without a plaintext session, and then asks for its existing
master password. Nonempty destinations refuse overwrite.

Re-selecting a damaged original URI after restart offers recovery when its
staged copy exists. Discovery currently requires that original document URI;
loss of the URI/app data is not a complete recovery workflow. Encrypted staging
can remain after crashes/failed writes and should be treated as protected backups.
CreateDocument may leave an empty placeholder if password entry is abandoned;
externally selected documents are not automatically deleted.

## Lifecycle and validation

NativeSessionLease owns pending password bytes, native handle and epoch outside
the document mutex. Background exit immediately wipes pending master/entry input
and invalidates registration. Android0.5.0 retains only a stable unlocked session
for a configurable grace period (default30seconds); pending unlock/create/save
still locks immediately. Manual lock is immediate. See AUTO_LOCK.md. Native handles register before provider persistence;
late cancelled handles close. Native cleanup does not wait for provider IO; an
in-flight bounded Rust operation can finish before its mutex permits close.

The UI composition is disposed onStop; secret state is never rememberSaveable.
Edit callbacks release their captures before provider IO. Blocking providers can
still delay file operations; no provider-specific timeout is promised. Physical
erasure of all Java/Compose/IME/stack copies remains best-effort.

JVM tests use real temporary files, interrupted/unavailable writers, conflicts,
encrypted recovery/export, read-only/nonempty targets and a real Kotlin JNI/Rust
encrypted roundtrip. Lease tests cover pending erasure, stale registration and
native close while a controlled file writer remains blocked. Android tests cover
startup actions, cancellation, background clearing and legacy preservation;
they are compiled, with device execution/provider UX QA still required.

## Копии и восстановление — Android0.6.0

Кнопка настроек «Зберегти зашифровану копію» сначала шифрует фиксированный снимок
модели, затем блокирует базу и открывает CreateDocument. Включены записи после
«Зберегти»; незавершённый редактор не включён, а незавершённые save блокируют
экспорт. Снимок в ViewModel содержит только ciphertext, без пароля/ключей,
не переживает process death и не попадает в saved-state/preferences.
При отмене picker снимок освобождается; при ошибке его можно экспортировать в
новый файл повторно, не разблокируя native session. Успешное открытие другой
базы/возврат к списку файлов освобождают старый снимок.

`exportBackup` использует существующий create-only/проверяемый save и encrypted
staging. Он не читает/меняет source и не удаляет source pending recovery.
Назначение должно быть отдельным пустым файлом; отказ/partial write/read-back
mismatch не считается успехом. Проверка epoch после блокирующих чтений отменяет
ещё не начатую запись; уже переданный провайдеру write может завершиться после
lock. Универсального атомарного cancel/CAS/rename у SAF нет. Recovery при отмене
сохраняется. Запоздалые callback не меняют active location и не открывают UI.

OpenDocument, legacy и экспорт recovery выбирают **кандидата**. Active location
меняется после успешных native unlock/проверки модели; раньше исходник не
перезаписывается. При ошибке/повреждении/неверном пароле доступен возврат к
прежнему документу. SAF callbacks доставляются VM после открытия foreground gate;
URI не является секретом, пароли в callbacks/Bundles отсутствуют.

Независимая копия `.pqv` и master нужны на другом совместимом устройстве,
без прежнего Keystore. Копия только на потерянном телефоне не помогает.
Забытый master восстановить нельзя. Место выбирает пользователь; приложение
не имеет INTERNET permission/аккаунтов/сервиса синхронизации.

Старая копия после библиотечной смены master требует прежний пароль: байты
снимка не меняются вместе с рабочим файлом. Нужна новая проверенная копия
с новым паролем; прежний пароль нужен, пока нужны старые копии.

## Интерфейс0.6.1

Дублирующие кнопки «Відновити з копії» удалены со стартового экрана и из настроек.
Зашифрованная резервная копия открывается через единственную «Відкрити файл»;
проверка кандидата и защита исходного файла остаются прежними. Подсказка под
действием объясняет открытие копии. Экспорт текущего ciphertext и отдельное
«Зберегти відновлену копію» после неудачной записи сохраняются.
