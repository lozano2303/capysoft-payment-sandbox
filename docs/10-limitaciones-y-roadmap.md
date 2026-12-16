# 10 — Limitaciones conocidas y hoja de ruta

**Producto:** CapySoft Payment Sandbox (CPS) 1.2.0 · **Versión del documento:** 1.2 · **Fecha:** 2026-12-15

Un producto se mide también por lo bien que conoce sus propios límites. Esta sección registra la deuda técnica identificada en la revisión de la 1.0.0, lo que ya se corrigió y el plan para el resto.

---

## 1. Limitaciones resueltas

| ID | Área | Problema original | Solución | Verificación |
|---|---|---|---|---|
| L-01 | Webhooks | `retryAsync` era `private` y se invocaba desde la misma clase, así que Spring no aplicaba `@Async`: los reintentos (2 s + 10 s) corrían en el hilo de la petición. | Reintentos movidos a `WebhookRetryScheduler`, un bean separado cuyo método público `@Async` se invoca a través del proxy de Spring. El envío y la firma están en `WebhookDeliveryClient`. Backoff configurable (`WEBHOOK_RETRY_BACKOFF_MS`). En la 1.1.0 esa solución se reemplazó por el *outbox* (ADR-007, L-13): `WebhookRetryScheduler` y el `@Async` ya no existen. | Reemplazadas por `WebhookDispatcherTest` y `OutboxWebhookNotifierIntegrationTest`. |
| L-02 | API | El manejador genérico capturaba los errores de validación, el JSON mal formado y los enums inválidos, y los devolvía como 500 con el mensaje interno. | Manejadores específicos: 400 `Validation failed` con detalle por campo, 400 `Malformed request`, 404, 405, 409 y 415. Los 500 devuelven un mensaje genérico y el detalle queda en el log. | `PaymentApiTest` (casos de validación, JSON inválido, enum inválido, 415, 404 y 500 sin filtrar detalles). |
| L-03 | Seguridad | `/admin/**` no tenía autenticación y el checkout dependía de esos endpoints. | `AdminApiKeyInterceptor` exige `X-Api-Key` en `/admin/**` con comparación en tiempo constante; CPS no arranca con la clave vacía. El checkout usa los nuevos endpoints `/public/checkout/{id}/{approve\|decline\|fail\|cancel}`; el reembolso solo existe en `/admin`. El backend de TuEvento envía la clave (`FAKE_GATEWAY_API_KEY`). | `PaymentApiTest` (401 sin clave o con clave incorrecta, 200 con clave válida, checkout sin clave, checkout sin reembolso, preflight CORS) y `AdminApiKeyInterceptorTest`. |
| L-04 | Webhooks | `RestTemplate` sin *timeouts*. | *Timeouts* de conexión (3 s) y de lectura (5 s), configurables. | Configuración en `WebConfig`. |
| L-09 | Calidad | No había pruebas automatizadas. | 53 pruebas en 9 clases al inicio de la 1.1.0; 81 en 11 clases al cierre (dominio, casos de uso, firma, *outbox*, despachador, seguridad y contrato HTTP). Se ejecutan con `./mvnw test`; las de integración necesitan Docker. | `./mvnw test` → `Tests run: 81, Failures: 0` (la cuenta de la 1.1.0). |
| L-07 | Auditoría | `webhook_delivery_logs` no guardaba `payment_id`, así que no se podía seguir un pago. | Columna `payment_id` en la bitácora (1.1.0); el cuerpo queda en `webhook_outbox`. | `WebhookDeliveryClientTest`. |
| L-13 | Webhooks | Los webhooks se enviaban dentro de la transacción, antes del *commit*, y sus reintentos vivían en memoria: un aviso podía describir un estado no guardado, perderse o llegar en desorden. | *Outbox* transaccional con despachador, reintentos persistentes durante 24 h, orden por pago y `sequence` (ADR-007, 1.1.0). | `OutboxWebhookNotifierIntegrationTest`, `WebhookDispatcherTest`, `WebhookOutboxStoreTest` y la repetición de las pruebas de caída. |
| L-14 | Pruebas | Las pruebas no cubrían la integración con PostgreSQL real (restricciones, bloqueos de fila, reserva del lote). | Pruebas de integración con Testcontainers (PostgreSQL 17) para el *outbox* y la atomicidad (1.1.0). | `WebhookOutboxStoreTest`, `OutboxWebhookNotifierIntegrationTest`. |
| L-16 | Seguridad | El checkout insertaba `externalReference`, `paymentMethod` y el estado con `innerHTML` sin escaparlos: un sistema cliente podía inyectar HTML o scripts en la página de pago. | Los datos se escapan antes de mostrarse (1.2.0). | Prueba manual: un pago con `<img onerror>` en la referencia se muestra como texto y no ejecuta nada. |
| L-12 | Validación | La moneda no se validaba en el DTO; un valor de más de 3 caracteres fallaba en la base de datos con 500. | `@Pattern([A-Za-z]{3})` en `currency` y `@Size(max=100)` en `externalReference`. | `PaymentApiTest.crearPagoConCamposInvalidosDevuelve400ConDetallePorCampo`. |

