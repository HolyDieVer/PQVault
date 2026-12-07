# Біометрія та Sonar/UI — фактична перевірка 2026-12-07

Це історичний звіт збірки0.6.3. Після повідомленого користувачем збою enrollment
підготовлено0.6.4: [причина, зміни й нові перевірки](BIOMETRIC_BUGFIX_VERIFICATION.md).

Unaudited prototype, лише synthetic data. Звіт локальної перевірки коду й
артефактів; реальна політика Keystore/нового fingerprint enrollment не підтверджена.

Гілка feat/biometric-unlock. Перевірений code revision:
e0bb231ed6a54c5b31d6c1f5e0bf42b326a55c9e. Вихідна база:
f6afd748f8d57753523ae6cf944c942760968985.
Документація додається окремим commit без зміни перевіреного production/test tree.
APK versionName 0.6.3-prototype, versionCode 10;
compile/target SDK35, фактичний APK minSdk26. Реліз/tag/push не виконано.

## Зміни коду

- Невикористаний DeviceKey/provisioning і ресурси Discord/Steam прибрано.
  Старі IDs залишаються в моделі/зашифрованому файлі; UI показує key/folder.
  Ліцензійного UI/Valve тексту немає; повний ISC notice утримано в APK.
- Native enrollment вимагає current handle/key context і свіжого master;
  export обмежений тимчасовими96bytes. Biometric reopen автентифікує весь v1
  wrapper/body і модель перед handle. Password/v1/save/DEK rotation збережено.
- Локальний204-byte зашифрований slot поза backup/export, Strong-only API30+
  per-use Keystore/CryptoObject/doFinal, без phone-PIN або auto-regeneration.
  API26–29 password-only. Шаблони/хеші відбитків не записуються.
- Pending матеріал утримує controller і очищує на всіх виходах. Keystore/Cipher/
  prompt Binder операції винесено з guards; lease/UI/Compose очищуються до
  detached platform cancellation. Нові/запізнілі ключі й plaintext не публікують
  slot/сесію. Capability cache оновлюється на IO з epoch/foreground checks.
- Enrollment read перевіряє старий save baseline і не перебазовує його на
  підмінений provider file. Pins/lockfiles, metadata/parser/R8/ABI contracts збережено.

## Виконані перевірки

| Команда/перевірка | Фактичний результат |
|---|---|
| bash scripts/check.sh | exit0: fmt, warnings-denied Clippy,77 Rust tests, doc-tests, реальний JVM/JNI smoke incl PQC |
| bash scripts/build-apk.sh | exit0, Gradle8m56s: усі4 ABI, debug/release JVM, debug/release APK, instrumentation compilation, повний verifier кожного5 release APK |
| JVM debug/release |77/77 на кожній конфігурації,0failures/errors/skips;154executions77unique scenarios |
| lintDebug + lintRelease з ARM AAPT2 override | exit0,0errors, VectorPath0;24debug/16release warnings про unchanged pins |
| Optimized APK verifier |15 JNI signatures/exports,15 explicit wipe paths, public Application factory,16KiB ELF alignment,8retained icons/2removed, exact ISC bytes;5damaged DEX variants rejected |
| apksigner verify --verbose --print-certs | exit0 для всіх5APK; APK v2 signature, один development signer |
| codegraph sync + status | exit0, index up to date:88files/1949nodes/5816edges |
| Diff | git diff --check exit0; dependency pins/locks не змінено, PNG не додано |

Відтворено RED до production змін: legacy icon fallback; відсутні native API/
exports; oversized original JNI input nonwipe; copied-context/current-KEK bypass;
provider-baseline rebase; stalled Keystore cancellation/stale-key return.
GREEN включає7new Rust format+3FFI tests,6real biometric JNI scenarios та19
controller tests. Останні перевіряють реальні JCE GCM/AAD та blocked create/
lookup/doFinal/delete, late key/plaintext, replay, source/lease/foreground,
queued IO, corruption/bounds і actual JNI slot roundtrip.

