# Payment API

Усі маршрути потребують `Authorization: Bearer <corporate-context-token>`. clientId, userId і profileId отримуються з Auth. Дати — ISO `YYYY-MM-DD`, часові позначки — UTC, amountMinor — ціле число у мінімальних одиницях валюти. Допускаються ISO alpha-3 та numeric-3 валютні коди; для Account-service numeric код перетворюється на alpha-3 без зміни суми. Для JPY amountMinor — єни, для UAH — копійки.

| Метод і маршрут | Запит / результат |
| --- | --- |
| POST /api/v1/payments | `{data: ...}` → 201 PaymentSnapshot |
| POST /api/v1/payments/uah | Повна гривнева форма → 201 PaymentSnapshot у DRAFT |
| GET /api/v1/payments?state=DRAFT&page=0&size=50 | PaymentPage; state необов'язковий, size 1..100 |
| GET /api/v1/payments/{id} | PaymentSnapshot лише поточної компанії |
| PUT /api/v1/payments/{id} | `{expectedRevision: 1, data: ...}`; повна заміна чернетки |
| POST /api/v1/payments/{id}/validate | `{expectedRevision: 1}` → `{valid, issues, accountRevision, policyRevision}` |
| POST /api/v1/payments/{id}/ready | `{expectedRevision: 1}` → READY |
| POST /api/v1/payments/{id}/submit | `{expectedRevision: ...}`; потрібний AUTHORIZED → QUEUED |
| POST /api/v1/payments/{id}/retry | `{expectedRevision: ...}`; лише вичерпані неоднозначні відправки → QUEUED |
| POST /api/v1/payments/{id}/cancel | `{expectedRevision: ...}`; DRAFT/READY/AUTHORIZED → CANCELLED |
| GET /api/v1/payments/{id}/history?page=0&size=50 | Історія, нові події першими |
| GET /api/v1/payments/{paymentId}/swift-tracking | Шлях SWIFT-платежу через банки: UETR, кроки, комісії |
| GET /api/v1/payments/accounts/{accountId}/operations | Останні проведені банком операції; direction/from/to/page/size |
| GET /api/v1/payments/accounts/{accountId}/operations/summary | Кількість і суми всіх операцій за direction/from/to |

Для create/replace/ready/submit/retry/cancel потрібен `Idempotency-Key` із 1..128 ASCII літер/цифр або `._:-`. expectedRevision обов'язкова додатна поточна ревізія. Повтор із тим самим ключем повертає початкову відповідь; ключ не можна використовувати для іншого запиту чи операції. Пагінація списку має hasNext; вона не є незмінним знімком під час конкурентних записів.

## Створення платежу у гривні

`POST /api/v1/payments/uah` приймає форму без оболонки `data`. Потрібні Bearer token і `Idempotency-Key`. Створюється повна перевірена чернетка: підписання й відправка виконуються через наявний платіжний цикл.

```json
{
  "category": "COUNTERPARTY",
  "sourceAccountId": "01991df1-1000-7000-8000-000000000005",
  "documentDate": "2026-10-11",
  "documentNumber": "PAY-2026-001",
  "valueDate": "2026-10-11",
  "transferPriority": "STANDARD",
  "currency": "UAH",
  "currencyCode": "980",
  "amount": 1000.00,
  "beneficiary": {
    "account": "UA713223130000026000999010090",
    "name": "ТОВ Одержувач",
    "taxId": "12345678",
    "bankName": "Банк одержувача",
    "type": "U",
    "country": "UA"
  },
  "purpose": "Оплата послуг згідно з договором",
  "vatIncluded": true,
  "vatRatePercent": 20,
  "taxes": []
}
```

`amount` — сума у гривнях із точністю до копійки; зберігається як `amountMinor` у копійках (1000.00 → 100000). Дробові копійки, недодатна сума й переповнення `int64` відхиляються. `valueDate` можна пропустити: тоді застосовується `documentDate`. `transferPriority` задає порядок переказу: `STANDARD` або `URGENT`; виконання термінового платежу залежить від банківського конектора. `currency` має бути `UAH`, `currencyCode` — `980`.

