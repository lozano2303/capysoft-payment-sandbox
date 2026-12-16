# Changelog

All notable changes to the fake-payment-gateway are documented here.

## [Unreleased]

### Added

- CI publishes the Docker image to GitHub Container Registry as `ghcr.io/lozano2303/capysoft-payment-sandbox`: `X.Y.Z`, `X.Y` and `latest` for version tags, `edge` and `sha-<commit>` for `main`, and a manual run to publish an existing tag. Pull requests only build it.
- README and the deployment guide explain how to use the published image.

## [1.2.0] - 2026-12-16

### Changed

- Checkout page branded as CapySoft Payment Sandbox (drawn logo, favicon, page title) with a visible test-mode banner.
- Checkout redesigned for integrators: the amount leads, statuses and messages in Spanish, each simulated outcome explains what it stands for, technical data (payment ID, reference, API status, dates) folded under "Datos técnicos", drawn icons instead of emoji, no gradients, better contrast, visible focus and a screen-reader status region.
- After a final action the popup shows a 3 s countdown with an option to keep it open, instead of closing after 1.5 s.
- README explains how a client system connects: request flow, which values must match in each `.env` (`WEBHOOK_SECRET`, `ADMIN_API_KEY`, `PAYMENT_CALLBACK_URL`) and which URL to use depending on where each side runs.
- Docs 00 to 10 and README updated for 1.2.0; new resolved limitation L-16; roadmap items that were planned for 1.2.0 move to 1.3.0.

### Security

- Checkout page escapes payment data (`externalReference`, `paymentMethod`, status) before rendering, so a client system can no longer inject HTML or scripts into it.

## [1.1.0] - 2026-12-15

### Added — webhook outbox (ADR-007)

- New `webhook_outbox` table: every status change writes its notification in the same transaction as the payment (`Propagation.MANDATORY`). If the transaction rolls back or the process dies before the commit, neither the change nor the notification exists.
- `WebhookDispatcher` (`@Scheduled`) delivers the pending notifications outside any transaction: batch claimed with `FOR UPDATE SKIP LOCKED` and a short lease, strictly in order per payment, 9 attempts over about 24 h, then `DEAD`. A `DEAD` notification does not block the next ones of the same payment.
- Webhook body gains the `sequence` field (consecutive per payment, from 1). No other field, header or status code changes.
- `GET /admin/webhooks` (filters `status`, `paymentId`, `limit`) and `POST /admin/webhooks/{eventId}/resend` (202, 404, 409) to inspect and resend notifications. A resend keeps the same `eventId`, `sequence` and bytes.
- `webhook_delivery_logs` now stores `payment_id` (L-07).
- Integration tests with Testcontainers (PostgreSQL 17) for the outbox and its atomicity; they need Docker (L-14). 81 tests in total.
- New variables: `WEBHOOK_DISPATCH_ENABLED`, `WEBHOOK_DISPATCH_INTERVAL_MS`, `WEBHOOK_DISPATCH_BATCH_SIZE`, `WEBHOOK_DISPATCH_LEASE_MS`.
- ADR-007 (modifies ADR-003).

### Changed — webhook delivery

- The checkout no longer waits for the client: approve, decline, fail, cancel and refund only write to the database. A notification can arrive up to `WEBHOOK_DISPATCH_INTERVAL_MS` (1 s) later.
- `WEBHOOK_RETRY_BACKOFF_MS` default is now `2000,10000,60000,300000,1800000,7200000,21600000,54000000` (9 attempts, about 24 h). Name and format are unchanged.
- State transitions load the payment with a row lock, so two concurrent transitions of one payment are serialized and the second one is rejected by the state machine (400) as before.
- Delivery is at least once: the client must deduplicate by `eventId`.
- Docs 00 to 10 and the README updated; L-07, L-13 and L-14 moved to resolved; new L-15 (outbox purge).

### Removed — webhook delivery

- `WebhookRetryScheduler`, the `@Async` retries and the synchronous first attempt in `WebhookNotifierAdapter`. Retries no longer live in memory.

### Changed — standalone repository

- Moved out of the TuEvento monorepo (`fake-payment-gateway/`) into its own repository, keeping its git history.
- Own `docker-compose.yml` (sandbox + dedicated PostgreSQL, same service names and ports as in TuEvento) so it starts with `docker compose up -d`.
- `.env.example` now targets the compose database (`localhost:5435`) and a generic webhook URL.
- GitHub Actions workflow: tests, package and Docker image build.
- MIT license.
- README and docs (02, 06, 07, 08) describe how to run it from this repository instead of the monorepo.

### Fixed — corrections found in the 1.0.0 review

These were written down on 2026-10-24 but never released as a separate version; they ship in 1.1.0.

