package com.capysoft.fakepaymentgateway.application.dto.response;

import java.time.Instant;

/**
 * Vista administrativa de un aviso del outbox de webhooks (sin el cuerpo del mensaje).
 */
public record WebhookOutboxResponse(
    String eventId,
    String paymentId,
    int sequence,
    String eventType,
    String status,
    int attempts,
    Integer lastHttpStatus,
    String lastError,
    Instant nextAttemptAt,
    Instant createdAt,
    Instant deliveredAt
) {
}