| category | Реквізити |
| --- | --- |
| COUNTERPARTY | Платіж контрагенту; beneficiary обов'язковий, taxes порожній |
| BUDGET | Платіж до бюджету; beneficiary і щонайменше один запис taxes з additionalInfo до 140 символів; code — три цифри, можна пропустити для неподаткового бюджетного платежу |
| OWN_ACCOUNTS | Між власними рахунками; потрібний destinationAccountId іншого власного активного UAH рахунку, taxes порожній; beneficiary можна пропустити, IBAN і найменування визначаються з account-service |

Для зовнішнього одержувача крім IBAN і найменування потрібні `taxId` (8–10 цифр), `type` (`U` — юридична, `F` — фізична особа) та `bankName`. Код банку `bankCode` визначається з IBAN, якщо не заданий; заданий код має збігатися з IBAN. Валідатор перевіряє `UA` + 27 ASCII цифр, допустимі контрольні цифри і mod97. У формі допускаються звичайні пробіли між групами й нижній регістр `ua`; перед збереженням IBAN нормалізується. Unicode-підміни, табуляції, переноси й неправильна контрольна сума відхиляються.

`vatIncluded` обов'язковий. Для `true` потрібний `vatRatePercent` у межах 0..100; ставка не підставляється автоматично. Сума включеного ПДВ обчислюється як `amountMinor × rate / (100 + rate)` з округленням half-up до копійки. Для 1000 грн і 20% результат — 16667 копійок. Для `false` ставка відсутня або 0, сума ПДВ — 0. Призначення платежу зберігається окремо від структурованих даних ПДВ.

Відповідь містить стандартний `PaymentSnapshot`: `data.domestic = {category, transferPriority, currencyCode, vatIncluded, vatRatePercent, vatAmountMinor}`. Ці поля входять до content hash і передаються конектору. Відсутність `domestic` у старих платежах зберігає старі хеші. Загальні create/replace підтримують цей блок; ready/submit перевіряють його узгодженість із типом, валютою та реквізитами рахунків.

## Операції по рахунку

`GET /api/v1/payments/accounts/{accountId}/operations?direction=ALL&from=2026-10-01&to=2026-10-11&page=0&size=50` повертає `{accountId, currency, operations, page, size, hasNext}`. `direction`: `ALL` (типово), `INCOMING` або `OUTGOING`. Нові операції першими за `occurredAt`, потім UUID. `page`: 0..10000, `size`: 1..100. `from` і `to` необов'язкові, включають обидві календарні дати в `Europe/Kyiv`; from > to дає 400. Без періоду доступна вся завантажена історія.

Операція містить `id`, `clientId`, `accountId`, `bankOperationId`, `direction`, додатну `amountMinor`, `currency`, `occurredAt`, optional `counterpartyIban`, `counterpartyName`, `counterpartyTaxId`, `purpose`, `documentNumber`, `paymentId`, `bookingDate`, `valueDate`, а також `recordedAt`. Сума додатна в обох напрямках; напрямок визначає списання/зарахування.

`GET /api/v1/payments/accounts/{accountId}/operations/summary?direction=ALL&from=2026-10-01&to=2026-10-11` повертає, наприклад:

```json
{
  "accountId": "01991df1-1000-7000-8000-000000000005",
  "currency": "UAH",
  "direction": "ALL",
  "incomingCount": 2,
  "outgoingCount": 1,
  "totalCount": 3,
  "incomingMinor": "150000",
  "outgoingMinor": "40000",
  "totalMinor": "190000",
  "netMinor": "110000"
}
```

Підсумки охоплюють весь фільтр незалежно від пагінації: `totalMinor = incomingMinor + outgoingMinor`, `netMinor = incomingMinor - outgoingMinor`. Обчислення сум не переповнює int64; суми в REST і gRPC повертаються десятковими рядками, щоб браузерні клієнти зберігали точність. Це обороти за період; поточний баланс надає account-service. Перегляд потребує `PAYMENTS_READ` і поточного права читання конкретного власного рахунку через account-service, у тому числі для закритих рахунків. Рахунок/валюта іншої компанії не потрапляють у результат.

