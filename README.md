# OBS Payment Service

Платіжні інструкції корпоративного ДБО: створення й редагування чернетки, перевірки, підготовка до підписання, авторизація окремим сервісом, відправка, історія та банківські результати. Java 25, Spring Boot 4.0.11, Spring Framework 7, Spring Data JPA, PostgreSQL 18, Flyway, REST і Spring gRPC. Один Maven-проєкт та виконуваний JAR.

Підтримуються `DOMESTIC` (гривневі й бюджетні), `INSTANT`, `INTERNAL` (між власними рахунками), `DOMESTIC_FX` та `SWIFT`. Криптографічні підписи, групи підписантів, MFA, депозити, кредити й обмін валют належать окремим сервісам. [Рішення щодо перенесення та полів legacy](docs/domain-boundaries.md).

## Платіжний цикл

```text
DRAFT → READY → AUTHORIZED → QUEUED → SENDING → IN_BANK → EXECUTED / REJECTED
                                  ↑            │
                                  └── retry ───┘
                                               └→ FAILED
DRAFT / READY / AUTHORIZED / UNDER_REVIEW → CANCELLED
AUTHORIZED → UNDER_REVIEW → QUEUED / REJECTED (перевірка безпеки)
SENDING (вичерпані повтори без відповіді банку) → OUTCOME_UNKNOWN → IN_BANK або FAILED, коли банк відповість
OUTCOME_UNKNOWN, FAILED (банк не отримував платіж) → QUEUED через RetryPayment
```

Редагуються лише чернетки. `READY` фіксує незмінні реквізити та SHA-256 content hash із версованого канонічного кодування. Дозволений mTLS workload сервісу підписів викликає `AuthorizePayment` з clientId, paymentId, expectedRevision, contentHash та непрозорим authorizationReference. Тут підписи не створюються і не перевіряються. Без цієї авторизації `submit` відхиляється.

Платіж, його ревізія, аудит, збережена ідемпотентна відповідь і завдання відправки змінюються атомарно у власній схемі `payment`. Усі JPA-сутності — класи. Spring Data repositories виконують запити й блокування; PostgreSQL генерує UUIDv7 для збережених сутностей. Посилання clientId/userId/accountId не утворюють зв'язків із чужими таблицями.

`Idempotency-Key` обмежений компанією та користувачем або workload. Повтор точного запиту повертає початкову відповідь, включно з початковою ревізією; інша операція або інші реквізити з тим самим ключем дають конфлікт. Перед поверненням повторної відповіді користувацький доступ перевіряється знову. Row locks та expectedRevision захищають конкурентні зміни. Ідентифікатори банківських подій зберігаються для повторних callbacks.

REST-контролери та gRPC endpoints містять лише методи ендпоінтів; DTO, перетворення запитів і обробка transport-помилок винесені в окремі класи. Доступ до репозиторіїв проходить через application-сервіси. `PaymentReads` відповідає за читання та перевірку платежів у `readOnly`-транзакціях без ексклюзивних блокувань; `PaymentValidation` перевіряє реквізити й політики рахунків. `PaymentOperations` виконує зміни стану, а спільний `PaymentRequests` забезпечує ідемпотентність звичайних і зарплатних платежів у транзакції зміни. Ексклюзивні row/advisory locks використовуються лише в командах запису/зміни та обробці outbox. Перевірка платежу читає поточний зафіксований знімок і перевіряє `expectedRevision`; перед подальшою зміною команда повторно перевіряє ревізію під блокуванням.

Черга відправлення використовує `FOR UPDATE SKIP LOCKED`. Перед викликом конектора сервіс перевіряє строк оренди запису та ревізію платежу, змінює токен оренди й фіксує в БД потребу звірки. Мережевий виклик відбувається поза транзакцією. Відправлення починається не раніше `documentDate` у `Europe/Kyiv`. Дата валютування для банку міститься у `valueDate`.

