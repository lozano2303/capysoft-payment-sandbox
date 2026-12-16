# 02 — Documento de arquitectura de software (SAD)

**Producto:** CapySoft Payment Sandbox (CPS) 1.2.0 · **Versión del documento:** 1.2 · **Fecha:** 2026-12-15

---

## 1. Objetivos y restricciones arquitectónicas

| Objetivo | Cómo se logra |
|---|---|
| Comportarse como una pasarela real desde el punto de vista del cliente | Contrato HTTP + webhooks firmados; ningún acoplamiento de código con el cliente |
| Reglas de negocio protegidas | Máquina de estados en el dominio, reforzada con `CHECK` en base de datos |
| Dominio independiente del framework | Arquitectura hexagonal: el paquete `domain` no importa Spring ni JPA |
| Despliegue trivial | Un solo JAR, un contenedor, configuración por variables de entorno |
| Facilidad de evolución | Puertos de salida (`PaymentRepository`, `WebhookNotifierPort`) intercambiables |

**Stack:** Java 21 · Spring Boot 3.5 (Web, Data JPA, Validation) · PostgreSQL 17 · Jackson · Lombok · HTML/CSS/JS sin dependencias para el checkout.

## 2. Vista de contexto (C4 nivel 1)

```mermaid
flowchart TB
    user["👤 Usuario final / Operador<br/><i>Navegador o WebView móvil</i>"]
    client["🖥️ Sistema cliente<br/><i>p. ej. backend TuEvento (Spring Boot)</i>"]
    cps["💳 CapySoft Payment Sandbox<br/><i>Pasarela de pagos sandbox</i>"]

    client -- "Crea / consulta / cancela / reembolsa pagos<br/>REST JSON" --> cps
    cps -- "Notifica cambios de estado<br/>Webhook HTTP POST + X-Signature" --> client
    user -- "Usa el checkout hospedado<br/>/pay.html?id=..." --> cps
    user -- "Compra en la aplicación" --> client
```

## 3. Vista de contenedores (C4 nivel 2)

```mermaid
flowchart TB
    subgraph cps [CapySoft Payment Sandbox]
        ui["Checkout hospedado<br/><i>pay.html — HTML/JS estático</i>"]
        api["API de la pasarela<br/><i>Spring Boot · puerto 4001</i>"]
        db[("Base de datos CPS<br/><i>PostgreSQL 17 · fake_gateway_db</i>")]
    end
    client["Sistema cliente"]
    browser["Navegador / WebView"]

    browser -- "GET /pay.html" --> api
    api -- "sirve recurso estático" --> ui
    ui -- "GET /public/payments/{id} (polling 3 s)<br/>POST /public/checkout/{id}/{acción}" --> api
    client -- "REST<br/>/admin con X-Api-Key" --> api
    api -- "JPA / JDBC" --> db
    api -- "Webhook" --> client
```

La base de datos es **exclusiva** de CPS: en el `docker-compose.yml` de este repositorio corre como el servicio `postgres-fake-gateway` (puerto host 5435), separada de la base del sistema cliente. Ver [ADR-001](adr/ADR-001-servicio-y-base-de-datos-independientes.md).

## 4. Vista de componentes (C4 nivel 3) — arquitectura hexagonal

