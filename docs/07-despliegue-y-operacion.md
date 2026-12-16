# 07 — Despliegue y operación

**Producto:** CapySoft Payment Sandbox (CPS) 1.2.0 · **Versión del documento:** 1.3 · **Fecha:** 2026-12-15

---

## 1. Requisitos

| Recurso | Mínimo recomendado |
|---|---|
| CPU | 0,25 vCPU |
| Memoria | 512 MiB para la JVM |
| PostgreSQL | 17 (base dedicada, p. ej. `fake_gateway_db`) |
| Puertos | 4001/TCP entrante (configurable); salida HTTP hacia la URL de webhook |

## 2. Variables de entorno

| Variable | Obligatoria | Por defecto | Descripción |
|---|---|---|---|
| `FAKE_GATEWAY_PORT` | No | `4001` | Puerto HTTP |
| `POSTGRES_HOST` | No | `localhost` | Host de PostgreSQL |
| `POSTGRES_PORT` | No | `5432` | Puerto de PostgreSQL |
| `POSTGRES_DB` | No | `fake_gateway_db` | Base de datos |
| `POSTGRES_USER` | No | `postgres` | Usuario |
| `POSTGRES_PASSWORD` | Sí en entornos compartidos | `postgres` | Contraseña |
| `PAYMENT_CALLBACK_URL` | Sí | `http://localhost:8080/api/v1/webhooks/payment` | Destino de los webhooks |
| `WEBHOOK_SECRET` | Sí | `default-secret-change-in-production` | Secreto HMAC; **nunca** use el valor por defecto fuera de local |
| `ADMIN_API_KEY` | **Sí** | — (sin valor por defecto) | API key de `/admin/**` (cabecera `X-Api-Key`), mínimo 16 caracteres. Si falta, está vacía o es más corta, CPS no arranca. La clave de desarrollo `dev-admin-key-change-in-production` (usada por `docker-compose.yml`) produce una advertencia en el log |
| `WEBHOOK_CONNECT_TIMEOUT_MS` | No | `3000` | *Timeout* de conexión de cada intento de webhook |
| `WEBHOOK_READ_TIMEOUT_MS` | No | `5000` | *Timeout* de lectura de cada intento de webhook |
| `WEBHOOK_RETRY_BACKOFF_MS` | No | `2000,10000,60000,300000,1800000,7200000,21600000,54000000` | Esperas antes de cada reintento; intentos totales = elementos + 1 (9 intentos, unas 24 h) |
| `WEBHOOK_DISPATCH_ENABLED` | No | `true` | Enciende el despachador del *outbox*; las pruebas de integración lo apagan |
| `WEBHOOK_DISPATCH_INTERVAL_MS` | No | `1000` | Cada cuántos ms revisa el *outbox*; es también el retraso típico máximo de un aviso |
| `WEBHOOK_DISPATCH_BATCH_SIZE` | No | `50` | Avisos máximos por ciclo |
| `WEBHOOK_DISPATCH_LEASE_MS` | No | `60000` | Reserva de un aviso tomado; si CPS muere a mitad de un lote, al vencer se reintenta |
| `LOG_LEVEL` | No | `INFO` | Nivel de log de `com.capysoft.fakepaymentgateway` y `org.springframework.web` |
| `SHOW_SQL` | No | `false` | Muestra SQL generado por Hibernate |

Plantilla: [`.env.example`](../.env.example). El archivo `.env` está en `.gitignore`.

## 3. Ejecución local sin Docker

Desde la raíz de este repositorio, con un PostgreSQL disponible (por ejemplo `docker compose up -d postgres-fake-gateway`, que queda en `localhost:5435`):

```bash
cp .env.example .env            # ajuste valores
# exporte las variables (o use su IDE); ADMIN_API_KEY es obligatoria, p. ej.:
# export ADMIN_API_KEY=dev-admin-key-change-in-production
./mvnw spring-boot:run

# pruebas automatizadas (las de integración usan Testcontainers: Docker debe estar en marcha)
./mvnw test
```

