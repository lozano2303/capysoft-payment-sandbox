# CapySoft Payment Sandbox

Pasarela de pagos *sandbox* desarrollada por **CapySoft**. Reproduce el ciclo de vida completo de una transacción (creación, checkout hospedado, aprobación, rechazo, falla, cancelación y reembolso) con persistencia propia y webhooks firmados con HMAC-SHA256, para que los sistemas cliente se integren y prueben sus cobros sin depender de un proveedor externo ni mover dinero real.

> Artefacto: `com.capysoft:fake-payment-gateway:1.1.0` — "fake" se refiere al dinero, no al software.

Nació dentro de la plataforma [TuEvento](https://github.com/lozano2303/TuEvento) y desde la versión 1.0.0 vive en este repositorio propio, con su historial completo. Cualquier sistema que hable HTTP la puede usar; TuEvento sigue siendo su integración de referencia.

## Inicio rápido

Requisitos: Docker con Docker Compose.

```bash
docker compose up -d

curl -X POST http://localhost:4001/public/payments -H "Content-Type: application/json" \
  -d '{"externalReference":"DEMO-1","amount":50000,"currency":"COP","paymentMethod":"CARD"}'

# abrir en el navegador el checkout del paymentId devuelto
http://localhost:4001/pay.html?id=fake_...
```

Los valores por defecto de `docker-compose.yml` sirven solo para desarrollo. Para cambiarlos, copie `.env.example` a `.env`; lo más común es ajustar:

| Variable | Para qué |
|---|---|
| `PAYMENT_CALLBACK_URL` | Endpoint de su sistema que recibe los webhooks (por defecto `http://host.docker.internal:8080/api/v1/webhooks/payment`) |
| `WEBHOOK_SECRET` | Secreto HMAC compartido con su sistema |
| `ADMIN_API_KEY` | API key de `/admin/**` (cabecera `X-Api-Key`), mínimo 16 caracteres |

Lista completa en [07 — Despliegue y operación](docs/07-despliegue-y-operacion.md#2-variables-de-entorno).

### Sin Docker

Requisitos: Java 21 y una base PostgreSQL 17.

```bash
docker compose up -d postgres-fake-gateway   # o su propio PostgreSQL
export POSTGRES_PORT=5435 ADMIN_API_KEY=dev-admin-key-change-in-production
./mvnw spring-boot:run
```

## Características

- API REST para crear, consultar, cancelar y reembolsar pagos.
- Checkout hospedado para web (popup) y móvil (WebView), con actualización automática del estado.
- Máquina de estados con reglas de dominio: las transiciones inválidas se rechazan.
- Webhooks firmados (`X-Signature`), con `eventId` para idempotencia, reintentos persistentes durante 24 h, en orden por pago, con *timeouts* y bitácora de auditoría.
- Superficie administrativa protegida con API key (`X-Api-Key`); checkout con endpoints públicos propios.
- Errores de cliente con códigos 4xx y detalle por campo.
- 81 pruebas automatizadas: `./mvnw test` (las de integración usan Testcontainers y necesitan Docker en marcha).
- Base PostgreSQL dedicada; configuración 100 % por variables de entorno; imagen Docker multi-etapa.

## Stack

Java 21 · Spring Boot 3.5 · Spring Data JPA · PostgreSQL 17 · arquitectura hexagonal.

## Documentación

Toda la documentación del producto está en [`docs/`](docs/README.md): visión y alcance, SRS, arquitectura, referencia de la API, webhooks, modelo de datos, guía de integración, despliegue, plan de pruebas, seguridad, hoja de ruta, glosario y ADRs.

## Cambios

Ver [`CHANGELOG.md`](CHANGELOG.md).

## Licencia

[MIT](LICENSE) © 2026 Cristofer David Lozano Contreras.
