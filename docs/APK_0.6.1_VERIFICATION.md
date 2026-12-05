# Проверка Android0.6.1

APK: `/sdcard/Download/PQVault-0.6.1-r8-1e43e853.apk`
Версия: **0.6.1-prototype**, versionCode8, arm64-v8a, SDK26+/target35.
SHA-256: `1e43e853c3d72f9c48fcfda83e66ae46f118cff69c3806b39ead29ce56332202`
Контрольная сумма: `/sdcard/Download/PQVault-0.6.1-r8-1e43e853.apk.sha256`
Размер: 2271973 байт.

Из стартового экрана и настроек удалены обе кнопки «Відновити з копії».
Резервная `.pqv` открывается через «Відкрити файл»; подсказка объясняет этот путь.
Экспорт зашифрованной копии и отдельное recovery после неудачного сохранения
сохраняются. Криптография, формат, работа с ключами, auto-lock и clipboard
не изменены. README на английском/украинском и описание безопасности обновлены.

Выполнены `bash scripts/check.sh` (62 Rust-теста, fmt/Clippy и реальный JNI smoke)
и `bash scripts/build-apk.sh` (45 JVM-тестов на каждой конфигурации debug/release,
без failures/errors). R8/resource shrinking/release lint проходят.
Статический verifier проверил13 JNI signatures/exports, конструктор ViewModel,
10 wipe paths, offline notices/icons и отклонение4 повреждённых DEX.
Удалённая надпись отсутствует в оптимизированном DEX.

APK Signature Scheme v2 проверена до/после копирования; SHA-256 копии совпадает.
Сертификат SHA-256 `255ec2d50c442ab6446d1ade278776dd841154329ffc809352f9c90eb56dfc49` совпадает с0.6.0.
Это прежний development signer, не production-ключ.

Android instrumentation только скомпилирована. ADB не показал устройств;
APK агентом на устройстве не устанавливался/не запускался. Статическая проверка
DEX не заменяет проверку реального интерфейса и физического стирания памяти.

Прототип только для тестовых данных до независимого аудита.
