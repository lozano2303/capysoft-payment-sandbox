package com.capysoft.fakepaymentgateway.infrastructure.persistence;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Aviso de webhook pendiente de entrega (outbox transaccional, ADR-007).
 */
@Entity
@Table(name = "webhook_outbox",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_webhook_outbox_event_id", columnNames = "event_id"),
                @UniqueConstraint(name = "uk_webhook_outbox_payment_sequence", columnNames = {"payment_id", "sequence"})
        },
        indexes = @Index(name = "idx_webhook_outbox_status_next_attempt", columnList = "status, next_attempt_at"))
@Getter
@Setter
public class WebhookOutboxEntity {

    public enum Status { PENDING, DELIVERED, DEAD }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, length = 50)
    private String eventId;

    @Column(name = "payment_id", nullable = false, length = 50)
    private String paymentId;

    @Column(name = "sequence", nullable = false)
    private int sequence;

    @Column(name = "event_type", nullable = false, length = 50)
    private String eventType;

    @Column(name = "payload", nullable = false, columnDefinition = "text")
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private Status status;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at", nullable = false)
    private Instant nextAttemptAt;

    @Column(name = "last_http_status")
    private Integer lastHttpStatus;

    @Column(name = "last_error", length = 1000)
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;
}
