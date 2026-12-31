# Bank connector

`obs-payment-service` submits immutable authorized instructions through the real gRPC `obs.bank.v1.PaymentBankConnector/SubmitPaymentBank` client. The connector contract is [payment_connector.proto](../src/main/proto/obs/bank/v1/payment_connector.proto). A bank connector must implement this contract. This adapter does not directly implement the bank's HTTP/authentication protocol. No actual connector endpoint or bank credentials are configured in this repository, so real bank acceptance remains an integration deployment requirement.

Configure the connector and the separate eSign evidence-reader mTLS together:

```yaml
payment:
  bank:
    address: bank-connector.internal:9090
    certificate: /run/secrets/payment-client.crt
    private-key: /run/secrets/payment-client.key
    ca: /run/secrets/bank-connector-ca.crt
    deadline-ms: 1500
  esign:
    address: esign.internal:9090
    certificate: /run/secrets/payment-evidence-reader.crt
    private-key: /run/secrets/payment-evidence-reader.key
    ca: /run/secrets/esign-ca.crt
    deadline-ms: 1500
    max-response-bytes: 16777216
```

There is no plaintext client mode or successful local fallback. Missing configuration returns retryable `BANK_CONNECTOR_UNAVAILABLE`; partial configuration or invalid TLS files fail application startup. The deadline is bounded to 100–60000 milliseconds. The TLS certificate hostname is verified against the connector address. The connector must authorize the caller's workload identity in addition to checking the trusted certificate chain.

The eSign client has its own trusted hostname, workload identity, deadline and bounded response size. Register this identity in eSign `ESIGN_EVIDENCE_READERS`; it must not use eSign's delegated/document-owner identities. Configure `PAYMENT_ESIGN_ADDRESS`, `PAYMENT_ESIGN_TLS_CERTIFICATE`, `PAYMENT_ESIGN_TLS_PRIVATE_KEY`, `PAYMENT_ESIGN_TLS_CA`, and optionally `PAYMENT_ESIGN_DEADLINE_MS` / `PAYMENT_ESIGN_MAX_RESPONSE_BYTES`. Missing evidence configuration is retryable `SIGNING_EVIDENCE_UNAVAILABLE`; partial or invalid TLS configuration fails startup. Response limits are 1 KiB–128 MiB, default 16 MiB.

Keep `payment.dispatch.lease-duration` comfortably above both `payment.esign.deadline-ms` and `payment.bank.deadline-ms` combined with local execution overhead. A lease that expires before the connector call completes discards that stale completion and requires reconciliation by another attempt; permanent connector deduplication remains mandatory in either case.

The request contains `payment_id`, `client_id`, current lifecycle `revision`, `content_hash`, `authorization_reference`, creation time and typed payment data, plus **`signed_body` containing the exact immutable JSON envelope bytes**, `signing_hash` and the verified signer records. Each signer record carries user/key IDs, public DER Base64, detached CMS Base64 and verification time. Private keys, passwords and user access tokens are never sent to the connector.

Payment resolves `esign:<requestId>` through `obs.esign.v1.EsignService/ReadAuthorization` before calling the bank connector. It binds the response request/client/payment IDs, resource type, content hash and signing revision; checks SHA-256 of `signed_content` against `signing_hash`; strictly reads the envelope identity; decodes `payloadBase64`; and compares its protobuf JSON projection with the outgoing `PaymentData`, including field presence. Missing, mismatched, malformed, attached-to-another-resource or uncommitted evidence never reaches the bank. Signed bytes are forwarded unchanged: whitespace, property order, escaping, Unicode payload bytes and line endings are preserved.

Accepted evidence states are `AUTHORIZED` and committed `AUTHORIZING`. The latter covers the narrow race where Payment has accepted the immutable authorization but eSign has not yet recorded its network acknowledgement. The signed revision must be positive and no greater than the outbound lifecycle revision, and must exactly match the revision inside the signed envelope. Queue/send/recovery transitions advance the lifecycle revision without changing signed instruction data.

**Payments signed by a signature matrix.** Each entry of `signatures` (and `test_approvals`) then has `group_id` and its own `signed_body`. Verify that CMS against its own `signed_body`, not against the request's one. The body has schema `obs-esign-envelope-v2`: every field of the base envelope unchanged plus `matrixPayloadBase64`, which names the company, session, matrix revision, payment, group and signer. Payment checks all of this before sending. The same user can appear once per group; there are at most 50 signatures.

**Scheduled payments.** When `standing_order` is set, the company signed a recurring order once and this payment is one of its schedule. `signed_body`, `signing_hash` and all signatures then cover the order: the envelope has `resourceType` `STANDING_ORDER`, and its payload is `StandingOrderData`. Payment sends it only if `data` equals what the signed order gives for `number`: same accounts, recipient and amount; only the dates, the number suffix and `{period}` differ. The bank must agree to execute payments on such an order. Deduplicate by `payment_id` as usual.

