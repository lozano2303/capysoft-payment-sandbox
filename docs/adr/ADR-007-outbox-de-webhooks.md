# ADR-007 — Outbox de webhooks: entrega persistente, ordenada y desacoplada del checkout

**Estado:** Aceptado · **Fecha:** 2026-12-15 · **Modifica:** [ADR-003](ADR-003-webhooks-firmados-hmac.md) (reintentos y primer intento síncrono)

## Contexto

Las pruebas de caída del 2026-12-15 mostraron que la entrega de webhooks de la versión 1.0.0 falla en estos casos:

| Escenario | Resultado en 1.0.0 |
|---|---|
| Backend caído más de ~12 s | Los 3 intentos se agotan y el aviso se pierde para siempre |
| Pasarela reiniciada mientras reintenta | Los reintentos vivían en memoria (`@Async`) y se pierden |
| Pasarela muerta después de enviar el aviso y antes del *commit* | El cliente recibe `APPROVED`, pero el pago queda `PENDING`. Si el usuario vuelve al checkout y rechaza, el cliente recibe `APPROVED` y luego `DECLINED` |
| Backend lento (más de 5 s) | El checkout espera hasta 10 s; cada aviso llega hasta 3 veces |
| Un intento falla y el siguiente no | Los avisos de un mismo pago llegan en desorden (`APPROVED` antes que `PROCESSING`) |

La causa común es que el aviso se envía **dentro de la transacción del pago, antes del *commit***, y que sus reintentos solo existen en memoria (limitación L-13).

## Objetivo

Que ningún aviso se pierda, que ningún aviso describa un estado que la pasarela no guardó, que los avisos de un mismo pago lleguen en orden y que el checkout nunca espere al sistema cliente.

**No es objetivo de esta decisión:**

- Migraciones versionadas (L-05): la tabla nueva la crea Hibernate (`ddl-auto: update`), igual que las demás.
- Varios comercios con su propio callback o secreto.
- *Timestamp* firmado (L-10).
- Cambios en el checkout (`pay.html`) o en TuEvento.
- Bloqueo optimista con `@Version` en `payments` (L-08). Lo que sí entra es el bloqueo de fila que se describe en "Número de secuencia".

**Sería un fracaso aunque funcione:**

- Romper el contrato que TuEvento ya consume.
- Necesitar infraestructura nueva para arrancar la pasarela.

## Alternativas consideradas

| Alternativa | A favor | En contra | Decisión |
|---|---|---|---|
| **A. Tabla *outbox* en la misma base + despachador programado** | Atómica con el pago; sin infraestructura nueva; control total de los reintentos, el orden por pago y lo que se puede ver de cada aviso | Más código propio (tabla, despachador, endpoints) | **Elegida** |
| B. Registro de publicación de eventos de Spring Modulith | Menos código propio | Poco control del *backoff*, del orden por pago y de lo que se ve de cada aviso; una dependencia más | Descartada |
| C. Broker de mensajes (Kafka o RabbitMQ) | Es lo que usa una pasarela real a gran escala | Infraestructura de sobra para un sandbox; ya no arranca con un `docker compose up` liviano | Descartada |

## Decisión

### 1. Registrar el aviso en la misma transacción que el pago

- `WebhookNotifierPort.notify(event)` ya no envía nada. Inserta una fila en `webhook_outbox` dentro de la transacción del caso de uso.
- El adaptador exige una transacción activa (`Propagation.MANDATORY`). Si se llama fuera de una, falla.
- El cuerpo JSON se construye y se guarda **en ese momento**. Cada reintento envía exactamente los mismos bytes y la misma firma.
- Si la transacción revierte o el proceso muere antes del *commit*, no queda ni el cambio de estado ni el aviso. Esto resuelve el escenario crítico.

### 2. Tabla `webhook_outbox`

| Columna | Tipo | Notas |
|---|---|---|
| `id` | `bigint` identidad | Orden global de inserción |
| `event_id` | `varchar(50)` único | El mismo `eventId` del aviso |
| `payment_id` | `varchar(50)` | Índice |
| `sequence` | `int` | Consecutivo por pago, desde 1. Único junto con `payment_id` |
| `event_type` | `varchar(50)` | p. ej. `payment.approved` |
| `payload` | `text` | JSON exacto que se firma y se envía |
| `status` | `varchar(20)` | `PENDING`, `DELIVERED` o `DEAD` |
| `attempts` | `int` | Intentos hechos |
| `next_attempt_at` | `timestamptz` | Cuándo puede intentarse de nuevo |
| `last_http_status` | `int` nulo | Código del último intento |
| `last_error` | `varchar(1000)` nulo | Error del último intento |
| `created_at` | `timestamptz` | |
| `delivered_at` | `timestamptz` nulo | |

