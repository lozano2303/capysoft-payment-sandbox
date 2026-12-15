# Outbox de webhooks — Plan de implementación

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Objetivo:** que los webhooks se guarden en la misma transacción que el pago y los entregue un despachador persistente, ordenado por pago y con reintentos durante 24 h.

**Arquitectura:**
- `WebhookNotifierPort` deja de enviar: inserta en `webhook_outbox` dentro de la transacción del caso de uso, con bloqueo de fila sobre el pago.
- Un `WebhookDispatcher` programado reclama lotes con `FOR UPDATE SKIP LOCKED` y una reserva de 60 s, envía fuera de toda transacción con `WebhookDeliveryClient` y guarda el resultado.
- La API `/admin/webhooks` lista y reenvía.

**Stack:** Java 21, Spring Boot 3.5, Spring Data JPA (Hibernate 6), PostgreSQL 17, JUnit 5, Mockito, `MockRestServiceServer` y Testcontainers (nuevo).

**Spec:** [`docs/adr/ADR-007-outbox-de-webhooks.md`](../../adr/ADR-007-outbox-de-webhooks.md)

## Restricciones globales

- Rama `feat/webhook-outbox`. Commits en Conventional Commits, en inglés y cortos, **sin** líneas `Co-Authored-By` ni atribución.
- El contrato del webhook **solo agrega** el campo `sequence`. Los demás campos, la cabecera `X-Signature` y los códigos HTTP actuales no cambian (el 400 de transición inválida sigue siendo 400).
- El esquema sigue en `ddl-auto: update`. No se agregan Flyway ni Liquibase.
- `WEBHOOK_RETRY_BACKOFF_MS` conserva nombre y formato. Su valor por defecto pasa a `2000,10000,60000,300000,1800000,7200000,21600000,54000000` (9 intentos).
- Variables nuevas: `WEBHOOK_DISPATCH_INTERVAL_MS` (1000), `WEBHOOK_DISPATCH_BATCH_SIZE` (50), `WEBHOOK_DISPATCH_LEASE_MS` (60000) y `WEBHOOK_DISPATCH_ENABLED` (`true`; las pruebas de integración lo apagan).
- La hora sale siempre de un `Clock` inyectado y se pasa como parámetro a las consultas. **Nunca** se usa `now()` de la base.
- Versión `1.1.0` en `pom.xml` y en las docs.
- Las pruebas se nombran en español camelCase, como las actuales (`crearPagoValidoDevuelve201`).
- Las pruebas de integración usan `postgres:17-alpine` con Testcontainers y necesitan Docker.

## Foco de revisión

Casos que el ADR implica y que ninguna prueba de un solo componente cubre. Cada uno tiene su prueba en la tarea indicada:

1. **Reserva vencida tras una caída:** una fila reclamada cuya reserva (`next_attempt_at`) ya pasó vuelve a ser reclamable. → Tarea 3, `reservaVencidaVuelveASerReclamable`.
2. **Aviso `DEAD` seguido de uno nuevo del mismo pago** (por ejemplo, un reembolso después de un `APPROVED` muerto): el nuevo no queda bloqueado. → Tarea 3, `avisoMuertoNoBloqueaAlSiguiente`.
3. **Backend que responde 4xx siempre** (URL mal configurada): cuenta como fallo, se reintenta con espera y termina en `DEAD` al noveno intento. → Tarea 3, `fallosRepetidosTerminanEnDeadAlAgotarLasEsperas`.
4. **Acumulación grande** (backend caído horas, muchos pagos): un ciclo del despachador termina aunque siempre haya trabajo. → Tarea 3, `cicloSeDetieneTrasElMaximoDeVueltas`.
5. **Aprobar y rechazar el mismo pago a la vez:** una sola transición gana y el *outbox* queda con exactamente 2 avisos coherentes. → Tarea 2, `transicionesConcurrentesDejanSoloUnaSecuencia`.

---

## Mapa de archivos

Raíz del código: `src/main/java/com/capysoft/fakepaymentgateway`. Raíz de pruebas: `src/test/java/com/capysoft/fakepaymentgateway`.