Джерело — проведені банком операції, які конектор завантажує через `PaymentAccountOperationsService/RecordAccountOperation`. Створення, підписання й статус EXECUTED платіжної інструкції самі не створюють рухів. Це дозволяє показувати зовнішні надходження та уникати подвійного рахування списань. До підключення банківського імпорту список порожній.

Нова операція відхиляється як `INVALID_ACCOUNT_OPERATION`, якщо її не прийме сервіс виписок: `bankOperationId` без пробілів, `counterpartyIban` — `[A-Z0-9]{1,34}`, `counterpartyTaxId` — `[A-Za-z0-9]{1,20}`, `documentNumber` до 64 символів, дати від 2000 року, `occurredAt` не більш ніж на 5 хвилин попереду поточного часу. Повтор уже збереженої операції ці правила не перевіряє.

## Власні рахунки й залишки

Account-service вже має `GET /api/v1/accounts/carousel?active=true&currency=UAH`: `{accounts, nextPageToken}` із `id`, `iban`, `name`, `currency`, `balanceMinor` та optional сумами овердрафту. Повні реквізити — `GET /api/v1/accounts/{accountId}`. Використовується той самий Bearer corporate context token. Для вибору рахунків продовжуйте пагінацію, поки nextPageToken не порожній; навіть порожня сторінка може мати наступний токен.

## Приклад гривневого платежу

```json
{
  "data": {
    "type": "DOMESTIC",
    "sourceAccountId": "01991df1-1000-7000-8000-000000000005",
    "documentNumber": "PAY-2026-001",
    "documentDate": "2026-10-08",
    "valueDate": "2026-10-08",
    "amountMinor": 12345,
    "currency": "UAH",
    "purpose": "Оплата послуг згідно з договором",
    "beneficiary": {
      "account": "UA713223130000026000999010090",
      "name": "ТОВ Одержувач",
      "taxId": "12345678",
      "bankCode": "322313",
      "bankName": "Банк одержувача",
      "type": "U",
      "country": "UA"
    },
    "taxes": []
  }
}
```

Чернетка може містити лише type. Для ready обов'язкові sourceAccountId, documentNumber (до 35 символів), documentDate, valueDate >= documentDate, amountMinor >0, currency і purpose (до 420 символів). Числовий код валюти приймається, але зберігається й підписується літерний (`980` → `UAH`). Для DOMESTIC/INSTANT валюта UAH, для DOMESTIC_FX/SWIFT — інша. INTERNAL потребує destinationAccountId іншого активного власного рахунку в тій же валюті. Поля destinationAccountId та swift дозволені тільки відповідним типам.

DOMESTIC/INSTANT/DOMESTIC_FX потребують beneficiary account/name/taxId/bankCode/bankName/type. UA IBAN перевіряється за checksum; MFO має збігатися з IBAN. Податковий блок доступний гривневим платежам: code із трьох цифр, additionalInfo, amountMinor, notification, taxType, account, budgetCode. actualPayer і actualBeneficiary використовують модель Party: name, taxId, type, country, identificationScheme та структуровану адресу country/region/city/street/building/room/postalCode. Країни — ISO alpha-2; legacy числові країни перетворює конектор.

SWIFT потребує beneficiary account/name/country/address bankName і swift beneficiaryBic/beneficiaryBankAddress/chargeBearer/operationCode. chargeBearer — `CRED`, `SHAR` або `DEBT`; feeAccountId потрібен SHAR/DEBT, для CRED не задається. Кореспондентів не більше двох; кожен містить bic, bankName, country та додаткові account/address/clearingSystemCode/clearingBankId. operationCode — чотиризначний код статті платіжного балансу НБУ (довідник `kl_r040`). Платіжні суми всіх типів залишаються currency minor units без проміжного floating-point.

Для ready SWIFT-платежу призначення, назви, адреси й місто мають містити лише друковані латинські символи (`LATIN_CHARACTERS_REQUIRED`). Рахунок, що починається з країни BIC банку отримувача й двох цифр, вважається IBAN і перевіряється за checksum (`INVALID_IBAN_CHECKSUM`). `structuredAddress.country` має збігатися з `beneficiary.country`. Місто й країну варто передавати окремими полями `structuredAddress`: SWIFT відмовляється від неструктурованих адрес. `regulatory.foreignTrade` містить номер і дату контракту та інвойсу, номери до 100 символів.

