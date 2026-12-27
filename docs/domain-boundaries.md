# Межі перенесення

Модель враховує перевірку реквізитів, прав і стану документа, побудову банківського запиту та обробку подій відправлення.

| Дані та поведінка legacy | Нова реалізація |
| --- | --- |
| PaymentForm і спадкоємці domestic/internal/instant/FX/SWIFT | Клас PaymentEntity із типізованим immutable PaymentData; власна схема payment |
| companyId/userId/companyUserId у request/AOP | Перевірений PaymentActor із Auth; жодних client/user overrides у REST |
| Реквізити власного рахунку та extCompanyId | Посилання sourceAccountId/destinationAccountId/feeAccountId на Account; банківський client/account mapping належить конектору |
| DRAFT/publish/state-machine/sign events | DRAFT/READY/AUTHORIZED/QUEUED/SENDING/IN_BANK та остаточні стани; explicit expectedRevision |
| Групи й криптографічні підписи, signPayload, OTP/MFA | Окремий майбутній сервіс; authorize прив'язаний до компанії, платежу, ревізії та хешу |
| SendDocumentScheduler | Транзакційний outbox із конкурентним claim, lease, backoff і відновленням |
| documentNo, amount, purpose, documentDate/valueDate | documentNumber, amountMinor, purpose, ISO LocalDate; технічний час Instant UTC |
| currencyId numeric / currencyCode alpha | ISO numeric або alpha; Account перевіряється з alpha кодом, без зміни minor-unit суми |
| srcInfo | Канонічне посилання на власний рахунок; клієнт не задає довільне ім'я чи taxId платника |
| dstInfo | Party beneficiary; для own-account payment — destinationAccountId |
| taxInfoDto | TaxInfo з кодом, додатковими даними, сумою, notification, типом, IBAN і budgetCode |
| factInfoSrc / factInfoDst | Party actualPayer / actualBeneficiary із ідентифікацією та PartyAddress |
| SWIFT операція, комісії, beneficiary bank, correspondents | SwiftDetails, Party та не більше двох Correspondent; конектор переводить у банківський формат |
| DocumentHistory | PaymentHistoryEntity, caller workload/user і revision; подія атомарна зі зміною |
| PaymentEventHandler | Дозволений bank updater RPC, scoped bank ID, незмінні ідемпотентні event IDs |
| apiMethod PAYMENT і applicationSignature | Зовнішній BankConnector контракт; прямий legacy HTTP adapter не перенесений |
| Обмін валют, депозити, кредити | Інші предметні сервіси |
| Шаблони, словники одержувачів, PDF, файловий імпорт/export і batch UI | Не входять у поточну реалізацію платіжного ядра та API |

Нульові й відсутні значення відрізняються. Структурно некоректне поле не зберігається навіть у draft, але відсутні поля дозволені. Старі недоліки (перевірка лише null, порівняння дат як рядків, читання документу без company scope) не перенесені. Повна заміна draft не має прихованої PATCH-семантики.

Тут не відтворюється весь legacy-сервіс із його продуктами. Не виконано історичного backfill із старої БД, підключення до живих Auth/Access/Account/банку, конфігурації production-сертифікатів чи deployment. Новий контракт має ISO дати й країни та account IDs; споживачі повинні мігрувати запити, а банк-конектор — перевести модель у свій конкретний protocol.