Після втрати відповіді, перезапуску під час відправлення або ручного `RetryPayment` сервіс викликає [LookupPaymentBank](docs/bank-connector.md#reconciliation) з тим самим `payment_id`. Підтверджений прийом переводить платіж у `IN_BANK`. Тільки гарантоване неприйняття дозволяє нову спробу після всіх перевірок. За невідомого результату повторюється лише запит статусу. `FAILED / DISPATCH_ATTEMPTS_EXHAUSTED` не є підтвердженням відсутності списання. Для звірки зберігайте початковий платіж.

## Перевірки та доступ

REST отримує ідентичність із Bearer token через Auth. Профіль, компанія і користувач беруться з перевіреного контексту; запит не може їх підмінити. Членство й права перевіряються через Corporate Access без позитивного кешу. Делеговані gRPC методи додатково потребують дозволеного mTLS workload з єдиним SPIFFE URI SAN. Списки користувацьких викликачів, авторизаторів і банківських callbacks не перетинаються.

Перевіряються додатна сума, валюта, дати, реквізити, IBAN/checksum/MFO, податкові блоки, фактичні учасники, SWIFT BIC/комісії/кореспонденти та межі довжин. Незавершені поля дозволені у чернетці; `validate` і `ready` перевіряють повноту. Account-service перевіряє право використання вихідного рахунку, належність компанії, стан, валюту й ліміт одного платежу; перевірка повторюється при submit/retry. Для власного переказу одержувач має бути активним рахунком тієї ж компанії й валюти, доступним для читання. Рахунок комісій SWIFT має належати компанії, бути активним у UAH і дозволеним для платіжних операцій.

Сервіс не резервує кошти й не веде бухгалтерський баланс. Конектор і банк повинні повторно перевірити актуальну можливість виконання, залишок, банківські правила й авторизацію під час відправки. Користувацькі токени в БД, outbox і банківський запит не записуються.

## API

REST: `/api/v1/payments`. [Маршрути, JSON і приклади](docs/API.md).

`POST /api/v1/payments/uah` створює повну гривневу чернетку для контрагента, бюджету або власних рахунків з датами, порядком переказу, IBAN і структурованим ПДВ. Власний одержувач визначається через Account-service. Останні проведені банком операції й підсумки за рахунком доступні через `/api/v1/payments/accounts/{accountId}/operations` та `/operations/summary`, з напрямками ALL/INCOMING/OUTGOING і періодом. Банк-конектор завантажує рухи через окремий захищений [account_operations.proto](src/main/proto/obs/payment/v1/account_operations.proto); без імпорту банківської історії список порожній. Баланси й перелік власних рахунків надає Account-service.

gRPC: `obs.payment.v1.PaymentService`, [payment.proto](src/main/proto/obs/payment/v1/payment.proto). Користувацькі методи мають `corporate_context_token`; авторизація підписаного документа й банківські callbacks мають окремі workload permissions. Споживачі генерують stubs із proto; виконуваний JAR не є Java-бібліотекою API.

Окремий `obs.payment.v1.PaymentBackofficeService`, [payment_backoffice.proto](src/main/proto/obs/payment/v1/payment_backoffice.proto), дає Backoffice перегляд платежів різних компаній, деталей і історії. Цей контракт містить лише `ListPayments`, `ReadPayment` та `ListHistory`. Доступ дозволяється лише exact SPIFFE identity зі списку `PAYMENT_BACKOFFICE_READERS` через обов'язковий mTLS; цей список не може перетинатися з корпоративними викликачами, авторизаторами або банківськими callbacks. Токени корпоративних користувачів тут не використовуються.

Backoffice до виклику перевіряє живу employee-сесію, MFA, дозволений IP і capability `payments.read`, та передає перевірений `employee_id` для атрибуції. Payment довіряє цій ідентичності лише від окремо дозволеного Backoffice workload; самої UUID у запиті недостатньо для доступу. Успішні перегляди записуються до `payment.backoffice_read_audit` з employee UUID, перевіреним workload, операцією, UUID ресурсу й часом, без реквізитів платежу або токенів. Backoffice окремо записує спроби й відмови.

Пошук має optional `client_id`, state, type, currency та інтервал creation time `[created_from, created_to)`. Сортування — creation time DESC, UUID DESC, page 0..10000, size 1..100 (типово 50), відповідь має `has_next`. У detail/history optional `client_id` звіряє компанію; невідповідність дає `NOT_FOUND`. Історія має таке саме обмеження page/size. Перегляд не змінює ревізій, платіжного стану або історії виконання та не відкриває жодної платіжної мутації.

Відправка виконується реальним gRPC клієнтом до банківського конектора з обов'язковим mTLS. [Контракт, вимоги до дедуплікації та відповідність legacy-прикладу](docs/bank-connector.md). Конектор має реалізувати цей контракт, отримати банківські реквізити й підписи та виконати банківський протокол. Прямий банківський HTTP-протокол тут не реалізований. Без налаштованого конектора жоден платіж не отримує успішний стан відправки.

Перед відправленням Payment читає авторитетне evidence з eSign через окремий mTLS client, звіряє ідентичність, SHA-256 й підписані реквізити, та передає точне JSON body у `signed_body` разом із detached CMS і публічними сертифікатами. Тіло не пересеріалізується. Конектор має використовувати ці bytes для банківського JSON body й перевірки підписів.

Тестовий шлях без криптографії потребує `PAYMENT_TEST_SIGNING_ENABLED=true` та профілю `dev`/`test`, окремо від прапорця eSign. Типово вимкнений; із активним `prod`/`production` запуск заборонений. Посилання `esign-test:` й позначка `TEST` зберігаються до конектора; окремі тестові погодження не стають CMS. Після вимкнення режиму такі авторизації, submit і retry відхиляються.

## Збірка та запуск

Для запуску потрібен SunJSSE з `X25519MLKEM768` (перевірено на Temurin 25.0.5.1). [Спільна політика TLS 1.3](../obs-tls/README.md) забороняє класичний обмін ключами. Перед прямим викликом Maven виконайте `mvn -f ../obs-tls/pom.xml install`.

Потрібні JDK 25, Maven та запущений Docker:

```bash
./scripts/verify.sh
# на macOS, якщо системний java використовує іншу версію:
JAVA_HOME=/opt/homebrew/opt/openjdk@25 ./scripts/verify.sh
docker build -f Dockerfile -t obs-payment-service:0.1.0 ..
```

Тести запускають ізольований PostgreSQL 18 і тимчасові TLS CA; перевіряють REST, справжні gRPC/mTLS виклики, перевірки й доступ, ідемпотентність, конкуренцію, ревізії, авторизацію хешу, outbox, відновлення lease та банківські результати. Live банк, сервіс підписів і deployment не використовуються в тестах.

```bash
export PAYMENT_DB_PASSWORD='local-password'
docker compose up -d postgres
export PAYMENT_DB_URL='jdbc:postgresql://localhost:5436/obs_payment'
export PAYMENT_DB_USERNAME='obs_payment'
# установіть server PEM paths і конфігурацію інтеграцій, описані нижче
SPRING_PROFILES_ACTIVE=dev java -jar target/obs-payment-service-0.1.0-SNAPSHOT.jar
```

HTTP:8080 (через TLS ingress), gRPC:9090 (обов'язковий mTLS). Публічні тільки health/liveness/readiness; readiness перевіряє БД.

| Змінна | Призначення |
| --- | --- |
| PAYMENT_DB_URL / PAYMENT_DB_USERNAME / PAYMENT_DB_PASSWORD | Власна PostgreSQL БД |
| PAYMENT_TLS_CERTIFICATE / PAYMENT_TLS_PRIVATE_KEY / PAYMENT_TLS_CA | Серверний PEM certificate/key і CA клієнтів |
| PAYMENT_DELEGATED_CALLERS | SPIFFE URI SAN сервісів, що викликають API від імені користувача |
| PAYMENT_AUTHORIZERS | Окремі SPIFFE URI SAN сервісу підписів |
| PAYMENT_BANK_UPDATERS | Окремі SPIFFE URI SAN конекторів банківських callbacks |
| PAYMENT_BACKOFFICE_READERS | Окремі SPIFFE URI SAN Backoffice, що можуть викликати лише employee read API |
| PAYMENT_AUTH_ADDRESS / PAYMENT_ACCESS_ADDRESS / PAYMENT_ACCOUNT_ADDRESS | gRPC адреси Auth, Corporate Access і Account |
| PAYMENT_ACCOUNT_READER_TLS_CERTIFICATE / PAYMENT_ACCOUNT_READER_TLS_PRIVATE_KEY / PAYMENT_ACCOUNT_READER_TLS_CA | Окрема mTLS-ідентичність для `ReadAccount`, дозволена в `ACCOUNT_READERS` |
| PAYMENT_DEPENDENCY_TLS_CERTIFICATE / PAYMENT_DEPENDENCY_TLS_PRIVATE_KEY / PAYMENT_DEPENDENCY_TLS_CA | mTLS для цих залежностей |
| PAYMENT_BANK_ADDRESS / PAYMENT_BANK_TLS_CERTIFICATE / PAYMENT_BANK_TLS_PRIVATE_KEY / PAYMENT_BANK_TLS_CA | Адреса й mTLS банківського конектора |
| PAYMENT_BANK_DEADLINE_MS | Deadline відправки, типово 10000 мс |
| PAYMENT_ESIGN_ADDRESS / PAYMENT_ESIGN_TLS_CERTIFICATE / PAYMENT_ESIGN_TLS_PRIVATE_KEY / PAYMENT_ESIGN_TLS_CA | Окрема адреса та mTLS читача signing evidence |
| PAYMENT_ESIGN_DEADLINE_MS / PAYMENT_ESIGN_MAX_RESPONSE_BYTES | Deadline та обмеження evidence, типово 1500 мс / 16 MiB |
| PAYMENT_TEST_SIGNING_ENABLED | Тестові погодження без CMS, типово false; тільки dev/test |
| PAYMENT_DISPATCH_ENABLED / PAYMENT_DISPATCH_POLL_INTERVAL_MS | Увімкнення worker і період polling, типово true / 1000 мс |
| PAYMENT_HTTP_PORT / PAYMENT_GRPC_PORT | Порти, типово 8080 / 9090 |
| PAYMENT_OTLP_ENDPOINT / PAYMENT_TRACE_SAMPLE_RATE | Телеметрія, типово localhost:4318 / 0.1 |

Додайте SPIFFE identity Payment-service до `AUTH_SESSION_READERS`, `ACCESS_RESOURCE_CALLERS` та `ACCOUNT_DELEGATED_CALLERS`. Поточний Auth audience — `obs-corporate-api`, сумісний із сусідніми OBS-сервісами. Corporate Access має надати потрібні права PAYMENTS_READ/READ, PAYMENTS_CREATE/CREATE, PAYMENTS_SEND/SEND та PAYMENTS_CANCEL/CANCEL на ресурс PAYMENT. Для create/list resourceId — clientId, для конкретного платежу — paymentId; Account окремо перевіряє право на ACCOUNT. DNS імена мають збігатися з TLS SAN.

Окрему ідентичність `PAYMENT_ESIGN_TLS_*` додайте до eSign `ESIGN_EVIDENCE_READERS`. Вона не повинна збігатися з його delegated/document-owner identities. Без цієї інтеграції відправлення завершується повторюваною недоступністю evidence, навіть якщо банківський конектор налаштований.

Усі allowlists типово порожні. Часткова конфігурація dependency mTLS відхиляється при старті; відсутні Auth/Access/Account дають 503, відсутній bank connector — повторюваний збій відправки. Локального bypass немає. У production міграції слід виконувати окремою роллю, runtime надавати доступ лише до схеми payment. Строки збереження аудиту та receipts/подій потрібно встановити окремо; видалення ключів дедуплікації потребує узгодженого періоду повторів. Збережені хеші й snapshot-кодування є версованим контрактом для майбутніх міграцій.

### Довідники й курси НБУ

Перевірка платежу (`validate`, `ready`, `submit`, `retry`) звіряє коди з `obs-reference-data-service`. Код, якого немає в завантаженому довіднику, блокує платіж:

| Поле | Довідник | Помилка |
| --- | --- | --- |
| `beneficiary.bankCode` | `banks`, лише чинні банки, НБУ й Казначейство | `BANK_NOT_OPERATING` |
| `taxes[i].code` | `tax_payment_codes`, лише коди платників | `UNKNOWN_TAX_CODE` |
| `swift.operationCode` | `kl_r040`, код статті платіжного балансу НБУ | `UNKNOWN_OPERATION_CODE` |
| `swift.beneficiaryBic`, BIC кореспондентів | `bic` | `UNKNOWN_BIC` |
| `beneficiary.account` для SWIFT | `iban_countries` | `INVALID_IBAN_LENGTH` |

Якщо довідник не завантажено або сервіс недоступний, платіж не блокується: поле отримує попередження `NOT_VERIFIED`. `regulatoryAssessment` містить гривневий еквівалент за офіційним курсом на сьогодні, ознаку порога (`PAYMENT_REFERENCE_THRESHOLD_UAH`, типово 400000) і потребу валютного нагляду, якщо вона випливає з даних. Невідомі значення лишаються порожніми.

Підключення: `PAYMENT_REFERENCE_ADDRESS`, `PAYMENT_REFERENCE_TLS_CERTIFICATE`, `PAYMENT_REFERENCE_TLS_PRIVATE_KEY`, `PAYMENT_REFERENCE_TLS_CA` разом, SPIFFE identity Payment — у `REFERENCE_READERS`. Без адреси коди не перевіряються. Відповіді кешуються на 5 хвилин.

### Перевірка на санкції

Під час `submit`, `retry`, виходу з ручного розгляду та перед кожним фактичним відправленням перевіряються отримувач, його банк, фактичний платник і отримувач та кореспонденти. Виняток діє для `INTERNAL` між двома різними рахунками клієнта без зазначених сторін і без SWIFT-реквізитів.

- Якщо потрібне рішення працівника або платіж заблоковано, команда отримує `409 PAYMENT_UNDER_REVIEW`. Стан інструкції зберігається, причина клієнту не розкривається.
- Для дозволу потрібні `CLEAR` і канонічний ненульовий UUID `screening_id`. Якщо відповідь відсутня, дозвіл неповний або списки застаріли, команда отримує `503 COMPLIANCE_UNAVAILABLE` і платіж не відправляється.

Задайте разом `PAYMENT_COMPLIANCE_ADDRESS`, `PAYMENT_COMPLIANCE_TLS_CERTIFICATE`, `PAYMENT_COMPLIANCE_TLS_PRIVATE_KEY` і `PAYMENT_COMPLIANCE_TLS_CA`. Додайте SPIFFE-ідентичність Payment до `COMPLIANCE_SCREENING_CALLERS`. Без конфігурації платежі, для яких потрібна перевірка, отримують `503 COMPLIANCE_UNAVAILABLE`. Часткова конфігурація зупиняє запуск.

### Антифрод і перевірка безпеки

`submit` після перевірки хешу й санкцій запитує рішення `obs-anti-fraud-service` ([контракт](src/main/proto/obs/antifraud/v1/payment_risk.proto)). Одна ревізія платежу має одне рішення; повтор після втраченої відповіді повертає те саме.

```text
AUTHORIZED ─submit─► CLEARED ──────────► QUEUED
                   ► PENDING_REVIEW ───► UNDER_REVIEW ─► RELEASED ► QUEUED
                   │                                  ├► REJECTED / EXPIRED ► REJECTED
                   │                                  └► клієнт скасував ► CANCELLED
                   ► REJECTED ─────────► REJECTED
                   ► немає відповіді ──► лишається AUTHORIZED, 503 SECURITY_REVIEW_UNAVAILABLE
```

- Клієнт бачить лише нейтральні коди `SECURITY_REVIEW_DECLINED` і `SECURITY_REVIEW_EXPIRED`. Причини бачить аналітик у Backoffice.
- Платежі в `UNDER_REVIEW` перевіряє фонове завдання. Перед чергою санкційна перевірка повторюється, бо за час розгляду списки могли змінитися.
- Переказ між власними рахунками передається без отримувача.
- Перед кожною новою відправкою, зокрема після `retry`, сервіс звіряє хеш інструкції, стан і валюту рахунків, докази підпису й санкції. Через `CheckPaymentDispatch` він отримує актуальне рішення для початкового `assessment_id`, клієнта, платежу й хешу. Відповідь має бути не старшою за 30 секунд. Допустиме випередження годинника становить 5 секунд.
- Відмова антифроду зупиняє відправлення з `SECURITY_REVIEW_DECLINED`. Недоступність контролів, блокування рахунку чи очікування санкційного рішення залишають платіж у `QUEUED`. Повторна перевірка через 30 секунд не витрачає спроб банківського відправлення. Відстежуйте події `DISPATCH_DEFERRED` і вік черги.
- **Без `PAYMENT_ANTI_FRAUD_ADDRESS` жоден платіж не відправляється.**

Змінні: `PAYMENT_ANTI_FRAUD_ADDRESS`, `PAYMENT_ANTI_FRAUD_TLS_CERTIFICATE`, `PAYMENT_ANTI_FRAUD_TLS_PRIVATE_KEY`, `PAYMENT_ANTI_FRAUD_TLS_CA` разом; `PAYMENT_ANTI_FRAUD_DEADLINE_MS` (1500), `PAYMENT_ANTI_FRAUD_REVIEW_INTERVAL` (PT30S), `PAYMENT_ANTI_FRAUD_POLL_INTERVAL_MS` (5000). SPIFFE identity Payment додайте до `FRAUD_PAYMENT_CALLERS`.

### Оновлення черги платежів

1. Оновіть антифрод для `CheckPaymentDispatch` і банківський конектор для `LookupPaymentBank`. Перевірте mTLS та дозвіл `ReadAccount` для окремого читача. Синхронізуйте годинники.
2. Зупиніть старі відправники на всіх репліках (`PAYMENT_DISPATCH_ENABLED=false`) і дочекайтеся завершення активних запитів. Застосуйте `V14__dispatch_controls.sql`. Для старих спроб та ручних повторів міграція вимагає звірки з банком.
3. Увімкніть оновлені відправники. Якщо стара черга не має `assessment_id`, антифрод має однозначно визначити початкову оцінку за даними інструкції. За відсутності однозначного збігу платіж чекає перевірки. Не запускайте одночасно старі й нові відправники.

### Підписи за матрицею

Платіж підписують групи з матриці компанії через eSign. Одна людина може підписати за кілька груп. Перед відправкою в банк сервіс перевіряє, що байти кожного підпису містять цей самий платіж, групу, підписанта й сесію матриці; банк отримує їх у `signatures[].signed_body`.

### Довідник отримувачів

Отримувачі компанії: `/api/v1/payments/beneficiaries`. Перегляд — `PAYMENTS_READ/READ`, зміни — `PAYMENTS_CREATE/CREATE`. [Маршрути й приклад](docs/API.md#довідник-отримувачів).

- Реквізити проходять ті самі перевірки, що й платіж: IBAN, МФО, податковий код, BIC, довідники НБУ. Недоступний довідник дає попередження `NOT_VERIFIED`.
- Після виконання платежу банком отримувач додається сам (`source: PAYMENT`). Збережені людиною реквізити платіж ніколи не змінює. Зарплатні платежі й перекази між власними рахунками не додаються.
- `requisitesChangedBy` і `requisitesChangedAt` показують, хто й коли замінив рахунок або банк. **Покажіть це перед оплатою:** підміна рахунку — поширений спосіб шахрайства. Повна історія — `/{id}/history`.
- Унікальність — рахунок, BIC і податковий код разом, бо на одному транзитному рахунку банку бувають різні отримувачі.
- Зміна довідника не впливає на вже створені платежі.

### Імпорт із CSV і пакети

Пакет (`/api/v1/payments/batches`) об'єднує до 500 платежів для спільних дій. Кожен платіж лишається звичайним: має власний стан, підписи, рішення антифроду й історію. Платіж може належати лише одному пакету. [Маршрути, колонки й приклад](docs/API.md#пакети-та-імпорт-csv).

- **Імпорт.** Правильні рядки стають чернетками одного пакета, решта повертається з причинами. `dryRun=true` лише перевіряє. Права на рахунок і ліміти перевіряє `ready`.
- **Повтори.** Той самий `Idempotency-Key` і файл повертають перший результат. Рядок з уже використаними номером і датою документа отримує `DUPLICATE`.
- **Довідник отримувачів** доповнює лише порожні реквізити й лише тоді, коли отримувач однозначний.
- **Команди** `ready`, `submit`, `cancel` виконуються порціями до 50 платежів. Повторюйте з `afterPosition` із попередньої відповіді, доки `nextAfterPosition` не стане порожнім.

**Увага: антифрод рахує перші платежі на нові рахунки.** Типово за 24 години від п'ятого такого платежу він затримує, а від двадцятого **відхиляє остаточно** (`FRAUD_PAYMENT_FAN_OUT_HOLD`, `FRAUD_PAYMENT_FAN_OUT_DENY`). Для великих реєстрів нових отримувачів ці межі треба узгодити з банком.

### Платежі всіх компаній людини

`GET /api/v1/payments/companies` для кожної компанії, де людина має `PAYMENTS_READ/READ`, повертає кількість платежів: `ready` — чекають підписів, `authorized` — підписані, але не відправлені, `underReview` — на перевірці банку. Чи потрібен підпис саме цієї людини, показує `GET /api/v1/esign/pending`.

### Платежі для бюджету

gRPC `PaymentBudgetService.ListBudgetPayments` віддає `obs-budget-service` підписані платежі, які банк ще не провів, або названі платежі в будь-якому стані. Перекази між власними рахунками не повертаються. Виконаний платіж без проводки чекають 5 днів. Дозволено лише `PAYMENT_BUDGET_READERS`; права людини перевіряє сам сервіс бюджету.

### Масові виплати ФОП

Довідник ФОП (`/api/v1/payments/contractors`) зберігає реквізити й договір. Реєстр виплат (`/api/v1/payments/payouts`) створює пакет, де кожен акт — окремий платіж. Далі діють звичайні команди пакета: `ready` → підписання → `submit`. [Маршрути й файли](docs/API.md#масові-виплати-фоп).

- **Рішення окремо для кожної виплати.** Антифрод, санкції та ліміти перевіряють кожен платіж. Затримані й відхилені видно в `/payouts/{id}/lines?state=UNDER_REVIEW` та `state=REJECTED`; решта йде далі.
- **Реєстр створюється повністю або не створюється.** Один помилковий рядок повертає звіт з причинами, жодного платежу не з'являється. `dryRun=true` лише перевіряє.
- **Акт не можна оплатити двічі.** Той самий ФОП, договір, номер і дата акта дають `ACT_ALREADY_PAID`, доки попередній платіж не `CANCELLED` або `REJECTED`. `FAILED` теж рахується: чи прийняв його банк, невідомо.
- **Повторна виплата** (`/reissue`) створює нові платежі замість відхилених чи скасованих, з теперішніми реквізитами. Їм потрібні нові підписи й нове рішення антифроду.
- **Зміна рахунку** видна в `requisitesChangedBy/At`: підміна реквізитів знайомого ФОП — типове шахрайство.
- `newRecipients` — скільки рахунків компанія ще ніколи успішно не оплачувала.

**Великі реєстри нових ФОП.** За типових меж антифроду з реєстру на 100 нових рахунків за добу 4 підуть одразу, 15 чекатимуть аналітика, решту буде відхилено. Якщо хтось із підписантів протягом 72 годин змінював пароль, автентифікатор чи контакти або мав ризиковий вхід за останні 12 годин, затримано буде й перші 4. Відхилені можна виплатити повторно наступної доби, коли звільниться ліміт. Інші межі встановлює банк: `FRAUD_PAYMENT_FAN_OUT_HOLD`, `FRAUD_PAYMENT_FAN_OUT_DENY`.

### Регулярні платежі

Компанія один раз підписує розпорядження з фіксованим отримувачем, сумою та розкладом, а платежі за ним створює сервіс. [Маршрути й приклад](docs/API.md#регулярні-платежі).

```text
DRAFT → READY → (підпис за матрицею) AUTHORIZED → ACTIVE ⇄ PAUSED
                                                  └► COMPLETED
будь-який незавершений стан → CANCELLED
```

- **Підпис** охоплює все: реквізити, суму, періодичність і дату завершення (до 5 років). Будь-яка зміна потребує нового розпорядження. `totalAmountMinor` — найбільша сума, яку воно може витратити.
- Змінюються лише дата, номер документа (`RENT-1`, `RENT-2`) і `{period}` у призначенні — місяць за розкладом, наприклад `02.2027`.
- **Кожен платіж** проходить перевірку рахунку, довідників, санкцій та антифроду. Якщо сервіс недоступний, платіж чекає; причину видно у `waitingFor`.
- Закритий рахунок чи нечинні реквізити зупиняють розпорядження: `PAUSED` і `pauseReason`.
- Пауза або скасування забирає й платіж, який ще не відправлено. Після відновлення пропущені дні **не оплачуються**. Якщо не працював сам сервіс, платіж виконується із запізненням.
- **Ліміт платежу та права на рахунок перевіряються під час `ready` і `activate`**, від імені людини, яка це робить. Пізніше зниження ліміту чи звільнення цієї людини розпорядження не зупиняє: його треба призупинити.
- Вихідні відомі завжди, свята — з довідника `non_working_days`, який завантажує банк.

Підтримуються гривневі платежі та перекази між власними рахунками. SWIFT не підтримується: йому потрібні окремі підстави щоразу. **Банк має погодитися виконувати платежі за підписом розпорядження.** Перед відправкою сервіс перевіряє, що платіж точно випливає з підписаного тексту, і передає його в `standing_order`.

Змінні: `PAYMENT_STANDING_ORDERS_ENABLED` (true), `PAYMENT_STANDING_ORDERS_POLL_INTERVAL_MS` (60000).

### Події проведених операцій

`RecordAccountOperation` у тій самій транзакції ставить нову операцію в `payment.account_operation_outbox`. Після підтвердження брокером подія [`AccountOperationEvent`](src/main/proto/obs/payment/v1/account_operation_events.proto) вважається опублікованою в `obs.payment.account-operations.v1`; ключ запису — `accountId`. З неї `obs-statement-service` будує виписки. Точний повтор від банку нової події не створює.

Доставка at-least-once без гарантії порядку; `eventId` не змінюється між спробами. Недоступний брокер не блокує запис операцій: події чекають у черзі, пауза між спробами зростає до 60 секунд. Міграція V6 ставить у чергу й операції, збережені раніше.

Брокер спільний з аудитом (`AUDIT_KAFKA_BOOTSTRAP_SERVERS`). `PAYMENT_OPERATION_EVENTS_RELAY_ENABLED=false` призупиняє публікацію, але не накопичення. Інші налаштування: `PAYMENT_OPERATION_EVENTS_TOPIC`, `_POLL_INTERVAL_MS`, `_BATCH_SIZE`, `_PUBLISH_TIMEOUT_MS`. Топік створює `obs-statement-service/scripts/create-kafka-topics.sh`.

### Transactional audit

Mutations append protobuf JSON audit events to `payment.audit_outbox` in their local database transaction. A local relay publishes to `obs.audit.events.v1` with idempotence and broker acknowledgements; retry preserves event IDs. Rejected attempts are written independently after business rollback. Plain reads and idempotency replays do not append mutation events.

Kafka brokers use `spring.kafka.bootstrap-servers` (`AUDIT_KAFKA_BOOTSTRAP_SERVERS`). Standard `spring.kafka` TLS/SASL configuration applies. `obs.audit.relay-enabled=false` pauses publishing while durable audit writes remain active. `scripts/verify.sh` installs the sibling audit API contract before verification. Build the container from the banking directory: `docker build -f obs-payment-service/Dockerfile .`.

Audit implementation and operating controls: [docs/AUDIT.md](docs/AUDIT.md).