## Відстеження SWIFT

`GET /api/v1/payments/{paymentId}/swift-tracking` повертає `{paymentId, uetr, status, events}` і потребує `PAYMENTS_READ`. `uetr` з'являється під час першої відправки в банк. `events` — до 200 кроків, новіші першими за часом банку: `status`, `reasonCode`, `agentBic`, `nextAgentBic`, `amountMinor`/`currency`, `feeMinor`/`feeCurrency`, `reportedAt`. `status` — стан останнього кроку: `SENT`, `ACSP` (виконується), `PDNG` (очікує), `ACCC` (зараховано), `RJCT`, `RETN` (повертається). Для інших типів платежів відповідь 404 `SWIFT_TRACKING_NOT_FOUND`.

Відстеження не змінює стан платежу: його завершує лише `UpdateBankStatus`. Після коду `G001` платіж іде через банк без відстеження, тож нових кроків може не бути навіть після зарахування.

## gRPC

[Контракт PaymentService](../src/main/proto/obs/payment/v1/payment.proto) має відповідні CreatePayment/ReplacePayment/ReadPayment/ListPayments/ValidatePayment/MarkReady/SubmitPayment/RetryPayment/CancelPayment/ListHistory. Для чернеток optional-поля зберігають відсутність; explicit zero для amount_minor — не відсутнє поле, а невалідна сума.

`CreateUahPayment(CreatePaymentRequest)` потребує повного `data` з блоком `domestic`; сума в gRPC — `amount_minor` у копійках. На відміну від REST-форми `type` задається явно: DOMESTIC для COUNTERPARTY/BUDGET, INTERNAL для OWN_ACCOUNTS. Дати, IBAN, ПДВ та рахунки обробляються так само.