Незалежні task reviews native/Sonar/UI погоджено. Android review знайшло
блокуючі Keystore виклики під cancellation guard; виправлено в e0bb231
і scoped re-review погоджено. Загальне рев'ю всього діапазону
f6afd74..d29b25f завершено: code/build готові, Critical/Important findings немає.
Minor actual ViewModel dispatcher/mutex coverage gap залишається явно позначеним;
device acceptance і fresh Cloud analysis непідтверджені.

Попередню full APK збірку навмисно зупинено SIGINT(exit130) для IPC fix; її лог
build-before-ipc-fix.log не є успішною перевіркою. Final build.log завершився exit0.
Локальні logs/JSON: .artifacts/biometric/check.log, build.log, lint.log,
results.json, apk-badging.log, signing-*.log.
Build повідомляє про ARM strip inability і пакує native libs intact;
фактичні ELF/export/ABI перевірки після цього пройшли.

## APK

Універсальний APK для ручної перевірки:
/sdcard/Download/PQVault-biometric-ef63b5bd8766.apk

SHA-256: ef63b5bd87663512b146b718ab6179f1f35100e82fd77f125c53ce96f00c1730. Розмір: 5390370bytes.
Це development build з незмінним versionCode10, не новий published0.6.3 release.
Certificate SHA-256:
255ec2d50c442ab6446d1ade278776dd841154329ffc809352f9c90eb56dfc49. Приватний signing key не публікується.

| ABI | Bytes | SHA-256 |
|---|---:|---|
| arm64-v8a | 2310073 | 397d08f28f90a70f79fd44bec95c0777e4dc3ff857d903510c5781984c9839bf |
| armeabi-v7a | 1991505 | df290ae27bd297982d8ef54710ec3e16852da1e2616a11092e52d6d3aa455e59 |
| x86 | 2415549 | 2ac3f865df42d365554bb52ac8d9fb62080e71d02d6cff7ce2d03a83de3940a4 |
| x86_64 | 2326075 | f78bdf23dca8f1f18ad9b4c1e46014c8e331fff4d4745e0381f7d36d57d19f61 |
| universal | 5390370 | ef63b5bd87663512b146b718ab6179f1f35100e82fd77f125c53ce96f00c1730 |

## Що не підтверджено

- **Device tests не виконано.** Instrumentation лише скомпільовано; APK не
  встановлювався/не запускався агентом. Користувач перевіряє телефон сам за
  [сценаріями](BIOMETRIC_DEVICE_CHECKS.md): positive Strong auth, новий fingerprint
  після phone PIN, deletion/re-enrollment, cancel/background/rotation, API26 startup,
  small-screen/dark/large-text/accessibility. Fake callback/skipped prompt/
  unconstrained replacement Keystore тести на пристрої теж не виконано.
- **Свіжого Sonar для виправленого commit немає.** Read-only API повторно показав
  latest main analysis2026-12-06T15:03:11+0000 revision
  f6afd748f8d57753523ae6cf944c942760968985,3OPEN issues:
  AaJL4fLGSbZruZ2gBjw5, AaJL4fLBSbZruZ2gBjw4, AaJL4fJtSbZruZ2gBjw3.
  Зелений старий gate не закриває їх. Публікація/remote CI потребує окремого
  погодженого кроку; push/PR/issue statuses не змінено. JSON:
  .artifacts/sonar/biometric-plan/final-*.json.
- Детермінований JVM тест actual ViewModel withContext dispatcher/mutex cancellation
  не додано: немає Android runtime/Robolectric/coroutines-test у pinned scope.
  Production controller/lease paths тестовано; VM cleanup ownership перевірено
  рев'ю та CodeGraph, device runtime залишається окремим критерієм.
- Стирання внутрішніх native/JCA/IME/compiler копій фізично не доведене.
  Вже запущена операція може завершитися після локального lock. Same-context
  authentic copies/rollback, OS/root compromise і malicious signed APK
  залишаються documented limits. Біометрія не є другим фактором portable password open.

## Рішення виконання

Працювали в явно зазначеному /root/projects/PQV на окремій гілці, зберігши
наявний CodeGraph/build cache й початкові plan documents. Спільна паралельна
робота в цьому checkout потребуватиме координації. Клон не індексовано.