## 4. Imagen Docker

`Dockerfile` multi-etapa:

1. **builder** — `eclipse-temurin:21-jdk-alpine` + Maven: `mvn clean package -DskipTests`.
2. **runtime** — `eclipse-temurin:21-jre-alpine` con solo `app.jar`; expone 4001.

```bash
docker build -t capysoft/payment-sandbox:1.2.0 .
docker run -d --name cps -p 4001:4001 \
  -e POSTGRES_HOST=host.docker.internal -e POSTGRES_PORT=5435 \
  -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD=*** \
  -e PAYMENT_CALLBACK_URL=http://host.docker.internal:8080/api/v1/webhooks/payment \
  -e WEBHOOK_SECRET=*** \
  -e ADMIN_API_KEY=*** \
  capysoft/payment-sandbox:1.2.0
```

La imagen ya construida se publica en GitHub Container Registry como `ghcr.io/lozano2303/capysoft-payment-sandbox` desde el CI:

| Evento | Etiquetas |
|---|---|
| Etiqueta `vX.Y.Z` | `X.Y.Z`, `X.Y` y `latest` |
| Push a `main` | `edge` y `sha-<commit>` |
| Ejecución manual del workflow con una etiqueta existente | Las mismas que la etiqueta |

```bash
docker pull ghcr.io/lozano2303/capysoft-payment-sandbox:1.2
```

## 5. Docker Compose

Servicios en el `docker-compose.yml` de este repositorio (proyecto `capysoft-payment-sandbox`):

| Servicio | Imagen | Puerto host | Notas |
|---|---|---|---|
| `postgres-fake-gateway` | `postgres:17-alpine` | 5435 | Volumen `postgres_fake_gateway_data`; *healthcheck* con `pg_isready` |
| `fake-payment-gateway` | build de `.` | 4001 | Espera a que la base esté sana. Toma `PAYMENT_CALLBACK_URL`, `WEBHOOK_SECRET`, `ADMIN_API_KEY` y las credenciales de la base del `.env`; sin `.env` usa valores de desarrollo (webhook a `http://host.docker.internal:8080/api/v1/webhooks/payment`) |

```bash
docker compose up -d
docker compose logs -f fake-payment-gateway
```

Un sistema cliente que tenga su propio Compose (como TuEvento) puede seguir declarando estos servicios en el suyo, construyendo desde una copia de este repositorio o usando una imagen publicada. Lo importante es que `ADMIN_API_KEY` y `WEBHOOK_SECRET` coincidan con los valores que usa el cliente.

## 6. Nube

- **Render / PaaS:** desplegar como *Web Service* Docker apuntando al `Dockerfile` de la raíz de este repositorio, con una base PostgreSQL administrada y las variables de la sección 2. El backend cliente apunta su `FAKE_GATEWAY_URL` a la URL pública asignada (en el plan de TuEvento: `https://tuevento-fake-gateway.onrender.com`) y configura `FAKE_GATEWAY_API_KEY` con el mismo valor que `ADMIN_API_KEY`.
- **Kubernetes:** un `Deployment` con 1 réplica, un `Service` ClusterIP en 4001, `Secret` para `POSTGRES_PASSWORD`, `WEBHOOK_SECRET` y `ADMIN_API_KEY`, y `ConfigMap` para el resto. `/admin/**` queda protegido por API key; como defensa en profundidad se puede exponer por `Ingress` solo `/pay.html` y `/public/**` (ver [09](09-seguridad.md)).

> Mantenga **una sola réplica** en la 1.2.0: no hay control de concurrencia optimista sobre los pagos (L-08).

## 7. Verificación tras el despliegue (smoke test)

```bash
BASE=https://<host-cps>
curl -fsS "$BASE/pay.html" > /dev/null && echo "checkout OK"
curl -fsS -X POST "$BASE/public/payments" -H "Content-Type: application/json" \
  -d '{"externalReference":"SMOKE","amount":1000,"currency":"COP","paymentMethod":"QR"}'
```

