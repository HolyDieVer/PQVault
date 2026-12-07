Працюй у /root/projects/PQV. Реалізуй погоджені виправлення PQVault
та біометричне відкриття. Спілкуйся українською.

Спочатку прочитай:
- AGENTS.md;
- PQVault_Android_PQC_Bootstrap.md;
- README.md;
- docs/THREAT_MODEL.md;
- docs/CRYPTO_SPEC.md;
- docs/DEVELOPMENT.md;
- docs/superpowers/plans/2026-12-07-sonarqube-findings.md;
- docs/superpowers/plans/2026-12-07-new-chat-handoff.md.

Поточний стан: створено лише два документи плану, вони ще не
закомічені. Application-код не змінено, біометрію не реалізовано.
Перевір git status і збережи наявні зміни.

1. Усунення Sonar/UI-зауважень

У зафіксованому Sonar-аналізі три issues: одна security-знахідка
Keystore та два попередження про складні контури Discord/Steam.

Прибери невикористаний DeviceKey і його provisioning-виклик.
Для майбутньої біометрії не перевикористовуй старий незахищений ключ.

Видали іконки Discord/Steam та їхні пункти вибору. PNG не створюй.
Старі icon_id мають залишатися допустимими в моделі й показувати
стандартні key/folder без втрати даних або автоматичного перезапису БД.

Прибери зі Settings ліцензійний діалог і текст Valve/Steam.
Обов’язковий ISC notice решти іконок збережи всередині APK,
включно з optimized release після resource shrinking.

2. Дизайн та реалізація біометрії

Спочатку визнач вузькі native API, зашифрований локальний slot,
його authenticated binding до БД, parser limits і lifecycle.
Збережи сумісність .pqv v1 та відкриття майстер-паролем.

Врахуй: сесія утримує password-equivalent KEK, а DEK змінюється
при кожному save. Простого кешування старого DEK недостатньо.

Біометрія — явний opt-in. Увімкнення й повторне налаштування
вимагають свіжої перевірки майстер-пароля конкретної БД.
Відбитки, їхні шаблони чи хеші у файл не записуй.

Keystore-ключ має вимагати сильну біометрію кожного використання.
Для API 30+:
- setUserAuthenticationRequired(true);
- setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG);
- setInvalidatedByBiometricEnrollment(true).

Не дозволяй DEVICE_CREDENTIAL або код телефона як заміну біометрії.
Використовуй CryptoObject і реальний auth-bound decrypt.
Сам successful callback чи Boolean не повинен відкривати БД.

Додавання нового відбитка має інвалідувати старий ключ.
Після invalidation не створюй новий доступ автоматично:
БД залишається заблокованою до перевірки майстер-пароля.

Збережи minSdk 26. На пристроях без потрібної політики біометрії
залишається відкриття майстер-паролем.

3. Перевірки

Перевір Rust/JVM/native contracts, save/reopen, старі файли,
перенесення, пошкоджені slots, неправильний пароль, cancel,
background/manual lock і запізнілі callbacks.

Перевір підроблений successful callback, пропущений prompt
та новий ключ без обмежень: вони не дають доступу до старого slot.

На реальному тестовому пристрої перевір:
телефон відкрили кодом → додали чужий відбиток →
старий ключ інвалідовано → для БД потрібен майстер-пароль.

Виконай bash scripts/check.sh, bash scripts/build-apk.sh,
codegraph sync і codegraph status. Перевір свіжий Sonar-аналіз
саме commit із виправленнями.

Використовуй лише synthetic data. Збережи dependency pins,
authenticated metadata, bounded parsers та wipe/lease/R8/ABI contracts.

Онови документацію й повідом фактичні результати перевірок.
Якщо device tests недоступні, явно познач їх непідтвердженими.
Не називай compilation instrumentation виконанням на пристрої.

Виконання локального коду/перевірок: див. docs/BIOMETRIC_VERIFICATION.md. Device tests і fresh Cloud analysis залишаються непідтвердженими; початковий стан цього prompt вище — історичний.