| Archivo | Responsabilidad |
|---|---|
| `infrastructure/persistence/WebhookOutboxEntity.java` (nuevo) | Entidad JPA de `webhook_outbox` |
| `infrastructure/persistence/WebhookOutboxJpaRepository.java` (nuevo) | Consultas Spring Data y JPQL |
| `infrastructure/persistence/WebhookOutboxStore.java` (nuevo) | Toda la persistencia del *outbox*: insertar, secuencia, reclamar, marcar, listar, reenviar |
| `application/port/out/WebhookOutboxPort.java` (nuevo) | Puerto de la API administrativa: listar y reenviar |
| `application/dto/response/WebhookOutboxResponse.java` (nuevo) | Vista de un aviso para `/admin/webhooks` |
| `infrastructure/webhook/OutboxMessage.java` (nuevo) | *Record* de un aviso reclamado |
| `infrastructure/webhook/DeliveryResult.java` (nuevo) | *Record* con el resultado de un intento |
| `infrastructure/webhook/OutboxWebhookNotifier.java` (nuevo; reemplaza `WebhookNotifierAdapter.java`) | Implementa `WebhookNotifierPort` insertando en el *outbox* |
| `infrastructure/webhook/WebhookPayload.java` (modificar) | Agrega `sequence` |
| `infrastructure/webhook/WebhookDeliveryClient.java` (modificar) | Envía un `OutboxMessage` ya serializado; registra el `paymentId` |
| `infrastructure/webhook/WebhookDispatcher.java` (nuevo) | Ciclo de despacho y cálculo de esperas |
| `infrastructure/webhook/WebhookRetryScheduler.java` (eliminar) | Ya no aplica |
| `infrastructure/persistence/WebhookDeliveryLogEntity.java` (modificar) | Columna `payment_id` |
| `config/SchedulingConfig.java` (nuevo) | `@EnableScheduling` condicionado a `webhook.dispatch.enabled`; bean `Clock` |
| `config/WebConfig.java` (modificar) | Quita `@EnableAsync` |
| `domain/repository/PaymentRepository.java` y `infrastructure/persistence/PaymentJpaRepository.java`, `PaymentRepositoryAdapter.java` (modificar) | `findByPaymentIdForUpdate` |
| `application/usecase/{Approve,Decline,Fail,Cancel,Refund}PaymentUseCase.java` (modificar) | Cargan el pago con bloqueo |
| `interfaces/rest/admin/AdminWebhookController.java` (nuevo) | `GET /admin/webhooks`, `POST /admin/webhooks/{eventId}/resend` |
| `src/main/resources/application.yml` (modificar) | Propiedades nuevas y la espera por defecto |
| Pruebas: `support/PostgresIntegrationTest.java` (nuevo), `infrastructure/persistence/WebhookOutboxStoreTest.java` (nuevo), `infrastructure/webhook/OutboxWebhookNotifierIT.java` (nuevo), `infrastructure/webhook/WebhookDispatcherTest.java` (nuevo), `interfaces/rest/AdminWebhookApiTest.java` (nuevo) | — |
| Pruebas a modificar o eliminar: `WebhookDeliveryClientTest` (adaptar), `WebhookRetryTest` (eliminar en la Tarea 2), `WebhookRetryAsyncTest` (eliminar en la Tarea 3), `PaymentUseCasesTest` (stubs con `findByPaymentIdForUpdate`) | — |

---

### Task 1: Tabla `webhook_outbox`, inserción, secuencia y base de Testcontainers

**Archivos:**
- Modificar: `pom.xml` (dependencias de prueba `org.springframework.boot:spring-boot-testcontainers`, `org.testcontainers:postgresql` y `org.testcontainers:junit-jupiter`, sin versión: las gestiona el BOM de Boot)
- Crear: `WebhookOutboxEntity.java`, `WebhookOutboxJpaRepository.java`, `WebhookOutboxStore.java`, `OutboxMessage.java`
- Pruebas: `support/PostgresIntegrationTest.java`, `infrastructure/persistence/WebhookOutboxStoreTest.java`