```mermaid
flowchart LR
    subgraph interfaces [interfaces.rest — adaptadores de entrada]
        KEY{{AdminApiKeyInterceptor<br/>X-Api-Key}}
        PPC[PublicPaymentController<br/>/public/payments]
        CKC[CheckoutController<br/>/public/checkout]
        APC[AdminPaymentController<br/>/admin/payments]
        GEH[GlobalExceptionHandler]
    end
    subgraph application [application — casos de uso]
        UC1[CreatePaymentUseCase]
        UC2[GetPaymentUseCase]
        UC3[Approve / Decline / Fail<br/>PaymentUseCase]
        UC4[CancelPaymentUseCase]
        UC5[RefundPaymentUseCase]
        PORT[[WebhookNotifierPort]]
    end
    subgraph domain [domain — núcleo]
        PAY[Payment<br/>aggregate root]
        ST[PaymentStatus<br/>máquina de estados]
        MON[Money<br/>value object]
        EV[PaymentStatusChanged<br/>evento de dominio]
        REPO[[PaymentRepository]]
    end
    subgraph infrastructure [infrastructure — adaptadores de salida]
        PRA[PaymentRepositoryAdapter<br/>+ PaymentJpaRepository]
        WNA[OutboxWebhookNotifier<br/>escribe en el outbox]
        WOB[(webhook_outbox)]
        WDS[WebhookDispatcher<br/>@Scheduled]
        WDC[WebhookDeliveryClient<br/>HMAC + HTTP + bitácora]
        WDL[WebhookDeliveryLogRepository]
    end

    PPC --> UC1 & UC2
    CKC --> UC3 & UC4
    KEY --> APC
    APC --> UC2 & UC3 & UC4 & UC5
    UC1 & UC2 & UC3 & UC4 & UC5 --> PAY
    UC1 & UC2 & UC3 & UC4 & UC5 --> REPO
    UC3 & UC4 & UC5 --> PORT
    PAY --> ST & MON & EV
    PRA -. implementa .-> REPO
    WNA -. implementa .-> PORT
    WNA -- misma transacción --> WOB
    WDS -- lee y reserva --> WOB
    WDS -- cada intento --> WDC
    WDC --> WDL
```

### 4.1 Responsabilidades por capa

| Capa | Paquete | Responsabilidad | Depende de |
|---|---|---|---|
| Dominio | `domain.model`, `domain.event`, `domain.repository` | Reglas de negocio: creación del pago, transiciones válidas, valor monetario, evento de cambio de estado. Interfaz pura del repositorio. | Nada (solo JDK) |
| Aplicación | `application.usecase`, `application.dto`, `application.port.out` | Orquesta un caso de uso por clase: carga el agregado, invoca el dominio, persiste, notifica. Define el puerto de notificación. | Dominio |
| Infraestructura | `infrastructure.persistence`, `infrastructure.webhook`, `infrastructure.security` | JPA, *outbox* de webhooks y su despachador, firma HMAC, HTTP saliente, auditoría, API key de `/admin`. | Aplicación, dominio, Spring |
| Interfaces | `interfaces.rest` | Controladores REST, mapeo de excepciones a HTTP. | Aplicación |
| Configuración | `config.WebConfig`, `config.SchedulingConfig` | CORS, recursos estáticos y `RestTemplate` con *timeouts* (`WebConfig`); `Clock` inyectado y `@EnableScheduling` condicionado a `webhook.dispatch.enabled` (`SchedulingConfig`). | Spring |

### 4.2 Inventario de componentes

