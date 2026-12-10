# SonarQube Cloud: проверка качества кода

Workflow: [`.github/workflows/sonarqube.yml`](../.github/workflows/sonarqube.yml).
Запускается при push в `main`, pull request в `main` и вручную через GitHub Actions.
Сервер, Docker и новые зависимости приложения не нужны.

## Однократная настройка

1. Откройте [SonarQube Cloud](https://sonarcloud.io), войдите через GitHub и
   импортируйте публичный репозиторий `HolyDieVer/PQVault`. Эта конфигурация
   использует регион EU (`sonarcloud.io`). Выберите бесплатный Free или OSS plan,
   оставьте проект публичным и основную ветку `main`.
2. Выберите анализ **With GitHub Actions**. В **Administration → Analysis Method**
   отключите **Automatic Analysis**, если он включён: одновременно с CI он не нужен.
3. Скопируйте **Project key** и **Organization key** из настроек Sonar. Это
   идентификаторы, не отображаемые названия; не угадывайте их по имени репозитория.
4. В GitHub откройте **Settings → Secrets and variables → Actions**:

   | Тип | Имя | Значение |
   |---|---|---|
   | Repository variable | `SONAR_PROJECT_KEY` | Project key из Sonar |
   | Repository variable | `SONAR_ORGANIZATION` | Organization key из Sonar |
   | Repository secret | `SONAR_TOKEN` | Токен Sonar с правом Execute Analysis |

   Для Free plan токен создаётся в Sonar через **My Account → Security**.
   Не добавляйте токен в файлы, команды с открытым значением или переписку.
   Токен GitHub вместо него не подходит.
5. После публикации workflow в `main` откройте **Actions → Code quality → Run workflow**
   и выберите `main`. Первый анализ основной ветки нужен до анализа pull request.

При отсутствии этих настроек обычный запуск завершится явной ошибкой,
а не будет выдавать отсутствие анализа за успешную проверку.

## Что проверяется

- `scripts/check.sh --coverage`: форматирование Rust, Clippy с запретом
  предупреждений, workspace-тесты с `cargo-llvm-cov` и настоящий host JVM/JNI
  smoke test. Rust-покрытие сохраняется в `target/sonar/rust.lcov`.
- Android: JVM-тесты debug/release, JaCoCo 0.8.13 для debug JVM-тестов и Android
  Lint debug. XML-покрытие сохраняется в
  `android/app/build/reports/jacoco/debug/jacoco.xml`.
- Robolectric запускает Android ViewModel и Compose в `src/test`, Mockito
  подменяет границы Android Keystore и BiometricPrompt, а coroutine test
  dispatcher управляет асинхронными операциями. Эти зависимости используются
  только в тестах. Тесты проверяют реальные UI-действия, обработку ошибок,
  отмену и запоздалые callbacks; операции хранилища проходят через настоящий JNI.
- Rust LCOV включает workspace-тесты, JVM/JNI smoke test и вызовы JNI из
  Android JVM-тестов. CI передаёт `LLVM_PROFILE_FILE` между шагами и повторно
  собирает LCOV после Gradle, чтобы учесть все нативные вызовы.
- Sonar: Rust в шести crates, Kotlin и XML Android; сложность, дублирование,
  проблемы сопровождаемости и находки доступных правил безопасности.
- В Sonar импортируются JSON Clippy, XML Android Lint, Rust LCOV и JaCoCo XML.
  Для Kotlin передаются реальные dependency JARs из `compileDebugKotlin`,
  включая Android SDK. Перед анализом CI проверяет наличие обоих отчётов
  покрытия, чтобы отсутствие отчёта завершалось явной ошибкой.
- Тесты отделены от production-кода; JSON NIST-векторов, бинарные фикстуры,
  локальные базы, ключи и результаты сборки не входят в область анализа.

GitHub Actions закреплены по commit SHA; версии существующих зависимостей
Rust/Android не изменены, проверка целостности остаётся строгой. Новые
зависимости тестов и покрытия закреплены в Gradle lockfile; их SHA-256 сверены
с артефактами Maven Central / Google Maven и добавлены в verification metadata.
Для чистой x86_64-сборки
добавлены отсутствовавшие SHA-256 четырёх артефактов, сверенные с опубликованными
контрольными суммами: метаданные `junit-bom` 5.10.2 и 5.9.2 из Maven Central
и Linux AAPT2/POM `8.9.2-12782657` из Google Maven:
[5.10.2](https://repo.maven.apache.org/maven2/org/junit/junit-bom/5.10.2/junit-bom-5.10.2.module.sha256),
[5.9.2](https://repo.maven.apache.org/maven2/org/junit/junit-bom/5.9.2/junit-bom-5.9.2.module.sha256),
[AAPT2](https://dl.google.com/dl/android/maven2/com/android/tools/build/aapt2/8.9.2-12782657/aapt2-8.9.2-12782657-linux.jar.sha256),
[POM](https://dl.google.com/dl/android/maven2/com/android/tools/build/aapt2/8.9.2-12782657/aapt2-8.9.2-12782657.pom.sha256).
Workflow работает на GitHub-hosted Ubuntu x86_64,
не меняет локальное ARM/proot-окружение и не требует Android NDK для JVM-проверок.

## Как смотреть результат

В Sonar откройте проект: **Overview**, **Issues**, **Security Hotspots**, **Measures**.
Quality Gate — общий порог качества, а не оценка безопасности криптографии.
Настройки `sonar.qualitygate.wait=true` заставляют workflow дождаться результата:
непройденный gate или ошибка анализа делают запуск красным.

После первого запуска можно сделать **Checks and SonarQube** обязательной
проверкой в правилах защиты ветки `main`. Без этого красная проверка сама по себе
не запрещает merge. Правила защиты ветки эта конфигурация не меняет.

## Локальная проверка покрытия

Нужны JDK 17, Android SDK 35 и закреплённый Rust из `rust-toolchain.toml`.
Установите инструменты и запустите те же проверки, что использует CI:

```bash
rustup component add llvm-tools-preview
cargo install --locked --version 0.6.21 cargo-llvm-cov
bash scripts/check.sh --coverage
source <(cargo llvm-cov show-env --export-prefix)
cd android
./gradlew :app:jacocoDebugUnitTestReport :app:testReleaseUnitTest :app:lintDebug :app:writeSonarLibraries --console=plain
cd ..
cargo llvm-cov report --lcov --output-path target/sonar/rust.lcov
```

Без `--coverage` команда `bash scripts/check.sh` по-прежнему запускает обычные
Rust-тесты и JVM/JNI smoke test и не требует `cargo-llvm-cov`.

## Ограничения

- Для PR из fork и от Dependabot выполняются локальные проверки, но Sonar
  пропускается: GitHub не предоставляет им `SONAR_TOKEN`. Workflow не использует
  `pull_request_target` и не запускает чужой код с секретами репозитория.
- Если форматирование, компиляция, тесты или lint не проходят, анализ Sonar не
  запускается; причина видна в предыдущем шаге GitHub Actions.
- JVM-тесты Android используют Robolectric и синтетические ключи. Они проверяют
  контракт Android Keystore и BiometricPrompt, но не подтверждают свойства
  аппаратного хранилища ключей и работу реального биометрического сенсора.
  Instrumentation-тесты на устройстве в отчёты покрытия не входят.
- Порог coverage в Quality Gate не снижен. Импорт отчётов даёт реальное
  измерение, но сам по себе не гарантирует 80% покрытия нового кода: для этого
  могут понадобиться дополнительные тесты.
- Скрипты сборки, Java smoke-обвязка и Gradle-файлы не входят в анализ Sonar.
  Сборка APK и Android instrumentation на устройстве здесь не выполняются.
- CI передаёт выбранный публичный исходный код и результаты анализа в Sonar.
  Приложение остаётся offline; зелёный Quality Gate не заменяет независимый аудит
  и не разрешает хранить реальные пароли в этом прототипе.

Официальная документация: [GitHub Actions](https://docs.sonarsource.com/sonarqube-cloud/analyzing-source-code/ci-based-analysis/github-actions-for-sonarcloud),
[Rust](https://docs.sonarsource.com/sonarqube-cloud/analyzing-source-code/languages/rust),
[Kotlin](https://docs.sonarsource.com/sonarqube-cloud/analyzing-source-code/languages/kotlin).