**Interfaces:**
- Produce:
  - `enum WebhookOutboxEntity.Status { PENDING, DELIVERED, DEAD }`. La entidad lleva las columnas del ADR §2, con restricciones únicas `event_id` y `(payment_id, sequence)` e índice `(status, next_attempt_at)`.
  - `record OutboxMessage(long id, String eventId, String paymentId, int sequence, String eventType, String payload, int attempts)`
  - `WebhookOutboxStore`:
    - `int nextSequence(String paymentId)`
    - `void insert(String eventId, String paymentId, int sequence, String eventType, String payload, Instant now)`. Queda `PENDING`, `attempts = 0` y `next_attempt_at = now`.
  - `support/PostgresIntegrationTest`: clase base abstracta con `@Testcontainers` y un `@Container @ServiceConnection static PostgreSQLContainer<?>` con `postgres:17-alpine`. Las subclases ponen su propia anotación de *slice*.

- [ ] **Paso 1: Escribir las pruebas que fallan** en `WebhookOutboxStoreTest`, que es `@DataJpaTest` con `@AutoConfigureTestDatabase(replace = NONE)`, `@Import(WebhookOutboxStore.class)` y extiende `PostgresIntegrationTest`:
  - `secuenciaEmpiezaEnUnoYCrecePorPago`: `nextSequence("p1") == 1`. Después de `insert(..., "p1", 1, ...)`, `nextSequence("p1") == 2` y `nextSequence("p2") == 1`.
  - `secuenciaVeLaInsercionNoConfirmadaDeLaMismaTransaccion`: dentro de un mismo `@Transactional`, insertar la secuencia 1 y luego `nextSequence` devuelve 2 sin `flush()` explícito.
  - `secuenciaRepetidaParaElMismoPagoViolaLaRestriccion`: dos `insert` con `("p1", 1)` y `flush()` lanzan `DataIntegrityViolationException`.
  - `insertarDejaElAvisoPendienteListoParaYa`: la fila queda `PENDING`, `attempts == 0`, `next_attempt_at == now` y el `payload` se guarda byte a byte igual.
- [ ] **Paso 2:** `./mvnw -q test -Dtest=WebhookOutboxStoreTest` → falla por compilación (no existen las clases).
- [ ] **Paso 3: Implementar.** `nextSequence` usa JPQL `select coalesce(max(o.sequence), 0) from WebhookOutboxEntity o where o.paymentId = :paymentId` + 1. Tiene que ser JPQL: el *auto-flush* de Hibernate cubre las consultas JPQL sobre la misma entidad y hace que la segunda inserción de *aprobar* vea la primera.
- [ ] **Paso 4:** la misma orden → 4 pruebas en verde. Luego `./mvnw -q test` → todo en verde.
- [ ] **Paso 5: Commit:** `feat(outbox): add webhook outbox table and store`

### Task 2: El notificador escribe en el *outbox*, con bloqueo de fila del pago

**Archivos:**
- Crear: `OutboxWebhookNotifier.java`, `config/SchedulingConfig.java` (por ahora solo el bean `Clock systemUTC`)
- Eliminar: `WebhookNotifierAdapter.java` y `WebhookRetryTest.java` (prueba el adaptador que desaparece; el conteo de intentos lo cubre `WebhookDispatcherTest` en la Tarea 3)
- Modificar: `WebhookPayload.java`, `PaymentRepository.java`, `PaymentJpaRepository.java`, `PaymentRepositoryAdapter.java` y los 5 casos de uso de transición
- Pruebas: `OutboxWebhookNotifierIT.java` (nuevo), `PaymentUseCasesTest.java` (modificar)

