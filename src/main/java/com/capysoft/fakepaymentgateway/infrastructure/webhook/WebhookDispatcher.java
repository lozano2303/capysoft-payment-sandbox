package com.capysoft.fakepaymentgateway.infrastructure.webhook;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.capysoft.fakepaymentgateway.infrastructure.persistence.OutboxMessage;
import com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookOutboxStore;

/**
 * Despachador del outbox de webhooks (ADR-007 §4): reclama los avisos vencidos, los envía
 * y guarda el resultado con reintentos persistentes.
 *
 * No es transaccional a propósito: cada operación del store abre su propia transacción
 * breve y las llamadas HTTP quedan fuera de toda transacción.
 */
@Component
public class WebhookDispatcher {
    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);

    /** Vueltas máximas por ejecución programada, para no acaparar el hilo del scheduler. */
    static final int MAX_ROUNDS = 10;

    private final WebhookOutboxStore store;
    private final WebhookDeliveryClient deliveryClient;
    private final Clock clock;
    private final long[] backoffMs;
    private final int batchSize;
    private final Duration lease;

    public WebhookDispatcher(
        WebhookOutboxStore store,
        WebhookDeliveryClient deliveryClient,
        Clock clock,
        @Value("${webhook.retry.backoff-ms:2000,10000,60000,300000,1800000,7200000,21600000,54000000}") long[] backoffMs,
        @Value("${webhook.dispatch.batch-size:50}") int batchSize,
        @Value("${webhook.dispatch.lease-ms:60000}") long leaseMs
    ) {
        this.store = store;
        this.deliveryClient = deliveryClient;
        this.clock = clock;
        this.backoffMs = backoffMs.clone();
        this.batchSize = batchSize;
        this.lease = Duration.ofMillis(leaseMs);
    }

    /**
     * Repite ciclos mientras el anterior haya entregado algo, hasta {@link #MAX_ROUNDS}.
     */
    @Scheduled(fixedDelayString = "${webhook.dispatch.interval-ms:1000}")
    public void dispatch() {
        for (int round = 0; round < MAX_ROUNDS; round++) {
            if (runCycle() == 0) {
                return;
            }
        }
    }

    /**
     * Reclama un lote, lo envía y guarda el resultado de cada aviso.
     * @return cuántos avisos se entregaron
     */
    public int runCycle() {
        List<OutboxMessage> batch = store.claimDue(clock.instant(), batchSize, lease);
        int delivered = 0;
        for (OutboxMessage message : batch) {
            int attempt = message.attempts() + 1;
            DeliveryResult result = deliveryClient.deliver(message, attempt);
            Instant now = clock.instant();

            if (result.delivered()) {
                store.markDelivered(message.id(), result.httpStatus(), now);
                delivered++;
                continue;
            }

            Instant next = nextAttemptAt(message.attempts(), now);
            if (next != null) {
                store.markRetry(message.id(), result.httpStatus(), result.error(), next);
            } else {
                store.markDead(message.id(), result.httpStatus(), result.error());
                log.error("Webhook marked DEAD after {} attempts: eventId={}, paymentId={}",
                    attempt, message.eventId(), message.paymentId());
            }
        }
        return delivered;
    }

    /**
     * Cuándo reintentar un aviso cuyo intento actual falló.
     *
     * @param attemptsMade intentos hechos antes del actual (la columna {@code attempts} al reclamarlo)
     * @return {@code now + backoff[attemptsMade]}, o null si ya no quedan esperas
     */
    Instant nextAttemptAt(int attemptsMade, Instant now) {
        if (attemptsMade < 0 || attemptsMade >= backoffMs.length) {
            return null;
        }
        return now.plusMillis(backoffMs[attemptsMade]);
    }
}