For a bank HTTP endpoint that consumes this signed JSON, send `signed_body` directly as the UTF-8 request body with `Content-Type: application/json`; do not parse/stringify it or replace it with `data`. Carry its signatures using the bank's agreed detached-signature field/header contract. The typed `data` is provided for routing, validation and account resolution. If the bank requires another signing schema, the authoritative request must be created for that schema before signing; signatures cannot be attached to a newly reconstructed bank payload. This repository defines the connector contract and does not invent the bank URL, authentication method or signature-header names.

The connector must permanently deduplicate by `payment_id`. Persist the exact instruction identity before submission, reject reuse of an ID with changed content, and return the same bank identifier for duplicates. Resolve ambiguous timeouts against that permanent identifier before sending again. Expiring cache entries, transport request IDs and per-attempt IDs are insufficient deduplication keys. Payment dispatch can retry after a timeout, process restart or worker lease recovery.

## Reconciliation

Before each actual `SubmitPaymentBank` the dispatcher commits a reconciliation marker and rotates its lease token. Recovery after a lost reply, crash in that window, retryable result or manual `RetryPayment` starts with the read-only `LookupPaymentBank` RPC. It must never initiate a payment. Echo the exact `payment_id`, `client_id` and `content_hash` from the request. Keep the permanent submission key across lifecycle revisions and restarts.

| Lookup status | Connector guarantee and action in OBS |
| --- | --- |
| `ACCEPTED` | Return the original valid bank ID and any assigned SWIFT UETR. OBS records acceptance without sending a second instruction. |
| `NOT_ACCEPTED` | The bank guarantees that no prior attempt was accepted or can still be accepted, including delayed requests. Only this status permits a new submission with the same key after fresh controls. |
| `REJECTED` | Definitive refusal. OBS stops sending. |
| `UNKNOWN` | Acceptance remains possible. OBS retries the lookup with backoff, then every `PAYMENT_DISPATCH_RECONCILE_DELAY` (15 minutes by default) for as long as it takes. |

Omit bank ID and UETR for every status except `ACCEPTED`. A missing record, an unimplemented RPC, any gRPC error, malformed response or identity mismatch remains unknown. Preserve reconciliation records after automatic retries are exhausted.

After `max-attempts` without an answer the payment becomes `OUTCOME_UNKNOWN`, not `FAILED`: the money may have moved. Lookups go on, and the history and audit record `DISPATCH_UNKNOWN`. Staff find such payments in Backoffice by this state and should ask the bank. A late `NOT_ACCEPTED` makes the payment `FAILED` with `DISPATCH_ATTEMPTS_EXHAUSTED`; it is never sent automatically so much later, only by `RetryPayment`. `RetryPayment` on `OUTCOME_UNKNOWN` repeats the lookup at once and sends again only after `NOT_ACCEPTED`. Use it on the existing instruction. Never copy an ambiguous transfer into a new payment.

## Instruction mapping

| Payment type | Legacy bank instruction | Legacy sender method |
| --- | --- | --- |
| `DOMESTIC` | `NP2FREE` / `NationalPayment` | `nationalSEP` |
| `INSTANT` | `NP2SMP` / `NationalPayment` | `nationalInstantSep` |
| `INTERNAL` | `OP2ABS` / `InternalPayment` | `internalBetweenOwnContrcats` |
| `DOMESTIC_FX` | `NP2FREE` / `NationalPayment` | `nationalSEP` with non-UAH currency |
| `SWIFT` | `FP2SWIFT` / `SWIFTPayment` | `swift` |

Amounts are currency minor units. A bank-specific mapping into `apiMethod: "PAYMENT"`, `reqParams.applicationInfo` and `applicationSignature` must agree with that bank's signing schema and preserve the exact signed body; translating typed data does not make a new JSON serialization covered by the original CMS. Legacy country, participant identification, tax and correspondent fields must be translated according to the configured bank's contract; the API model is the new service contract rather than a claim of byte-for-byte legacy compatibility.

An accepted response requires a nonblank bank identifier of at most 255 characters and `retryable: false`. The payment service records `IN_BANK`; later bank status events complete or reject the instruction. Rejected responses must have no bank ID. A definitive rejection additionally requires a nonblank diagnostic code of at most 64 characters without control characters, preventing an empty/default response from terminating an instruction. Set `retryable: false` only when the connector can guarantee the bank did not accept the instruction. Unknown outcomes remain retryable. Responses inconsistent with these rules are retryable `INVALID_BANK_CONNECTOR_RESPONSE`.

The service exposes its own generic codes: `BANK_ACCEPTED`, `BANK_REJECTED`, `BANK_CONNECTOR_RETRYABLE`, `BANK_CONNECTOR_UNAVAILABLE`, `INVALID_BANK_CONNECTOR_RESPONSE`, retryable `SIGNING_EVIDENCE_UNAVAILABLE`, and definitive `INVALID_SIGNING_EVIDENCE` / `TEST_SIGNING_DISABLED`. It does not expose or log the connector's diagnostic code or gRPC error text. gRPC `INVALID_ARGUMENT`, `FAILED_PRECONDITION` and `OUT_OF_RANGE` are definitive `BANK_REJECTED`; transport, deadline and authentication failures are retryable. The connector must use those definitive statuses only after establishing non-acceptance.