**Interfaces:**
- Consume: `WebhookOutboxStore.nextSequence` e `insert` (Tarea 1), y `Clock`.
- Produce:
  - `record WebhookPayload(String eventId, String event, String paymentId, int sequence, String status, BigDecimal amount, String currency, Instant timestamp)`
  - `Optional<Payment> PaymentRepository.findByPaymentIdForUpdate(String paymentId)`. En JPA: `@Lock(LockModeType.PESSIMISTIC_WRITE)` sobre `findLockedByPaymentId`.
  - `OutboxWebhookNotifier implements WebhookNotifierPort`, con `@Transactional(propagation = MANDATORY)` en `notify`. El tipo de evento es `"payment." + status.name().toLowerCase()`, como hoy.

- [ ] **Paso 1: Escribir las pruebas que fallan.** `OutboxWebhookNotifierIT` es `@SpringBootTest(webEnvironment = NONE, properties = {"gateway.admin.api-key=test-admin-key-0123456789", "webhook.dispatch.enabled=false"})` y extiende `PostgresIntegrationTest`.
  - `aprobarDejaDosAvisosEnOrdenConSecuencia`: crear un pago, ejecutar `ApprovePaymentUseCase`.
    - Las filas del pago son `[(1, "payment.processing"), (2, "payment.approved")]`.
    - El `payload` de la 2 parseado tiene `sequence == 2`, `status == "APPROVED"` y el mismo `eventId` que la columna.
  - `siLaTransaccionRevierteNoQuedaAviso`: en un `TransactionTemplate`, ejecutar `approve` y luego `status.setRollbackOnly()`. Después hay 0 filas del pago en el *outbox* y el pago sigue `PENDING`.
  - `notificarFueraDeTransaccionFalla`: `notify(evento)` llamado sin transacción lanza `IllegalTransactionStateException`.
  - `transicionesConcurrentesDejanSoloUnaSecuencia` (Foco 5):
    - Dos hilos coordinados con un `CountDownLatch` ejecutan `approve` y `decline` del mismo pago.
    - Exactamente uno termina bien y el otro lanza `InvalidStatusTransitionException`.
    - El *outbox* tiene exactamente las secuencias `[1, 2]`, y la 2 coincide con el estado final del pago.
- [ ] **Paso 2:** `./mvnw -q test -Dtest=OutboxWebhookNotifierIT` → falla.
- [ ] **Paso 3: Implementar.** Los 5 casos de uso cambian `findByPaymentId` por `findByPaymentIdForUpdate`. En `PaymentUseCasesTest` se cambian los *stubs* a `findByPaymentIdForUpdate`; las aserciones sobre los estados notificados se mantienen.
- [ ] **Paso 4:** `./mvnw -q test` → todo en verde. `WebhookRetryAsyncTest` sigue compilando porque `WebhookRetryScheduler` no se toca hasta la Tarea 3.
- [ ] **Paso 5: Commit:** `feat(outbox): write webhooks to the outbox in the payment transaction`

### Task 3: Reclamar, enviar y reprogramar (el despachador)

**Archivos:**
- Modificar: `WebhookOutboxStore.java`, `WebhookDeliveryClient.java`, `WebhookDeliveryLogEntity.java`, `config/SchedulingConfig.java`, `config/WebConfig.java` y `application.yml`
- Crear: `WebhookDispatcher.java`, `DeliveryResult.java`
- Eliminar: `WebhookRetryScheduler.java` y `WebhookRetryAsyncTest.java`
- Pruebas: `WebhookOutboxStoreTest.java` (ampliar), `WebhookDispatcherTest.java` (nuevo, unitaria con Mockito y un `Clock.fixed`), `WebhookDeliveryClientTest.java` (adaptar)