Índice para el despachador: `(status, next_attempt_at)`.

### 3. Número de secuencia por pago y transiciones concurrentes

- Los casos de uso que cambian el estado (aprobar, rechazar, fallar, cancelar y reembolsar) cargan el pago con **bloqueo de fila** (`SELECT … FOR UPDATE`, `PESSIMISTIC_WRITE`).
  - Si dos transiciones del mismo pago llegan a la vez, la segunda espera a que la primera haga *commit*. Entonces ve el estado nuevo y la máquina de estados la rechaza como hoy (`InvalidStatusTransitionException` → 400, sin cambios en el contrato).
  - Sin este bloqueo, aprobar y rechazar podrían leer ambos `PENDING` y dejar en el *outbox* `PROCESSING, APPROVED, PROCESSING, DECLINED`.
- Con la fila bloqueada, `sequence = max(sequence del pago) + 1`, calculado dentro de la misma transacción, es seguro.
- La restricción única `(payment_id, sequence)` queda como respaldo. Si alguna vez se viola, responde el manejador genérico que ya existe para `DataIntegrityViolationException` (409).
- El cuerpo del aviso **agrega** el campo `sequence`. Los demás campos no cambian, así que TuEvento sigue funcionando sin tocarlo.

### 4. Despachador

- Es un componente `@Scheduled(fixedDelay)` que corre cada `WEBHOOK_DISPATCH_INTERVAL_MS` (por defecto 1000 ms) y procesa hasta `WEBHOOK_DISPATCH_BATCH_SIZE` filas (por defecto 50) por ciclo.
- **Elegibles:** filas `PENDING` con `next_attempt_at <= ahora` y **sin ningún aviso anterior del mismo pago que siga `PENDING`**. Un aviso `DEAD` no bloquea a los siguientes.
- **Orden:** las filas se procesan por `payment_id` y `sequence`. Si un aviso falla en un ciclo, los siguientes de ese pago se saltan hasta que se entregue.
- **Selección con reserva corta:** en una transacción breve, `SELECT … FOR UPDATE SKIP LOCKED` toma el lote y le pone a cada fila `next_attempt_at = ahora + 60 s`, a modo de reserva. Luego hace *commit*.
  - Los envíos HTTP se hacen **fuera de cualquier transacción**.
  - El resultado de cada fila se guarda después en otra transacción breve.
  - Si la pasarela muere a mitad de un lote, la reserva vence y esas filas se reintentan. Ninguna transacción queda abierta durante las llamadas HTTP.
  - Deja listo el camino si algún día hay más de una réplica (hoy sigue siendo una, por L-08).
- **Envío:** cada intento usa `WebhookDeliveryClient`, que ya firma, envía y registra en `webhook_delivery_logs`. El resultado se guarda en la fila:
  - **2xx:** `DELIVERED` y `delivered_at`.
  - **Otro código, error o *timeout*:** `attempts + 1`, último código y error, y `next_attempt_at = ahora + espera(attempts)`. Cuando se acaban las esperas, `DEAD`.
- **Esperas:** `WEBHOOK_RETRY_BACKOFF_MS` conserva su nombre y su formato (lista en milisegundos). El nuevo valor por defecto es `2000,10000,60000,300000,1800000,7200000,21600000,54000000` (2 s, 10 s, 1 min, 5 min, 30 min, 2 h, 6 h y 15 h): 9 intentos en total, durante unas 24 h.
- La hora sale de un `Clock` inyectado, para poder probarla.

### 5. Garantía de entrega

- **Al menos una vez.** Si la pasarela muere después de enviar y antes de marcar la fila, o si el cliente procesa el aviso pero responde después del *timeout*, el aviso se reenvía. El cliente debe deduplicar por `eventId`, y la documentación lo dirá así.
- El checkout ya no espera: aprobar, rechazar, fallar, cancelar y reembolsar solo escriben en la base.

### 6. Visibilidad y reenvío (API administrativa, con `X-Api-Key`)

- `GET /admin/webhooks?status=&paymentId=` lista los avisos del *outbox* con su estado, intentos, último código y fechas, ordenados del más reciente al más antiguo. Devuelve hasta 100 por defecto (`limit` lo ajusta, máximo 500).
- `POST /admin/webhooks/{eventId}/resend` vuelve a poner un aviso `DEAD` o `DELIVERED` en `PENDING`, con `attempts = 0` y `next_attempt_at = ahora`. Responde 202. Si el `eventId` no existe responde 404; si el aviso ya está `PENDING` responde 409.
  - El reenvío usa **el mismo `eventId`, la misma `sequence` y los mismos bytes**, como el "reenviar" de las pasarelas reales. Es una nueva entrega del mismo aviso, no un aviso nuevo.
  - Un cliente que ya lo procesó lo ignora por `eventId`. Uno que lo perdió lo aplica, y gracias a `sequence` sabe si es más viejo que lo que ya tiene.
  - El reenvío no respeta el orden con respecto a avisos posteriores que ya se entregaron. Es la excepción documentada a la regla de orden.