Приклад полів форми та бюджетного блоку звірено з [інструкцією Sense Business Online](https://help.sensebank.com.ua/uk_UA/360005199080-SENSE-BUSINESS-ONLINE/8488394067474) та [прикладом платежу контрагенту](https://help.sensebank.com.ua/uk_UA/360005199080-SENSE-BUSINESS-ONLINE/360019053780). Формат українського IBAN описано в [довідці НБУ](https://bank.gov.ua/admin_uploads/article/Q%26A_IBAN.pdf).

[Контракт операцій](../src/main/proto/obs/payment/v1/account_operations.proto): `ListAccountOperations` і `SummarizeAccountOperations` потребують делегованого workload і corporate_context_token. `RecordAccountOperation` доступний лише `PAYMENT_BANK_UPDATERS`, не корпоративним користувачам. Ідентичність операції — client_id + account_id + bank_operation_id; точний повтор повертає початковий запис, змінений запит дає ABORTED. У gRPC підсумки — десяткові рядки без втрати точності. Для перевірки рахунків під час банківського імпорту workload Payment має бути у `ACCOUNT_READERS`, для людських переглядів — у `ACCOUNT_DELEGATED_CALLERS`.

Окремий authorizer workload викликає AuthorizePayment з client_id, payment_id, expected_revision поточного READY, content_hash, authorization_reference та idempotency_key. Результат AUTHORIZED має нову lifecycle revision, а content hash лишається тим самим. Звичайний делегований workload цей RPC викликати не може.

Окремий bank updater викликає UpdateBankStatus з client_id/payment_id/bank_payment_id/state/event_id і `content_hash`. Стан `OUTCOME_UNKNOWN` означає, що відповідь банку втрачено і гроші могли піти: **не створюйте такий платіж повторно**, сервіс уточнює результат сам. Подія з `content_hash` приймається й тоді, коли прийняття платежу банком ще не збережено. Дозволені EXECUTED/REJECTED із IN_BANK; інший банківський ідентифікатор, регрес стану та повтор event_id з іншими даними відхиляються. Callback, що надійшов до фіксації IN_BANK, потрібно повторити після завершення submit-конектора.

## Помилки

REST повертає `{code}` або для невалідних реквізитів `{code, issues:[{field,code}]}`. 400 — формат, 401 — автентифікація, 403 — доступ, 404 — платіж відсутній у поточній компанії, 409 — ревізія/стан/ідемпотентність, 422 — реквізити/рахунок, 503 — залежність або БД. Внутрішні винятки й сирі банківські повідомлення не повертаються. Validate повертає 200 valid=false для бізнес-перевірок; недоступність перевірки дає 503.

gRPC використовує INVALID_ARGUMENT, UNAUTHENTICATED, PERMISSION_DENIED, NOT_FOUND, ABORTED, FAILED_PRECONDITION та UNAVAILABLE; неочікувана помилка дає INTERNAL без деталей.


Для bank-posted імпорту та payroll machine-read Account потребує окремої reader mTLS identity. Конфігурація Payment `PAYMENT_ACCOUNT_READER_TLS_CERTIFICATE`, `PAYMENT_ACCOUNT_READER_TLS_PRIVATE_KEY`, `PAYMENT_ACCOUNT_READER_TLS_CA` задається разом; Account allowlists повинні дозволяти цій identity `ReadAccount`, а основній dependency identity — delegated RPC. Account забороняє поєднувати delegated і привілейовані системні grants для одного workload.

## Довідник отримувачів

| Метод і маршрут | Запит / результат |
| --- | --- |
| GET /api/v1/payments/beneficiaries?query=&type=DOMESTIC&page=0&size=50 | Пошук за назвою, позначкою, рахунком, податковим кодом, BIC; недавно використані першими |
| GET /api/v1/payments/beneficiaries/{id} | Отримувач |
| GET /api/v1/payments/beneficiaries/{id}/history?page=0&size=50 | Зміни, нові першими, з реквізитами на той момент |
| POST /api/v1/payments/beneficiaries | `{label, details}` → 201 |
| PUT /api/v1/payments/beneficiaries/{id} | `{expectedRevision, label, details}`; повна заміна |
| DELETE /api/v1/payments/beneficiaries/{id}?expectedRevision=1 | 204; історія зберігається |

```json
{
  "label": "Оренда офісу",
  "details": {
    "type": "DOMESTIC",
    "beneficiary": {"account": "UA713223130000026000999010090", "name": "ТОВ Партнер", "taxId": "12345678",
                    "bankCode": "322313", "bankName": "Банк", "country": "UA", "type": "U"}
  }
}
```

`type` — `DOMESTIC` або `SWIFT`. Для SWIFT додайте `details.swift` з `beneficiaryBic`, `beneficiaryBankAddress` і `correspondents`. Імена полів ті самі, що в `PaymentData`, тож `beneficiary` копіюється в платіж без змін. Пробіли в рахунку прибираються.

`Idempotency-Key` не потрібен: повторне створення дає 409 `BENEFICIARY_ALREADY_EXISTS`. Інші помилки: 422 зі списком полів, 409 `REVISION_CONFLICT`, 404 `BENEFICIARY_NOT_FOUND`. `warnings` заповнюється лише у відповіді на створення й заміну.

## Пакети та імпорт CSV

| Метод і маршрут | Запит / результат |
| --- | --- |
| POST /api/v1/payments/batches/import?type=DOMESTIC&name=Грудень&dryRun=false | Тіло — файл, `Content-Type: text/csv`; `Idempotency-Key` обов'язковий, крім `dryRun=true` |
| POST /api/v1/payments/batches | `{name, paymentIds}`: до 500 власних платежів у DRAFT або READY → 201 |
| GET /api/v1/payments/batches?page=0&size=50 | Пакети, нові першими |
| GET /api/v1/payments/batches/{id} | Кількість і сума за станами та валютами |
| GET /api/v1/payments/batches/{id}/payments?page=0&size=50 | Платежі в порядку пакета |
| POST /api/v1/payments/batches/{id}/ready, /submit, /cancel?afterPosition=0 | Порція до 50 платежів |

### Файл

UTF-8 або Windows-1251; роздільник `;`, `,` або табуляція; до 500 рядків і 2 МБ. Перший рядок — назви колонок, регістр не важливий. Невідома колонка зупиняє імпорт, щоб описка не загубила реквізити.

| Тип | Обов'язкові колонки |
| --- | --- |
| `DOMESTIC` | `documentNo`, `documentDate`, `payerIban`, `amount`, `purpose`, `payeeAccount` |
| `INTERNAL` | `documentNo`, `documentDate`, `payerIban`, `payeeIban`, `amount`, `purpose` |
| `SWIFT` | `documentNo`, `documentDate`, `payerIban`, `amount`, `currency`, `purpose`, `payeeAccount`, `chargeBearer` |

Інші колонки: `valueDate`, `currency`, `payeeName`, `payeeIdCode`, `payeeType`, `payeeBankId`, `payeeBankName`, `payeeCountry`, `payeeAddress`, `vatRate`; для SWIFT також `payeeBankBic`, `payeeBankAddress`, `payerFeeAccount`, `operationCode`. `comment` ігнорується. Назва й код отримувача потрібні платежу: візьміть їх із файлу або збережіть отримувача в довіднику.

- Дата — `2026-12-26` або `26.12.2026`. Без `currency` береться UAH.
- Сума — `1234,56`, `1 234.56`, `1,234.56`. Неоднозначна `1,234` відхиляється.
- `vatRate`: `20` — ПДВ у складі суми, `0` — без ПДВ. Без колонки ознака ПДВ не заповнюється.
- `chargeBearer`: `OUR`, `SHA`, `BEN`.
- Бюджетні платежі з податковими полями файл не підтримує.

```csv
documentNo;documentDate;payerIban;amount;purpose;payeeAccount;payeeName;payeeIdCode;payeeBankName;vatRate
101;26.12.2026;UA023223130000000000000000029;1500,00;Оплата послуг за рахунком 7;UA713223130000026000999010090;ТОВ Партнер;12345678;Банк;20
```

У відповіді кожен рядок має `line`, `status` (`VALID`, `IMPORTED`, `INVALID`, `DUPLICATE`), `paymentId`, `issues` і `warnings`. Якщо жоден рядок не підійшов, `batchId` порожній.

### Команди пакета

Кожен елемент відповіді має `outcome`: `DONE`, `FAILED` (з `code` та `issues`) або `SKIPPED`, якщо платіж в іншому стані. `state` після `submit` може бути `QUEUED`, `UNDER_REVIEW` або `REJECTED`. `interruptedBy` означає, що залежний сервіс не відповів: повторіть пізніше з тим самим `nextAfterPosition`. Повтор уже виконаної порції безпечний.

Порядок роботи: імпорт → `ready` → підписання порціями до 50 через `/api/v1/esign/batch` → `submit`.

## Масові виплати ФОП

| Метод і маршрут `/api/v1/payments` | Запит / результат |
| --- | --- |
| GET /contractors?query=&page=0&size=50, GET /contractors/{id} | `PAYMENTS_READ` |
| POST /contractors | `{details}` → 201; `PAYMENTS_CREATE` |
| PUT /contractors/{id} | `{expectedRevision, details}` |
| DELETE /contractors/{id}?expectedRevision=1 | 204 |
| POST /contractors/import?dryRun=false | Файл `text/csv`; наявні договори не змінює (`DUPLICATE`) |
| POST /payouts?dryRun=false | Реєстр; `Idempotency-Key` обов'язковий, крім `dryRun=true` |
| POST /payouts/import?name=&sourceAccountId=&documentDate=2026-12-26&numberPrefix=DEC&dryRun=false | Файл актів |
| GET /payouts/{id} | Пакет із сумами за станами та `newRecipients` |
| GET /payouts/{id}/lines?state=REJECTED&page=0&size=50 | Виплати: ФОП, акт, стан, причина, `reissuable`, `replacedBy` |
| POST /payouts/{id}/reissue | `{name, sourceAccountId, documentDate, numberPrefix, paymentIds}`; `Idempotency-Key` |

`{id}` виплати — це `batchId`: `ready`, `submit`, `cancel` викликайте через `/batches/{batchId}`.

```json
{
  "name": "ФОП, грудень", "sourceAccountId": "01991df1-1000-7000-8000-000000000005", "documentDate": "2026-12-26", "numberPrefix": "DEC",
  "items": [{"contractorId": "<uuid>", "amountMinor": 4500000, "actNumber": "12", "actDate": "2026-12-25"}]
}
```

- `details`: `name`, `taxId` (10 цифр, перевіряється контрольна), `iban`, `bankName`, `contractNumber`, `contractDate`, `service`; необов'язкові `defaultAmountMinor` і `vatRatePercent`. Без ставки — без ПДВ.
- Без `amountMinor` береться сума з договору. Без `purpose` призначення складається з послуги, договору й акта.
- Номери документів — `DEC-1`, `DEC-2` і далі. До 500 виплат в одному реєстрі.
- Помилки рядків: `CONTRACTOR_NOT_FOUND`, `ACT_ALREADY_PAID`, `ALREADY_REISSUED`, `BEFORE_CONTRACT`, `DOCUMENT_NUMBER_ALREADY_USED`, а також помилки самого платежу. Якщо вони є, `batchId` порожній і нічого не створено; після виправлення можна повторити з тим самим ключем.

Колонки файлу ФОП: `name`, `taxId`, `iban`, `bankName`, `contractNumber`, `contractDate`, `service`; необов'язкові `amount`, `vatRate`. Колонки файлу актів: `taxId`, `actNumber`, `actDate`; необов'язкові `contractNumber` (потрібен, коли в ФОП кілька договорів), `amount`, `purpose`, `name` (не використовується). Формат такий самий, як для [імпорту платежів](#файл).

```csv
taxId;contractNumber;actNumber;actDate;amount
1234567899;Д-7;12;25.12.2026;45000,00
```

## Регулярні платежі

| Метод і маршрут `/api/v1/payments/standing-orders` | Запит / право |
| --- | --- |
| POST / | `{name, data}`, `Idempotency-Key`; `PAYMENTS_CREATE` |
| PUT /{id} | `{expectedRevision, name, data}`, лише DRAFT |
| GET /, GET /{id} | `PAYMENTS_READ` |
| GET /{id}/payments?page=0&size=50 | Створені платежі, нові першими |
| POST /{id}/ready | `{expectedRevision}`; фіксує вміст для підпису |
| POST /{id}/activate | `{expectedRevision}`; запуск або відновлення; `PAYMENTS_SEND` |
| POST /{id}/pause, /{id}/cancel | `{expectedRevision}`; `PAYMENTS_CANCEL` |

```json
{
  "name": "Оренда офісу",
  "data": {
    "payment": {
      "type": "DOMESTIC", "sourceAccountId": "01991df1-1000-7000-8000-000000000005", "documentNumber": "RENT",
      "amountMinor": 1500000, "currency": "UAH", "purpose": "Оренда за {period} згідно з договором 7",
      "beneficiary": {"account": "UA713223130000026000999010090", "name": "ТОВ Орендодавець", "taxId": "12345678",
                      "bankCode": "322313", "bankName": "Банк", "country": "UA", "type": "U"}
    },
    "schedule": {"cadence": "MONTHLY", "interval": 1, "startDate": "2027-01-31", "endDate": "2027-12-31", "nonWorkingDay": "NEXT"}
  }
}
```

- `payment` — поля звичайного платежу без `documentDate` і `valueDate`; `type` — `DOMESTIC` або `INTERNAL`.
- `cadence` — `WEEKLY` або `MONTHLY`, `interval` — 1–12. Платіж 31 числа в короткому місяці припадає на останній день.
- `nonWorkingDay`: `NEXT`, `PREVIOUS` або `SAME`.

Порядок: створити → `ready` → `POST /api/v1/esign/standing-orders/{id}/requests` → підписи → `POST /api/v1/esign/requests/{requestId}/authorize-payment` → `activate`.

Повтор команди зі старою ревізією дає 409 `REVISION_CONFLICT`: перечитайте розпорядження. Ревізія змінюється і після кожного створеного платежу.