### Fixed — L-01 webhook retries blocked the request thread

- `retryAsync` was a `private` method called from the same class, so `@Async` never applied and retries (2 s + 10 s backoff) ran inside the HTTP request and its transaction.
- Split `WebhookNotifierAdapter` into `WebhookDeliveryClient` (one signed attempt + audit log, never throws) and `WebhookRetryScheduler` (separate bean, public `@Async` method). First attempt stays synchronous; retries run in the async pool.
- Backoff is configurable with `WEBHOOK_RETRY_BACKOFF_MS` (default `2000,10000`, 3 attempts total).
- 4xx/5xx responses from the receiver are now logged with their HTTP status (before, they were recorded as network errors with a null status).
- L-04: outgoing webhook `RestTemplate` now has connect/read timeouts (`WEBHOOK_CONNECT_TIMEOUT_MS`=3000, `WEBHOOK_READ_TIMEOUT_MS`=5000).

### Fixed — L-02 client errors returned 500

- `GlobalExceptionHandler` now maps validation errors to 400 `Validation failed` with per-field messages, malformed JSON / invalid enum to 400 `Malformed request`, plus 404, 405, 409 and 415. Unhandled errors return 500 with a generic message and are logged with their stack trace.
- L-12: `currency` must be 3 letters and `externalReference` at most 100 characters (matches the DB columns).

### Security — L-03 `/admin/**` had no authentication

- New `AdminApiKeyInterceptor` (Spring MVC interceptor on `/admin/**`, evaluated on the same normalized path used for routing, so `/%61dmin/...` and `/admin;x=1/...` cannot bypass it): `/admin/**` requires `X-Api-Key` (constant-time comparison, `ADMIN_API_KEY`). CORS preflight is exempt. `ADMIN_API_KEY` has no default (fail-closed): startup fails if it is missing, blank or shorter than 16 characters, and warns if the development key is used.
- New public checkout endpoints `POST /public/checkout/{id}/{approve|decline|fail|cancel}`; `pay.html` uses them instead of `/admin`. Refund is no longer reachable from the checkout (merchant-only).
- TuEvento backend: `FakePaymentGatewayAdapter` sends `X-Api-Key` on cancel/refund (`payment.fake-gateway.api-key` / `FAKE_GATEWAY_API_KEY`). `docker-compose.yml` passes the same value to the gateway.

### Added — L-09 automated tests

- 53 tests across domain, use cases, webhook signing (RFC 4231 vector), delivery, retries (including a real `@Async` proxy test), the API-key filter and the HTTP contract (`@WebMvcTest`). Run with `./mvnw test`; no database required.

### Docs

- Product documentation set under `docs/` (vision, SRS, architecture, API, webhooks, data model, integration, deployment, test plan, security, roadmap, glossary, ADR-001…006).

### Added — feat(payment-refund)

- **Domain — PaymentStatus**: Added `REFUNDED` state with valid transition `APPROVED → REFUNDED` (all other origin states throw `InvalidStatusTransitionException`). `REFUNDED` is terminal.
- **Domain — Payment**: Added `refund()` method — transitions to `REFUNDED` and returns a `PaymentStatusChanged` event (same pattern as `approve()`, `decline()`, `fail()`, `cancel()`).
- **Application — RefundPaymentUseCase**: New `@Service` that loads the payment, calls `payment.refund()` (domain validates the transition), persists, and fires the webhook via the existing `WebhookNotifierPort` — no new notification mechanism introduced.
- **Webhook — payment.refunded event**: Reuses `WebhookNotifierAdapter` unchanged. Because the payload is built as `"payment." + status.name().toLowerCase()`, the new `REFUNDED` status automatically produces the `"payment.refunded"` event type with the same contract (`eventId`, `event`, `paymentId`, `status`, `amount`, `currency`, `timestamp`), HMAC-SHA256 signature, and retry/audit logic.
- **Interfaces — AdminPaymentController**: Added `POST /admin/payments/{id}/refund` endpoint, wired to `RefundPaymentUseCase`, symmetric to existing approve/decline/fail/cancel endpoints.
- **UI — pay.html**: Added `↩️ Reembolsar` button visible **only** when payment status is `APPROVED`. Added `REFUNDED` status badge style (purple), `renderTerminal` message for `REFUNDED`, updated `isTerminal()` to include `REFUNDED`, and `actionLabel` mapping.

### Fixed

- **pom.xml**: Added `maven-compiler-plugin` `annotationProcessorPaths` entry for Lombok — fixes pre-existing compilation failure where `@Getter`/`@Setter` on `PaymentEntity` and `WebhookDeliveryLogEntity` were not being processed, causing `cannot find symbol` errors for all generated accessors.
