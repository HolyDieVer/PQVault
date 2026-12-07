# Ручні перевірки біометрії (лише synthetic БД)

Цей перелік не є звітом про виконання. Користувач перевіряє телефон сам.

1. Android30+ із сильною біометрією: відкрити/створити synthetic .pqv master-паролем, Settings -> ввімкнути біометрію. Неправильний master відхиляється, slot не замінюється. Правильний master + системна біометрія налаштовують shortcut.
2. Manual lock -> явне biometric open; редагування/save -> lock -> biometric reopen: нові дані збережені після ротації DEK. Cancel лишає заблоковану БД. Телефонний PIN сам не відкриває БД.
3. З налаштованою біометрією заблокувати БД, розблокувати телефон кодом, додати новий відбиток, спробувати biometric open: потрібен master. Повторити видалення всіх відбитків/новий enrollment. New shortcut лише після master і нового явного opt-in.
4. Під час prompt повернути/згорнути Activity, натиснути lock, швидко повернутися: запізнілі callbacks не відкривають БД/не зберігають новий shortcut. Existing auto-lock grace без pending prompt не змінений.
5. Disable -> master open працює. Видалений/corrupted local slot або missing key -> master required без auto-regeneration. Перенесений .pqv на інший пристрій/URI відкривається master і потребує нового opt-in.
6. API26–29/password-only або без strong biometrics: master create/open працює, shortcut недоступний.
7. Settings без окремого експорту копії та license/Valve UI; 8 іконок у picker,
   old discord/steam metadata через key/folder. Після «Зберегти» скопіювати `.pqv`
   файловим менеджером і відкрити master-паролем; локальний biometric slot не
   переноситься. Після невдалої provider write перевірити окреме recovery.

APK виконувати тільки з довіреної збірки. Real enrollment invalidation не доводиться JVM-моком, compileDebugAndroidTestKotlin або статичним KeyInfo contract. Інструментальні bypass/key-replacement тести описано в BiometricKeystoreTest; вони потребують тестового пристрою.

8. Під час enrollment замінити зовнішній synthetic файл іншою копією: операція
відхиляється, старий baseline не скидається й наступний save не затирає підміну.
9. Перевірити нові controls на маленькому екрані, у landscape, світлій/темній темі,
з найбільшим текстом і TalkBack: label майстер-пароля, cancel/back, disabled/busy
стани та клавіатура не приховують кнопки. Password paste дозволений.

10. У збірці0.6.4 після правильного master має з'явитися системне вікно біометрії.
    Cancel закриває його без червоної помилки; enrollment можна повторити на
    місці з новим master. Якщо збій повториться, зафіксувати Android version,
    появу/результат prompt і несекретний запис `PQVaultBiometric` з logcat.
    Паролі, ключі, вміст `.pqv` і біометричні дані не передавати.

Необов'язковий запуск скомпільованих instrumentation тестів на підключеному
**тестовому** пристрої з Android30+ і зареєстрованою сильною біометрією:

```bash
cd /root/projects/PQV/android
./gradlew :app:connectedDebugAndroidTest --console=plain \
  -Pandroid.aapt2FromMavenOverride=/root/projects/PQV/scripts/aapt2
```

Ця команда встановлює тестовий debug APK і виконує тести. Агент її не запускав.
Додавання нового відбитка й позитивна авторизація потребують ручної взаємодії;
самих KeyInfo assertions або skipped tests недостатньо. Перевіряйте результат
і кількість реально виконаних/пропущених тестів. Звіт автоматичної перевірки:
[BIOMETRIC_VERIFICATION.md](BIOMETRIC_VERIFICATION.md).