### 7. Bitácora

- `webhook_delivery_logs` agrega la columna `payment_id` (resuelve L-07).
- El cuerpo ya no hace falta en la bitácora, porque queda en `webhook_outbox`.

### 8. Lo que se elimina

- `WebhookRetryScheduler`, el `@Async` de los reintentos y el primer intento síncrono de `WebhookNotifierAdapter`.
- `@EnableAsync`, si nada más lo usa.

## Criterios de aceptación

1. Las pruebas automatizadas cubren:
   - El *outbox* (inserción, secuencia y guarda de unicidad).
   - El despachador: entrega, reintento con espera, paso a `DEAD`, orden por pago, un `DEAD` que no bloquea y lote máximo.
   - Los endpoints `/admin/webhooks`.
   - El contrato del aviso con `sequence`.

   Las pruebas actuales que dependen de los reintentos en memoria se reemplazan.
2. Se repiten las pruebas de caída del 2026-12-15 (la línea base y 7 escenarios de falla).
   - **Cómo se hacen:** la pasarela corre con `docker compose up -d` apuntando a un receptor de webhooks mínimo en el equipo anfitrión, que se puede apagar, poner a responder 500 en la primera petición o poner lento en una petición dada.
   - **Cómo se tumba la pasarela:** con `docker compose kill fake-payment-gateway`, que equivale a un corte sin apagado ordenado.
   - **Qué se observa:** cada escenario usa la acción *aprobar* del checkout. Se comparan los avisos que registra el receptor con el estado en `payments` y en `webhook_outbox`.
   - **El escenario "antes del *commit*":** en 1.0.0 se forzaba demorando la segunda petición en el receptor y matando la pasarela en medio. Con el *outbox* ya no hay ninguna llamada HTTP dentro de la transacción, así que esa ventana no se puede forzar con tiempos.
     - La atomicidad se cubre con una prueba automatizada: si la transacción del caso de uso revierte, no queda fila en `webhook_outbox`.
     - En la prueba de caída se repite el *kill* durante la aprobación y se comprueba que lo que recibe el receptor coincide con el estado guardado.

   Resultado esperado:

| Escenario | Resultado esperado |
|---|---|
| Línea base (todo arriba) | Llegan `PROCESSING` y `APPROVED`, en orden, con firma válida y `sequence` 1 y 2, en menos de 2 s |
| Backend caído más de 12 s | El aviso llega cuando el backend vuelve, dentro de la ventana de 24 h |
| Backend vuelve a los 5 s | Llegan `PROCESSING` y después `APPROVED`, en ese orden |
| Falla la primera petición | Llegan en orden; `APPROVED` espera a que se entregue `PROCESSING` |
| Backend lento | El checkout responde en menos de 1 s; puede haber duplicados con el mismo `eventId` |
| Pasarela reiniciada mientras reintenta | Al volver, retoma los avisos pendientes |
| Pasarela muerta antes del *commit* | Ni el pago ni el aviso quedan; el cliente no recibe nada y el pago sigue `PENDING` |
| El usuario vuelve y rechaza | El cliente recibe solo `PROCESSING` y `DECLINED`, coherente con la pasarela |

3. La versión pasa a **1.1.0**: el contrato solo agrega campos y endpoints.
4. Se actualizan:
   - Las docs **03** (endpoints nuevos), **04** (reintentos, orden, `sequence`, al menos una vez), **05** (tabla y columna nueva), **07** (variables nuevas y su valor por defecto) y **10** (L-13 resuelta, L-07 resuelta).
   - El índice de ADRs y el `CHANGELOG`.

## Consecuencias

- ➕ Ningún aviso se pierde por caídas del cliente (durante 24 h) ni de la pasarela.
- ➕ Ningún aviso describe un estado que no se guardó.
- ➕ Orden garantizado por pago y checkout sin esperas.
- ➕ Se puede ver y reenviar cualquier aviso desde la API administrativa.
- ➖ Más código y una tabla más que crece. Purgar los avisos entregados queda para después.
- ➖ El aviso llega hasta `WEBHOOK_DISPATCH_INTERVAL_MS` más tarde que antes (1 s por defecto).
- ➖ Siguen los duplicados en casos límite: es la garantía "al menos una vez", la misma de las pasarelas reales.
