package com.capysoft.fakepaymentgateway.infrastructure.persistence;

import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Acceso al outbox de webhooks: inserta avisos y calcula la secuencia por pago.
 */
@Component
public class WebhookOutboxStore {

    private final WebhookOutboxJpaRepository repository;

    public WebhookOutboxStore(WebhookOutboxJpaRepository repository) {
        this.repository = repository;
    }

    public int nextSequence(String paymentId) {
        return repository.maxSequence(paymentId) + 1;
    }

    public void insert(String eventId, String paymentId, int sequence,
                       String eventType, String payload, Instant now) {
        WebhookOutboxEntity entity = new WebhookOutboxEntity();
        entity.setEventId(eventId);
        entity.setPaymentId(paymentId);
        entity.setSequence(sequence);
        entity.setEventType(eventType);
        entity.setPayload(payload);
        entity.setStatus(WebhookOutboxEntity.Status.PENDING);
        entity.setAttempts(0);
        entity.setNextAttemptAt(now);
        entity.setCreatedAt(now);
        repository.save(entity);
    }
}