| Componente | Archivo | Descripción |
|---|---|---|
| `Payment` | `domain/model/Payment.java` | Agregado. `create()` genera `fake_<UUID>`, estado `PENDING` y un `webhookEventId`. Cada método de transición (`markAsProcessing`, `approve`, `decline`, `fail`, `cancel`, `refund`) valida, cambia estado, renueva `updatedAt` y `webhookEventId`, y devuelve un `PaymentStatusChanged`. |
| `PaymentStatus` | `domain/model/PaymentStatus.java` | Enum con `allowedTransitions()` por estado, `canTransitionTo()` e `isTerminal()`. |
| `Money` | `domain/model/Money.java` | Value object inmutable; rechaza montos negativos y monedas vacías; normaliza la moneda a mayúsculas. |
| `PaymentMethod` | `domain/model/PaymentMethod.java` | `QR`, `CARD`, `PSE`. |
| `PaymentStatusChanged` | `domain/event/PaymentStatusChanged.java` | Evento inmutable: `eventId`, `paymentId`, `status`, `money`, `timestamp`. |
| `PaymentRepository` | `domain/repository/PaymentRepository.java` | `save`, `findByPaymentId`, `existsByPaymentId`, `findAll`. |
| `WebhookNotifierPort` | `application/port/out/WebhookNotifierPort.java` | `notify(PaymentStatusChanged)`. |
| Casos de uso | `application/usecase/*.java` | Uno por operación; todos `@Transactional`. |
| `PaymentRepositoryAdapter` | `infrastructure/persistence/` | Traduce entre `Payment` y `PaymentEntity`. |
| `OutboxWebhookNotifier` | `infrastructure/webhook/` | Implementa el puerto: ya no envía nada; construye el cuerpo (con `sequence`) y lo inserta en `webhook_outbox` dentro de la transacción del caso de uso (`Propagation.MANDATORY`). |
| `WebhookDeliveryClient` | `infrastructure/webhook/` | Un intento de entrega: serializa `WebhookPayload`, firma, envía con `RestTemplate` (3 s / 5 s de *timeout*) y registra en la bitácora. Nunca lanza excepciones. |
| `WebhookDispatcher` | `infrastructure/webhook/` | Componente `@Scheduled(fixedDelay)`: toma un lote de avisos listos con reserva corta, envía cada uno fuera de cualquier transacción y guarda el resultado (`DELIVERED`, reprogramado con *backoff* o `DEAD`). Respeta el orden por pago. |
| `WebhookOutboxStore` | `infrastructure/persistence/` | Acceso a `webhook_outbox`: inserción con `sequence`, reserva del lote, resultado de cada intento, reenvío y consulta. |
| `AdminWebhookController` | `interfaces/rest/admin/` | `GET /admin/webhooks` y `POST /admin/webhooks/{eventId}/resend`. |
| `AdminApiKeyInterceptor` | `infrastructure/security/` | Interceptor de Spring MVC registrado en `/admin/**` que exige `X-Api-Key` (tiempo constante); se evalúa sobre la ruta normalizada que usa el enrutamiento, por lo que no se evade con `/%61dmin` ni `;matrix`. Deja pasar las preflight CORS. |
| `CheckoutController` | `interfaces/rest/public_api/` | Acciones del pagador: aprobar, rechazar, fallar, cancelar. Sin reembolso. |
| `GlobalExceptionHandler` | `interfaces/rest/` | 400 validación (con detalle por campo) / JSON inválido / transición inválida, 404, 405, 409, 415 y 500 con mensaje genérico. |
| `pay.html` | `src/main/resources/static/` | Checkout hospedado. |

## 5. Vista dinámica

### 5.1 Flujo completo de compra (caso TuEvento)

```mermaid
sequenceDiagram
    autonumber
    actor U as Usuario
    participant FE as Frontend cliente<br/>(web / móvil)
    participant BE as Backend cliente<br/>(TuEvento)
    participant CPS as CPS API
    participant CO as Checkout<br/>pay.html
    participant DB as BD CPS

    U->>FE: Confirmar compra
    FE->>BE: Iniciar pago
    BE->>CPS: POST /public/payments {externalReference, amount, currency, paymentMethod}
    CPS->>DB: INSERT payment (PENDING)
    CPS-->>BE: 201 {paymentId: "fake_…", status: PENDING}
    BE-->>FE: paymentId
    FE->>CO: Abrir popup / WebView /pay.html?id=fake_…
    CO->>CPS: GET /public/payments/{id}
    CPS-->>CO: datos del pago
    U->>CO: Clic "Aprobar"
    CO->>CPS: POST /public/checkout/{id}/approve
    CPS->>DB: UPDATE → PROCESSING + INSERT outbox (misma transacción)
    CPS->>DB: UPDATE → APPROVED + INSERT outbox (misma transacción)
    CPS-->>CO: 200
    loop Despachador (cada 1 s)
        CPS->>DB: Reservar avisos listos
        CPS->>BE: Webhook payment.processing y luego payment.approved (X-Signature)
        BE->>BE: Verificar firma, idempotencia por eventId, emitir boletas
        BE-->>CPS: 200
        CPS->>DB: Marcar DELIVERED
    end
    CO-->>FE: postMessage {type: GATEWAY_ACTION, action: approve}
    CO->>CO: window.close() tras una cuenta visible de 3 s
    FE->>BE: Consultar estado de la orden
    BE-->>FE: Pagada
```

### 5.2 Reembolso iniciado por el sistema cliente