**Interfaces:**
- Consume: `OutboxMessage` y la entidad (Tarea 1).
- Produce:
  - `List<OutboxMessage> WebhookOutboxStore.claimDue(Instant now, int limit, Duration lease)`. Es transaccional: selecciona y aplaza `next_attempt_at = now + lease` en la misma transacción. El SQL nativo determina el comportamiento, así que se fija aquí:

    ```sql
    SELECT o.* FROM webhook_outbox o
    WHERE o.status = 'PENDING' AND o.next_attempt_at <= :now
      AND NOT EXISTS (SELECT 1 FROM webhook_outbox p
                      WHERE p.payment_id = o.payment_id AND p.sequence < o.sequence
                        AND p.status = 'PENDING')
    ORDER BY o.id
    LIMIT :limit
    FOR UPDATE OF o SKIP LOCKED
    ```

  - `void markDelivered(long id, int httpStatus, Instant now)`, `void markRetry(long id, Integer httpStatus, String error, Instant nextAttemptAt)` y `void markDead(long id, Integer httpStatus, String error)`. Las tres suman 1 a `attempts`, guardan el último código y error (truncado a 1000) y son transaccionales cada una por su lado.
  - `record DeliveryResult(boolean delivered, Integer httpStatus, String error)`
  - `DeliveryResult WebhookDeliveryClient.deliver(OutboxMessage message, int attemptNumber)`:
    - Firma y envía `message.payload()` tal cual. Nunca lanza.
    - Registra en `webhook_delivery_logs` con el `paymentId`, la nueva columna nula `payment_id varchar(50)`.
    - Se elimina `buildPayload`. `sign(String)` se queda.
  - `WebhookDispatcher`:
    - `@Scheduled(fixedDelayString = "${webhook.dispatch.interval-ms:1000}") void dispatch()`: llama a `runCycle()` hasta 10 vueltas mientras la vuelta anterior haya entregado algo.
    - `int runCycle()`: devuelve cuántos avisos entregó.
    - `Instant nextAttemptAt(int attemptsMade, Instant now)`: devuelve `null` si ya no quedan esperas. Para un aviso con `attempts` previos, el intento actual es `attempts + 1`. Si falla y `attempts + 1 <= backoff.length`, se aplica `markRetry` con `now + backoff[attempts]`; si no, `markDead`.
  - Propiedades `webhook.dispatch.enabled`, `interval-ms`, `batch-size` y `lease-ms`, con valores tomados de las variables de las restricciones globales. `@EnableScheduling` se activa solo con `webhook.dispatch.enabled=true` (`@ConditionalOnProperty`, `matchIfMissing = true`).

- [ ] **Paso 1: Escribir las pruebas que fallan del *store*** (en `WebhookOutboxStoreTest`):
  - `soloSeReclamaElPrimerPendienteDeCadaPago`: hay dos pendientes del mismo pago (sec. 1 y 2). `claimDue` devuelve solo la 1. Después de `markDelivered(1)`, la siguiente llamada devuelve la 2.
  - `reclamarAplazaLaFilaPorLaReserva`: tras `claimDue(now, 50, 60 s)`, otro `claimDue(now)` no la devuelve, pero `claimDue(now + 61 s)` sí. Esta prueba cubre también el Foco 1 y en el código se llama `reservaVencidaVuelveASerReclamable`.
  - `avisoMuertoNoBloqueaAlSiguiente` (Foco 2): con la secuencia 1 en `DEAD`, la 2 es reclamable.
  - `noSeReclamaAntesDeTiempo`: con `next_attempt_at = now + 5 s`, `claimDue(now)` viene vacío.
  - `respetaElLimiteDelLote`: con 3 pagos distintos pendientes, `claimDue(now, 2, …)` devuelve 2.
- [ ] **Paso 2: Escribir las pruebas que fallan del despachador** (en `WebhookDispatcherTest`, con *mocks* de `WebhookOutboxStore` y `WebhookDeliveryClient`, `Clock.fixed(2026-12-15T12:00:00Z)` y esperas `[2000, 10000]` para que sean cortas):
  - `entregaExitosaMarcaDelivered`: el cliente devuelve `(true, 200, null)`; se verifica `markDelivered(id, 200, now)`.
  - `falloReprogramaConLaEsperaDelIntento`: con `attempts = 0` y `(false, 500, "boom")` → `markRetry(id, 500, "boom", now + 2 s)`. Con `attempts = 1` → `now + 10 s`.
  - `fallosRepetidosTerminanEnDeadAlAgotarLasEsperas` (Foco 3): con `attempts = 2` y `(false, 400, …)` → `markDead(id, 400, …)` y ningún `markRetry`.
  - `elIntentoEnviadoEsAttemptsMasUno`: `deliver(msg, attempts + 1)`.
  - `cicloSeDetieneTrasElMaximoDeVueltas` (Foco 4): `claimDue` devuelve siempre 1 aviso y el cliente siempre entrega; `dispatch()` llama a `claimDue` exactamente 10 veces.
  - `cicloSinEntregasNoRepite`: si `runCycle()` entregó 0, `dispatch()` llama a `claimDue` una sola vez.
