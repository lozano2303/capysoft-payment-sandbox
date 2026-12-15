package com.capysoft.fakepaymentgateway.application.port.out;

import com.capysoft.fakepaymentgateway.application.dto.response.WebhookOutboxResponse;

import java.time.Instant;
import java.util.List;

/**
 * Consulta y reenvío de avisos del outbox de webhooks (ADR-007 §6).
 */
public interface WebhookOutboxPort {

    enum ResendResult { RESCHEDULED, NOT_FOUND, ALREADY_PENDING }

    /** Lista del más reciente al más antiguo; {@code null} en un filtro significa sin filtro. */
    List<WebhookOutboxResponse> find(String status, String paymentId, int limit);

    /**
     * Vuelve a poner el aviso en PENDING con 0 intentos y {@code next_attempt_at = now},
     * conservando eventId, sequence y payload.
     */
    ResendResult resend(String eventId, Instant now);
}