Deliver terminal bank outcomes through `obs.payment.v1.PaymentService/UpdateBankStatus` using the separately allowlisted bank-update workload, original client/payment IDs, persisted bank ID and a stable event ID. Keep a durable status-event outbox and retry delivery until acknowledged. **Always send `content_hash`** from the original `SubmitPaymentBankRequest`: with it the event is accepted even when the reply to the submission was lost, because it proves which instruction the bank took. Without it, a callback that arrives before acceptance has been persisted gets a state/bank-ID conflict; delivery must then be retried, rather than dropping the event. Replays with the same event ID and content are idempotent. Event IDs and accepted payment deduplication records must survive service restarts.

## SWIFT tracking

`SubmitPaymentBankRequest.uetr` is set for SWIFT payments only, is a UUIDv4, and stays the same in every retry. Put it unchanged into the SWIFT message. If the bank assigns its own identifier instead, return it in `SubmitPaymentBankResponse.uetr`; an invalid value makes the response retryable. The UETR is not part of the signed content.

Deliver every step reported by the bank or its tracker through `obs.payment.v1.PaymentSwiftTrackingService/RecordSwiftTracking` ([contract](../src/main/proto/obs/payment/v1/swift_tracking.proto)) with the same `PAYMENT_BANK_UPDATERS` workload. Use a stable `event_id`, the bank's own time and the BIC of the reporting bank. Steps may arrive late or out of order. An exact replay returns the stored step; different content under the same ID is `ABORTED`. `SWIFT_UETR_MISMATCH` can mean that the submission response is not yet persisted, so keep the step and retry it.

Tracking never completes or rejects a payment. Report the outcome separately through `UpdateBankStatus`, and a returned amount as an incoming account operation.

## Explicit test authorization

Test approvals require `PAYMENT_TEST_SIGNING_ENABLED=true` and an active `dev` or `test` profile, with neither `prod` nor `production` active. The default is disabled. These settings must be enabled separately from the eSign service's own test mode.

`esign-test:<requestId>` must resolve to `test_signing=true` evidence in committed `TEST_AUTHORIZING` or `TEST_AUTHORIZED` state, with `"signingMode":"TEST"` inside the exact JSON body. The connector receives `test_signing=true`, exact `signed_body`, and separate `test_approvals` with user/time, while `signatures` is empty. No fake certificate or CMS is generated. Mixed test/real records, references or body markers are rejected. Disabling test mode prevents a previously parked test instruction from being submitted as a real payment.

The connector must explicitly authorize this mode only in its isolated test environment and reject `test_signing=true` in production. It must never translate test approvals into real bank signatures. A TEST marker remains visible in the outbound contract and is part of permanent deduplication identity.

## UAH form fields and posted account operations

`PaymentData.domestic` carries the COUNTERPARTY/BUDGET/OWN_ACCOUNTS category, STANDARD/URGENT transfer priority, numeric currency code 980, explicit VAT inclusion/rate and calculated VAT amount in kopecks. These fields are signed along with the instruction. The connector must translate priority, VAT and structured budget details into the configured bank's format and reject unsupported capabilities before bank acceptance. Priority is an instruction to the connector; this service does not promise a bank execution deadline. For OWN_ACCOUNTS, resolve the destination account ID and verify the same authoritative IBAN rather than treating caller-provided account text as an alternative destination.

Import actual bank-posted credits and debits through `obs.payment.v1.PaymentAccountOperationsService/RecordAccountOperation`, specified in [account_operations.proto](../src/main/proto/obs/payment/v1/account_operations.proto). This method uses the same separately allowlisted `PAYMENT_BANK_UPDATERS` mTLS role as bank status delivery. There is no REST write endpoint. Send client/account UUIDs, a stable bank operation ID, INCOMING/OUTGOING direction, positive minor-unit amount, canonical alphabetic currency, posting timestamp, and optional counterparty/purpose/payment reference. The payment workload must also be allowed in account-service `ACCOUNT_READERS` for registry checks; delegated user reads require `ACCOUNT_DELEGATED_CALLERS`.

Keep a durable import outbox and backfill history from the bank statement source. Replaying the exact client + account + bank operation ID returns the original operation; different content under that identity is rejected. Timestamps are persisted with PostgreSQL microsecond resolution. For an own-account transfer, import the source debit and destination credit independently under their respective account IDs. External incoming funds need no local payment reference. `UpdateBankStatus(EXECUTED)` does not synthesize an account movement: the bank's posted movement is the single source, avoiding duplicate counting. Account-service remains the source of current balances.

Registry checks permit historical imports for registered ACTIVE, BLOCKED and CLOSED accounts, while still enforcing client ownership and currency. Blocking or closure does not invalidate a movement already posted by the bank. New payment creation continues to require active accounts.
