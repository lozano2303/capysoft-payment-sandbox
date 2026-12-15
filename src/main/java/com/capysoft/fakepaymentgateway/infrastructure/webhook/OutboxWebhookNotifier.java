package com.capysoft.fakepaymentgateway.infrastructure.webhook;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.capysoft.fakepaymentgateway.application.port.out.WebhookNotifierPort;
import com.capysoft.fakepaymentgateway.domain.event.PaymentStatusChanged;
import com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookOutboxStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Registra el aviso en el outbox dentro de la transacción del pago (ADR-007 §1).
 * No envía nada: si la transacción revierte, el aviso desaparece con ella.
 * El JSON se construye una sola vez, así cada reintento envía los mismos bytes.
 */
@Component
public class OutboxWebhookNotifier implements WebhookNotifierPort {
    private final WebhookOutboxStore outboxStore;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OutboxWebhookNotifier(WebhookOutboxStore outboxStore, ObjectMapper objectMapper, Clock clock) {
        this.outboxStore = outboxStore;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * Exige la transacción del caso de uso, que ya tiene la fila del pago bloqueada:
     * por eso la secuencia max + 1 es segura (ADR-007 §3).
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void notify(PaymentStatusChanged event) {
        int sequence = outboxStore.nextSequence(event.paymentId());
        String eventType = "payment." + event.status().name().toLowerCase(Locale.ROOT);
        WebhookPayload payload = new WebhookPayload(
            event.eventId(),
            eventType,
            event.paymentId(),
            sequence,
            event.status().name(),
            event.money().getAmount(),
            event.money().getCurrency(),
            event.timestamp()
        );
        outboxStore.insert(event.eventId(), event.paymentId(), sequence, eventType,
            serialize(payload), Instant.now(clock));
    }

    private String serialize(WebhookPayload payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize webhook payload: " + payload.eventId(), e);
        }
    }
}