- [ ] **Paso 3: Adaptar `WebhookDeliveryClientTest`.** Las pruebas existentes construyen un `OutboxMessage` en lugar de un `PaymentStatusChanged` y comprueban que se envían los bytes del `payload` sin cambios, con `X-Signature = sign(payload)`. `enviaPayloadFirmadoYRegistraElIntento` comprueba además que el registro guardado tiene `paymentId`. La firma con el vector conocido no cambia.
- [ ] **Paso 4:** `./mvnw -q test -Dtest='WebhookOutboxStoreTest,WebhookDispatcherTest,WebhookDeliveryClientTest'` → fallan.
- [ ] **Paso 5: Implementar.** Además:
  - Eliminar `WebhookRetryScheduler` y `WebhookRetryAsyncTest`.
  - `WebhookDispatcher` **no** lleva `@Transactional`: las llamadas HTTP quedan fuera de toda transacción, y cada `claimDue` y `mark*` del *store* abre la suya.
  - Quitar `@EnableAsync` de `WebConfig`.
  - En `application.yml`: el nuevo valor por defecto de `webhook.retry.backoff-ms` y el bloque `webhook.dispatch.*`.
- [ ] **Paso 6:** `./mvnw -q test` → todo en verde.
- [ ] **Paso 7: Commit:** `feat(outbox): dispatch webhooks with persistent retries`

### Task 4: API administrativa de webhooks

**Archivos:**
- Crear: `WebhookOutboxPort.java`, `WebhookOutboxResponse.java`, `AdminWebhookController.java`
- Modificar: `WebhookOutboxStore.java` (implementa el puerto)
- Pruebas: `AdminWebhookApiTest.java` (nuevo, `@WebMvcTest(properties = "gateway.admin.api-key=test-admin-key-0123456789")` con `@MockitoBean WebhookOutboxPort`, en el estilo de `PaymentApiTest`) y `WebhookOutboxStoreTest.java` (ampliar)

**Interfaces:**
- Produce:
  - `record WebhookOutboxResponse(String eventId, String paymentId, int sequence, String eventType, String status, int attempts, Integer lastHttpStatus, String lastError, Instant nextAttemptAt, Instant createdAt, Instant deliveredAt)`
  - `WebhookOutboxPort`:
    - `List<WebhookOutboxResponse> find(String status, String paymentId, int limit)`: filtros opcionales (`null` = sin filtro), ordenado por `id` de forma descendente.
    - `ResendResult resend(String eventId, Instant now)`, con `enum ResendResult { RESCHEDULED, NOT_FOUND, ALREADY_PENDING }`.
  - `GET /admin/webhooks?status=&paymentId=&limit=`:
    - `limit` vale 100 por defecto y debe estar entre 1 y 500.
    - `status` debe ser uno de los valores del enum, sin importar mayúsculas.
    - Un valor fuera de esas reglas lanza `IllegalArgumentException` → 400 con el manejador existente.
  - `POST /admin/webhooks/{eventId}/resend` → 202, 404 o 409 según `ResendResult`.

