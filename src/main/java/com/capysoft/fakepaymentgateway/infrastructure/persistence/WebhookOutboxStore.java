package com.capysoft.fakepaymentgateway.infrastructure.persistence;

import com.capysoft.fakepaymentgateway.application.dto.response.WebhookOutboxResponse;
import com.capysoft.fakepaymentgateway.application.port.out.WebhookOutboxPort;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Acceso al outbox de webhooks: inserta avisos, reclama los vencidos y guarda el resultado de cada envío.
 * La hora siempre llega como parámetro; nunca se usa now() de la base.
 */
@Component
public class WebhookOutboxStore implements WebhookOutboxPort {

    private static final int MAX_ERROR_LENGTH = 1000;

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

    /**
     * Toma hasta {@code limit} avisos listos y los aplaza {@code lease} a modo de reserva,
     * en la misma transacción. Si el proceso muere antes de marcarlos, la reserva vence y se reintentan.
     */
    @Transactional
    public List<OutboxMessage> claimDue(Instant now, int limit, Duration lease) {
        Instant reservedUntil = now.plus(lease);
        List<WebhookOutboxEntity> due = repository.lockDue(now, limit);
        due.forEach(entity -> entity.setNextAttemptAt(reservedUntil));
        return due.stream().map(WebhookOutboxStore::toMessage).toList();
    }

    @Transactional
    public void markDelivered(long id, int httpStatus, Instant now) {
        WebhookOutboxEntity entity = recordAttempt(id, httpStatus, null);
        entity.setStatus(WebhookOutboxEntity.Status.DELIVERED);
        entity.setDeliveredAt(now);
    }

    @Transactional
    public void markRetry(long id, Integer httpStatus, String error, Instant nextAttemptAt) {
        WebhookOutboxEntity entity = recordAttempt(id, httpStatus, error);
        entity.setNextAttemptAt(nextAttemptAt);
    }

    @Transactional
    public void markDead(long id, Integer httpStatus, String error) {
        WebhookOutboxEntity entity = recordAttempt(id, httpStatus, error);
        entity.setStatus(WebhookOutboxEntity.Status.DEAD);
    }

    @Override
    @Transactional(readOnly = true)
    public List<WebhookOutboxResponse> find(String status, String paymentId, int limit) {
        WebhookOutboxEntity.Status filter = status == null ? null : WebhookOutboxEntity.Status.valueOf(status);
        return repository.search(filter, paymentId, PageRequest.of(0, limit)).stream()
                .map(WebhookOutboxStore::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public ResendResult resend(String eventId, Instant now) {
        if (repository.reschedule(eventId, now) > 0) {
            return ResendResult.RESCHEDULED;
        }
        return repository.existsByEventId(eventId) ? ResendResult.ALREADY_PENDING : ResendResult.NOT_FOUND;
    }

    private static WebhookOutboxResponse toResponse(WebhookOutboxEntity e) {
        return new WebhookOutboxResponse(e.getEventId(), e.getPaymentId(), e.getSequence(), e.getEventType(),
                e.getStatus().name(), e.getAttempts(), e.getLastHttpStatus(), e.getLastError(),
                e.getNextAttemptAt(), e.getCreatedAt(), e.getDeliveredAt());
    }

    private WebhookOutboxEntity recordAttempt(long id, Integer httpStatus, String error) {
        WebhookOutboxEntity entity = repository.findById(id)
                .orElseThrow(() -> new IllegalStateException("Webhook outbox row not found: id=" + id));
        entity.setAttempts(entity.getAttempts() + 1);
        entity.setLastHttpStatus(httpStatus);
        entity.setLastError(truncate(error));
        return entity;
    }

    private static OutboxMessage toMessage(WebhookOutboxEntity entity) {
        return new OutboxMessage(entity.getId(), entity.getEventId(), entity.getPaymentId(),
                entity.getSequence(), entity.getEventType(), entity.getPayload(), entity.getAttempts());
    }

    private static String truncate(String message) {
        if (message == null || message.length() <= MAX_ERROR_LENGTH) {
            return message;
        }
        return message.substring(0, MAX_ERROR_LENGTH);
    }
}