```mermaid
sequenceDiagram
    participant BE as Backend cliente
    participant CPS as CPS API
    participant DB as BD CPS
    BE->>CPS: POST /admin/payments/{id}/refund (X-Api-Key)
    CPS->>CPS: Validar API key (401 si falla)
    CPS->>DB: SELECT payment
    alt estado = APPROVED
        CPS->>DB: UPDATE → REFUNDED + INSERT outbox
        Note over CPS,BE: el webhook payment.refunded sale después, desde el outbox
        CPS-->>BE: 200
    else otro estado
        CPS-->>BE: 400 Invalid status transition
    end
```

### 5.3 Entrega de webhook con reintentos

```mermaid
flowchart TD
    A[notify evento] --> B[INSERT en webhook_outbox<br/>misma transacción que el pago]
    B --> C[Despachador cada 1 s:<br/>reservar avisos PENDING listos<br/>sin un aviso anterior del mismo pago pendiente]
    C --> D[Enviar firmado<br/>fuera de toda transacción]
    D -->|2xx| OK[DELIVERED · registrar log]
    D -->|no-2xx o error| E[Registrar log · attempts + 1<br/>next_attempt_at = ahora + espera]
    E -->|quedan esperas| C
    E -->|se acabaron los 9 intentos| DEAD[DEAD · log ERROR]
    DEAD -. POST /admin/webhooks/id/resend .-> C
```

Detalles y limitaciones actuales en [04 — Webhooks](04-webhooks.md#6-respuesta-esperada-y-reintentos).

## 6. Vista de despliegue

```mermaid
flowchart LR
    subgraph host [Host Docker / nodo]
        subgraph net [red de Docker Compose]
            gw["contenedor fake-payment-gateway<br/>eclipse-temurin:21-jre-alpine<br/>:4001"]
            pg[("contenedor fake-gateway-postgres<br/>postgres:17-alpine<br/>:5432 (host 5435)")]
        end
    end
    be["Backend cliente<br/>host.docker.internal:8080"]
    gw -- JDBC --> pg
    gw -- webhook --> be
    be -- REST :4001 --> gw
```

Procedimiento completo en [07 — Despliegue y operación](07-despliegue-y-operacion.md).

## 7. Decisiones de arquitectura

| ADR | Decisión |
|---|---|
| [ADR-001](adr/ADR-001-servicio-y-base-de-datos-independientes.md) | Servicio y base de datos independientes del sistema cliente |
| [ADR-002](adr/ADR-002-maquina-de-estados-en-el-dominio.md) | Máquina de estados encapsulada en el dominio |
| [ADR-003](adr/ADR-003-webhooks-firmados-hmac.md) | Webhooks firmados con HMAC-SHA256 |
| [ADR-004](adr/ADR-004-checkout-hospedado.md) | Checkout hospedado servido por la propia pasarela |
| [ADR-005](adr/ADR-005-arquitectura-hexagonal.md) | Arquitectura hexagonal con puertos de salida |
| [ADR-006](adr/ADR-006-api-key-admin-y-checkout-publico.md) | API key en `/admin` y endpoints públicos dedicados para el checkout |
| [ADR-007](adr/ADR-007-outbox-de-webhooks.md) | *Outbox* de webhooks: entrega persistente, ordenada y desacoplada del checkout (modifica ADR-003) |

## 8. Atributos de calidad

| Atributo | Táctica |
|---|---|
| Integridad | Validación en tres niveles: Bean Validation en el DTO, invariantes en `Money`/`Payment`, `CHECK` y `UNIQUE` en la base de datos |
| Seguridad de mensajes | HMAC-SHA256 sobre el cuerpo exacto |
| Control de acceso | API key en `/admin/**`; checkout autorizado por posesión del `paymentId` |
| Disponibilidad | *Outbox* persistente: los avisos sobreviven a caídas del cliente (24 h) y de CPS; *timeouts* en el HTTP saliente |
| Verificabilidad | 81 pruebas automatizadas; las de integración usan PostgreSQL con Testcontainers |
| Idempotencia | `eventId` nuevo y único por transición; `sequence` consecutivo por pago |
| Trazabilidad | Bitácora de entregas + logs estructurados con `eventId` y número de intento |
| Modificabilidad | Puertos y adaptadores; un caso de uso por clase |
| Portabilidad | Imagen Docker multi-etapa; 12-factor |
