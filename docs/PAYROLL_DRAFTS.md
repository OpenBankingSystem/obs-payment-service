# Payroll draft consumer

`PaymentService.CreatePayrollDraft` accepts only an allowlisted mTLS workload in
`PAYMENT_PAYROLL_CREATORS`. Assign one SPIFFE URI SAN to the payroll certificate.
This list must be disjoint from delegated clients, signers, bank updaters and
backoffice readers. The payroll workload cannot call `MarkReady`, `AuthorizePayment`,
`SubmitPayment`, bank callbacks or user-facing reads.

The request contains client ID, a mandatory stable UUID idempotency key, project/run/line
IDs, one of `PAYROLL_SALARY`, `PAYROLL_PIT`, `PAYROLL_MILITARY`, `PAYROLL_ESV`, and a
complete `DOMESTIC` `UAH` instruction. Amounts use integer kopiykas. The service
creates `DRAFT` revision 1 and does not enqueue a bank dispatch. Existing user
account permission/limit checks, readiness, exact revision/content-hash signing
and authorized submission still apply afterwards.

Payment service calls Account service `ReadAccount(client_id, account_id)` with
its own dependency mTLS credentials. Add this Payment workload to Account's
reader allowlist. It checks echoed account ID, revision, client ownership,
ACTIVE state and UAH currency before creating the draft. No fabricated user
token is used or retained. An unavailable Account service prevents creation.

Idempotency receipts are persisted in `payment.idempotency`, scoped to client ID
and workload principal, and replay the original draft response. An altered request
with the same key conflicts. PostgreSQL transaction locks also serialize concurrent
retries across replicas. `payment.payroll_draft_sources` prevents duplicate payment
creation for a project/run/line/kind even with another key. The source reference,
audit event, draft and receipt commit atomically. `created_by` for a machine draft
is a deterministic UUID derived from the workload; history records the actual
verified SPIFFE identity. It is never an asserted human approver.

`ReadPayrollDraft` returns the current payment state and revision only for payment
IDs created by that same workload and client. Client/workload mismatches and
unrelated user payments return `NOT_FOUND`. An idempotent creation retry returns
the original receipt; use `ReadPayrollDraft` to refresh current bank/payment status.

Migration `V3__payroll_draft_sources.sql` is additive. Set
`PAYMENT_PAYROLL_CREATORS=spiffe://your-trust-domain/services/payroll` and existing
Payment server/dependency TLS variables before connecting payroll.

Runtime verification covers real PostgreSQL 18 migrations/JPA, real mTLS gRPC,
concurrent retries, cross-client reads, foreign/blocked source accounts, unsupported
payment kinds/types, and rejection of signing/submission by payroll callers.
