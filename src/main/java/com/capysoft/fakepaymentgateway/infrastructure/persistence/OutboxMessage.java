package com.capysoft.fakepaymentgateway.infrastructure.persistence;

/**
 * Aviso del outbox listo para enviarse.
 */
public record OutboxMessage(long id, String eventId, String paymentId, int sequence,
                            String eventType, String payload, int attempts) {
}
