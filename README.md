# CapySoft Payment Sandbox

Pasarela de pagos *sandbox* desarrollada por **CapySoft**. Reproduce el ciclo de vida completo de una transacción (creación, checkout hospedado, aprobación, rechazo, falla, cancelación y reembolso) con persistencia propia y webhooks firmados con HMAC-SHA256, para que los sistemas cliente se integren y prueben sus cobros sin depender de un proveedor externo ni mover dinero real.

> Artefacto: `com.capysoft:fake-payment-gateway:1.2.0` — "fake" se refiere al dinero, no al software.

Nació dentro de la plataforma [TuEvento](https://github.com/lozano2303/TuEvento) y desde la versión 1.0.0 vive en este repositorio propio, con su historial completo. Cualquier sistema que hable HTTP la puede usar; TuEvento sigue siendo su integración de referencia.

## Inicio rápido

Requisitos: Docker con Docker Compose.

```bash
docker compose up -d     # pasarela en :4001 y su PostgreSQL en :5435

curl -X POST http://localhost:4001/public/payments -H "Content-Type: application/json" \
  -d '{"externalReference":"DEMO-1","amount":50000,"currency":"COP","paymentMethod":"CARD"}'
```

Abra en el navegador `http://localhost:4001/pay.html?id=<paymentId devuelto>` y elija cómo termina el pago. Así ya funciona sola; para que avise a su sistema, siga la sección siguiente.

### Imagen publicada

No hace falta clonar el repositorio: la imagen está en GitHub Container Registry como `ghcr.io/lozano2303/capysoft-payment-sandbox`.

| Etiqueta | Qué trae |
|---|---|
| `1.2.0` | Exactamente esa versión |
| `1.2` | La última corrección de la 1.2 (recomendada) |
| `latest` | La última versión publicada |
| `edge` | Lo último de `main`, sin versión; solo para probar |

Para agregarla al `docker-compose.yml` de su sistema:

```yaml
services:
  payment-sandbox-db:
    image: postgres:17-alpine
    environment:
      POSTGRES_DB: fake_gateway_db
      POSTGRES_USER: postgres
      POSTGRES_PASSWORD: postgres
    volumes:
      - payment_sandbox_data:/var/lib/postgresql/data

  payment-sandbox:
    image: ghcr.io/lozano2303/capysoft-payment-sandbox:1.2
    ports:
      - "4001:4001"
    environment:
      POSTGRES_HOST: payment-sandbox-db
      POSTGRES_PORT: "5432"
      POSTGRES_DB: fake_gateway_db
      POSTGRES_USER: postgres
      POSTGRES_PASSWORD: postgres
      PAYMENT_CALLBACK_URL: http://su-backend:8080/ruta/de/webhooks
      WEBHOOK_SECRET: ${WEBHOOK_SECRET}
      ADMIN_API_KEY: ${PAYMENT_GATEWAY_API_KEY}
    depends_on:
      - payment-sandbox-db

volumes:
  payment_sandbox_data:
```

Así su backend la alcanza en `http://payment-sandbox:4001` y ella a su backend por el nombre de su servicio.

## Cómo se conecta con su sistema

La pasarela corre en su propio contenedor, con su propia base de datos, y su sistema habla con ella solo por HTTP:

```mermaid
sequenceDiagram
    participant F as Su frontend
    participant B as Su backend
    participant P as Pasarela (:4001)
    B->>P: POST /public/payments
    P-->>B: paymentId (PENDING)
    B-->>F: paymentId
    F->>P: abre /pay.html?id=paymentId (popup o WebView)
    Note over P: el usuario elige Aprobar, Rechazar, Fallar o Cancelar
    P-->>F: postMessage GATEWAY_ACTION (solo una pista para refrescar)
    P->>B: POST webhook firmado (X-Signature)
    B-->>P: 200
    B->>P: GET /public/payments/{id} (opcional, para conciliar)
    B->>P: POST /admin/payments/{id}/refund con X-Api-Key (opcional)
```

1. **Su backend crea el pago** con `POST {URL de la pasarela}/public/payments` y guarda el `paymentId` junto a su orden.
2. **Su frontend lleva al usuario al checkout**: `{URL de la pasarela}/pay.html?id={paymentId}`, en un popup en web o en un WebView en móvil.
3. **La pasarela avisa a su backend** con un `POST` a `PAYMENT_CALLBACK_URL`, firmado con `WEBHOOK_SECRET` en la cabecera `X-Signature`. Su backend verifica la firma, descarta repetidos por `eventId` y responde 2xx. Si no responde, la pasarela reintenta hasta 9 veces en unas 24 h.
4. **Cancelar o reembolsar** es cosa de su backend: `POST /admin/payments/{id}/cancel` o `/refund` con la cabecera `X-Api-Key`.

### Qué va en cada `.env`

Hay tres valores que **deben coincidir** entre la pasarela y su sistema:

| Pasarela (`.env` de este repo) | Su backend (`.env` del sistema cliente) | Qué es |
|---|---|---|
| `WEBHOOK_SECRET` | El mismo secreto, para verificar `X-Signature` (en TuEvento: `WEBHOOK_SECRET`) | Secreto HMAC compartido. Use una cadena larga y aleatoria |
| `ADMIN_API_KEY` | La misma clave, que envía en `X-Api-Key` (en TuEvento: `FAKE_GATEWAY_API_KEY`) | Llave de `/admin/**`, mínimo 16 caracteres; sin ella la pasarela no arranca |
| `PAYMENT_CALLBACK_URL` | La ruta de su controlador de webhooks (en TuEvento: `/api/v1/webhooks/payment`) | A dónde llegan los avisos |

Y cada lado necesita saber dónde está el otro:

| Dónde | Variable | Valor |
|---|---|---|
| Su backend | URL de la pasarela (en TuEvento: `FAKE_GATEWAY_URL`) | `http://localhost:4001` si su backend corre en su equipo |
| Su frontend | URL pública de la pasarela, para abrir el checkout (en TuEvento: `VITE_GATEWAY_URL`) | La que alcanza el navegador o el teléfono del usuario |
| Pasarela | `PAYMENT_CALLBACK_URL` | La que alcanza el contenedor de la pasarela (ver la tabla siguiente) |

Ejemplo, con su backend en el puerto 8080 de su equipo:

```dotenv
# .env de la pasarela (este repo)
PAYMENT_CALLBACK_URL=http://host.docker.internal:8080/api/v1/webhooks/payment
WEBHOOK_SECRET=pon-aqui-un-secreto-largo-y-aleatorio
ADMIN_API_KEY=pon-aqui-una-llave-de-al-menos-16

# .env de su backend (los nombres los decide su sistema)
PAYMENT_GATEWAY_URL=http://localhost:4001
WEBHOOK_SECRET=pon-aqui-un-secreto-largo-y-aleatorio
PAYMENT_GATEWAY_API_KEY=pon-aqui-una-llave-de-al-menos-16
```

### Qué URL usar según dónde corre cada cosa

| Su backend corre… | `PAYMENT_CALLBACK_URL` (pasarela → backend) | URL de la pasarela (backend → pasarela) |
|---|---|---|
| En su equipo (IDE, `mvn`, `npm`) | `http://host.docker.internal:<puerto>/<ruta>` | `http://localhost:4001` |
| En otro Docker Compose de su equipo | `http://host.docker.internal:<puerto publicado>/<ruta>` | `http://host.docker.internal:4001` |
| En el mismo Compose que la pasarela | `http://<servicio del backend>:<puerto>/<ruta>` | `http://fake-payment-gateway:4001` |
| En un servidor | La URL interna o pública del backend | La URL interna o pública de la pasarela |

Para probar desde un **teléfono** (Expo, WebView), el frontend debe abrir el checkout con la IP de su equipo en la red local, por ejemplo `http://192.168.1.8:4001/pay.html?id=...`: en el teléfono, `localhost` es el propio teléfono. El checkout usa su propio origen para llamar a la API, así que no necesita nada más.

Para revisar que todo quedó bien conectado, pague un pedido de prueba y mire los avisos:

```bash
curl -H "X-Api-Key: $ADMIN_API_KEY" "http://localhost:4001/admin/webhooks?limit=5"
```

`DELIVERED` significa que su backend respondió 2xx. Si ve `PENDING` con `lastError` lleno, la pasarela no llega a `PAYMENT_CALLBACK_URL` o su backend rechaza la firma.

La guía completa, con código de verificación de la firma en Java, Node.js y Python, está en [06 — Guía de integración](docs/06-guia-de-integracion.md). Todas las variables, en [07 — Despliegue y operación](docs/07-despliegue-y-operacion.md#2-variables-de-entorno).

### Sin Docker

Requisitos: Java 21 y una base PostgreSQL 17.

```bash
docker compose up -d postgres-fake-gateway   # o su propio PostgreSQL
export POSTGRES_PORT=5435 ADMIN_API_KEY=dev-admin-key-change-in-production
./mvnw spring-boot:run
```

En este caso la pasarela corre en su equipo: use `http://localhost:<puerto>/<ruta>` en `PAYMENT_CALLBACK_URL`.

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
