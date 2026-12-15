package com.capysoft.fakepaymentgateway.infrastructure.persistence;

import java.time.Instant;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Repositorio JPA del outbox de webhooks.
 */
public interface WebhookOutboxJpaRepository extends JpaRepository<WebhookOutboxEntity, Long> {

    /** JPQL a propósito: el auto-flush de Hibernate hace visible una inserción no confirmada de la misma transacción. */
    @Query("select coalesce(max(o.sequence), 0) from WebhookOutboxEntity o where o.paymentId = :paymentId")
    int maxSequence(@Param("paymentId") String paymentId);

    /**
     * Avisos vencidos cuyo pago no tiene uno anterior todavía pendiente (ADR-007 §4).
     * Bloquea las filas; las que ya tiene otra transacción se saltan.
     */
    @Query(value = """
            SELECT o.* FROM webhook_outbox o
            WHERE o.status = 'PENDING' AND o.next_attempt_at <= :now
              AND NOT EXISTS (SELECT 1 FROM webhook_outbox p
                              WHERE p.payment_id = o.payment_id AND p.sequence < o.sequence
                                AND p.status = 'PENDING')
            ORDER BY o.id
            LIMIT :limit
            FOR UPDATE OF o SKIP LOCKED
            """, nativeQuery = true)
    List<WebhookOutboxEntity> lockDue(@Param("now") Instant now, @Param("limit") int limit);
}