## 2. Limitaciones abiertas

| ID | Área | Descripción | Impacto | Severidad | Versión objetivo |
|---|---|---|---|---|---|
| L-05 | Datos | Esquema gestionado con `ddl-auto: update`, sin migraciones versionadas; los cambios en `CHECK` no se aplican a bases existentes. | Riesgo de deriva de esquema | Baja | 1.3.0 |
| L-06 | API | `GET /admin/payments` sin paginación, filtros ni orden. | Lento con muchos registros | Baja | 1.3.0 |
| L-08 | Concurrencia | Sin bloqueo optimista (`@Version`) sobre `payments`. | Requiere una sola réplica | Baja | 1.3.0 |
| L-10 | Seguridad | La firma no incluye *timestamp*; la protección anti-*replay* depende de la idempotencia del cliente. | Bajo | Baja | 2.0.0 |
| L-11 | Dominio | `externalReference` no es único: reintentar una creación genera pagos duplicados. | Duplicados si el cliente reintenta | Baja | 1.3.0 |
| L-15 | Webhooks | `webhook_outbox` solo crece: los avisos entregados no se purgan. | Tabla cada vez más grande | Baja | 1.3.0 |

## 3. Hoja de ruta

### 1.1.0 — Robustez *(entregada el 2026-12-15: L-01, L-02, L-03, L-04, L-07, L-09, L-12, L-13 y L-14 resueltas)*

- *Outbox* transaccional de webhooks con reintentos persistentes (ADR-007) y los endpoints `/admin/webhooks`.
- Pruebas de integración con PostgreSQL real (Testcontainers).
- Pipeline de CI en GitHub Actions: `./mvnw -B package` (compila, ejecuta las pruebas y empaqueta) y construye la imagen Docker. Existe desde que el sandbox es un repositorio independiente. Desde la 1.2.0 publica la imagen en GitHub Container Registry.

### 1.2.0 — Checkout para integradores *(entregada el 2026-12-16: L-16 resuelta)*

- Identidad propia en el checkout: nombre, logo, favicon y franja de modo de prueba.
- Checkout pensado para quien integra: el monto manda, estados y mensajes en español, cada desenlace explica qué simula y los datos técnicos quedan plegados.
- El popup se cierra tras una cuenta visible de 3 s, con opción de mantenerlo abierto.
- README con el flujo de conexión, los valores que deben coincidir en cada `.env` y la URL a usar según dónde corre cada lado.

### 1.3.0 — Operación

- Documentación OpenAPI generada con springdoc y Swagger UI *(pendiente desde la 1.1.0)*.
- Migraciones con Liquibase (L-05).
- Paginación y filtros en el listado (L-06).
- Purga automática de avisos entregados del *outbox* (L-15).
- `@Version` en la entidad de pagos (L-08).
- Idempotencia de creación por `externalReference` o cabecera `Idempotency-Key` (L-11).
- *Health check* con Spring Boot Actuator para orquestadores.

### 2.0.0 — Plataforma

- Multi-comercio: varios sistemas cliente con credenciales, URL de webhook y secreto propios.
- Firma con *timestamp* (`X-Signature: t=…,v1=…`) y ventana de tolerancia (L-10).
- Escenarios automáticos configurables (p. ej. montos terminados en `.13` se rechazan) para pruebas sin intervención humana.
- Expiración automática de pagos `PENDING`.
- Reembolsos parciales.
- Panel administrativo web que use `/admin/webhooks` para buscar y reenviar avisos.

## 4. Historial de versiones

| Versión | Fecha | Resumen |
|---|---|---|
| 1.0.0 | 2026 | Ciclo de vida completo (crear, aprobar, rechazar, fallar, cancelar, reembolsar), checkout hospedado, webhooks firmados con reintentos y auditoría. |
| 1.1.0 | 2026-12-15 | Correcciones de la 1.0.0 (reintentos realmente asíncronos y *timeouts*, contrato de errores 4xx, API key en `/admin` con checkout público dedicado, suite de 53 pruebas automatizadas; después reemplazadas en parte por el *outbox*) y *outbox* transaccional de webhooks (ADR-007): entrega persistente durante 24 h, orden por pago con `sequence`, bitácora con `payment_id`, `GET /admin/webhooks` y `POST /admin/webhooks/{eventId}/resend`, pruebas de integración con Testcontainers (81 pruebas). Detalle en [`CHANGELOG.md`](../CHANGELOG.md). |
| 1.2.0 | 2026-12-16 | Checkout para integradores (identidad, jerarquía, textos en español, accesibilidad, cierre del popup con cuenta de 3 s), corrección de inyección de HTML en el checkout (L-16) y README con la guía de conexión. Detalle en [`CHANGELOG.md`](../CHANGELOG.md). |