- [ ] **Paso 1: Escribir las pruebas que fallan.**

  En `AdminWebhookApiTest`:
  - `listarSinClaveDevuelve401`
  - `listarDevuelveLosAvisosConSuEstado`: comprueba `$[0].eventId`, `$[0].sequence` y `$[0].status`.
  - `listarPasaLosFiltrosYElLimite`: verifica `find("DEAD", "fake_1", 20)`.
  - `limiteFueraDeRangoDevuelve400`: con `limit=0` y con `limit=501`.
  - `estadoInvalidoDevuelve400`: con `status=FOO`.
  - `reenviarDevuelve202`, `reenviarInexistenteDevuelve404` y `reenviarPendienteDevuelve409`.

  En `WebhookOutboxStoreTest`:
  - `reenviarUnMuertoLoVuelvePendienteConCeroIntentos`: con `next_attempt_at == now`, mismo `payload` y misma `sequence`.
  - `reenviarUnEntregadoLoVuelvePendiente`
  - `reenviarUnPendienteDevuelveAlreadyPending`
  - `reenviarInexistenteDevuelveNotFound`
  - `buscarFiltraPorEstadoYPagoYOrdenaDelMasReciente`
- [ ] **Paso 2:** `./mvnw -q test -Dtest='AdminWebhookApiTest,WebhookOutboxStoreTest'` → falla.
- [ ] **Paso 3:** implementar.
- [ ] **Paso 4:** `./mvnw -q test` → todo en verde.
- [ ] **Paso 5: Commit:** `feat(admin): list and resend webhooks`

### Task 5: Documentación, versión y configuración de ejemplo

**Archivos:**
- Modificar:
  - `pom.xml` (versión `1.1.0`), `README.md`, `CHANGELOG.md` y `.env.example` (nuevas variables y la espera por defecto).
  - `docs/03-referencia-api.md` (§5: los dos endpoints nuevos con ejemplos `curl`).
  - `docs/04-webhooks.md`: §4 con `sequence` en el ejemplo de cuerpo; §6 con el calendario de 9 intentos y `DEAD`; §7 con "al menos una vez", el orden por pago, la excepción del reenvío y deduplicar por `eventId`; §8 con `payment_id` en la bitácora y el *outbox* como fuente de verdad.
  - `docs/05-modelo-de-datos.md` (§2: tabla `webhook_outbox` y columna `payment_id`).
  - `docs/07-despliegue-y-operacion.md` (§2: variables nuevas).
  - `docs/08-plan-de-pruebas.md`: conteo de pruebas y nota de que las de integración usan Testcontainers y necesitan Docker.
  - `docs/10-limitaciones-y-roadmap.md`: L-07, L-13 y L-14 pasan a resueltas; nueva limitación "purga del *outbox*", 1.2.0.
  - El encabezado de versión en las docs tocadas (1.1.0, 2026-12-15).
  - `README.md`: la viñeta de webhooks dice "reintentos persistentes durante 24 h, en orden por pago" y el número de pruebas real.
  - `docs/adr/ADR-003-webhooks-firmados-hmac.md`: **no se edita** (los ADR aceptados no cambian); ADR-007 ya lo modifica.

- [ ] **Paso 1:** hacer los cambios. Comprobar que ningún doc sigue diciendo "3 intentos" ni "no requieren base de datos": `grep -rn -E "3 intentos|no requieren base de datos" README.md docs` no devuelve nada.
- [ ] **Paso 2:** `./mvnw -q package` → en verde.
- [ ] **Paso 3: Commit:** `docs: document the webhook outbox and release 1.1.0`

### Task 6: Aceptación con las pruebas de caída

Sin código de producto. El receptor controlable y los *scripts* de la prueba del 2026-12-15 se usan desde el *scratchpad* de la sesión; no se versionan.

- [ ] **Paso 1:** `docker compose up -d --build` con `PAYMENT_CALLBACK_URL=http://host.docker.internal:9099/webhook` y un `WEBHOOK_SECRET` de prueba.
- [ ] **Paso 2:** repetir la línea base y los 7 escenarios. Comparar con la tabla de resultados esperados del ADR-007, criterio 2.
  - Para "backend caído más de 12 s", prender el receptor a los 20 s y esperar el intento de 1 min.
  - Para "pasarela reiniciada mientras reintenta", dejar pasar más de 60 s (la reserva) antes de mirar.
- [ ] **Paso 3:** escribir el resultado escenario por escenario en el informe de la carpeta de notas. Si alguno no coincide, se vuelve a la tarea responsable antes de cerrar la rama.
