package com.capysoft.fakepaymentgateway.infrastructure.persistence;

import java.time.Instant;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Repositorio JPA del outbox de webhooks.
 */
public interface WebhookOutboxJpaRepository extends JpaRepository<WebhookOutboxEntity, Long> {

    /**
     * JPQL a propósito: con ids IDENTITY el INSERT se ejecuta en {@code save}, así que esta consulta ve los avisos
     * ya insertados en la misma transacción aunque no estén confirmados.
     */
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

    /** Filtros opcionales ({@code null} = sin filtro), del más reciente al más antiguo. */
    @Query("""
            select o from WebhookOutboxEntity o
            where (:status is null or o.status = :status)
              and (:paymentId is null or o.paymentId = :paymentId)
            order by o.id desc
            """)
    List<WebhookOutboxEntity> search(@Param("status") WebhookOutboxEntity.Status status,
                                     @Param("paymentId") String paymentId, Pageable pageable);

    /** Reencola solo si no está ya PENDING; devuelve las filas tocadas. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update WebhookOutboxEntity o
            set o.status = com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookOutboxEntity.Status.PENDING,
                o.attempts = 0, o.nextAttemptAt = :now,
                o.deliveredAt = null, o.lastHttpStatus = null, o.lastError = null
            where o.eventId = :eventId and o.status <> com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookOutboxEntity.Status.PENDING
            """)
    int reschedule(@Param("eventId") String eventId, @Param("now") Instant now);

    boolean existsByEventId(String eventId);
}