Luego apruebe el pago (`POST $BASE/public/checkout/{id}/approve`) y confirme en los logs `Webhook delivered successfully` (llega hasta `WEBHOOK_DISPATCH_INTERVAL_MS` después de aprobar). `GET $BASE/admin/webhooks` con la API key muestra el aviso como `DELIVERED`. Verifique también que `curl -i $BASE/admin/payments` sin cabecera devuelve `401`.

## 8. Observabilidad

| Fuente | Qué buscar |
|---|---|
| Log de aplicación | `Webhook delivered successfully: eventId=…, attempt=…` · `Webhook returned non-2xx status` · `Webhook delivery failed` · `Webhook marked DEAD after N attempts` · `Rejected admin request without valid API key` · `ADMIN_API_KEY is using the development default` |
| `webhook_outbox` | Avisos `PENDING` con `next_attempt_at` en el pasado (el despachador no avanza) y avisos `DEAD` |
| `webhook_delivery_logs` | Intentos con `http_status` nulo o distinto de 2xx |
| `payments` | Distribución de estados; pagos `PENDING` antiguos |

Consultas útiles:

```sql
-- Pagos por estado
SELECT status, count(*) FROM payments GROUP BY status;

-- Avisos por estado
SELECT status, count(*) FROM webhook_outbox GROUP BY status;

-- Avisos que no se entregaron
SELECT payment_id, sequence, event_type, status, attempts, last_http_status, next_attempt_at
FROM webhook_outbox
WHERE status <> 'DELIVERED'
ORDER BY id;
```

## 9. Respaldo y retención

Los datos de CPS son de prueba. Se recomienda no respaldarlos y purgar periódicamente:

```sql
DELETE FROM webhook_delivery_logs WHERE sent_at < now() - interval '30 days';
DELETE FROM webhook_outbox WHERE status = 'DELIVERED' AND delivered_at < now() - interval '30 days';
DELETE FROM payments WHERE updated_at < now() - interval '90 days';
```

## 10. Solución de problemas

| Síntoma | Causa probable | Acción |
|---|---|---|
| CPS no arranca: `Connection refused` a Postgres | Base de datos no lista o host/puerto incorrectos | Verifique `POSTGRES_HOST`/`PORT`; dentro de Compose use `postgres-fake-gateway:5432` |
| El cliente responde 401 a los webhooks | Secretos distintos, o el cliente firma un JSON re-serializado | Igualar `WEBHOOK_SECRET`; firmar el cuerpo crudo |
| Webhooks con `Connection refused` | `PAYMENT_CALLBACK_URL` apunta a `localhost` desde dentro del contenedor | Use `host.docker.internal` o el nombre del servicio |
| Los avisos no llegan o llegan tarde | El receptor está caído o lento: el aviso espera su siguiente reintento (hasta 15 h entre los últimos) | Revise `GET /admin/webhooks?status=PENDING`; al recuperar el receptor, los pendientes llegan solos. Los `DEAD` se reenvían con `POST /admin/webhooks/{eventId}/resend` |
| El backend recibe 401 al cancelar o reembolsar | `FAKE_GATEWAY_API_KEY` del backend distinta de `ADMIN_API_KEY` de CPS | Igualar ambos valores |
| CPS no arranca: `Could not resolve placeholder 'ADMIN_API_KEY'` | Variable no definida | Definir `ADMIN_API_KEY` |
| CPS no arranca: `ADMIN_API_KEY ... must not be blank` o `must be at least 16 characters` | Variable vacía o demasiado corta | Usar un valor aleatorio, p. ej. `openssl rand -hex 32` |
| Error `violates check constraint "payments_status_check"` al reembolsar | Base creada antes de existir `REFUNDED` | Recrear el `CHECK` ([05 §4](05-modelo-de-datos.md#4-gestión-del-esquema)) |
| El checkout en el teléfono no carga | Se usó `localhost` en la URL | Usar la IP LAN del equipo que ejecuta CPS |
