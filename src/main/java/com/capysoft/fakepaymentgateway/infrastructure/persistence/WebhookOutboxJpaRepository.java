package com.capysoft.fakepaymentgateway.infrastructure.persistence;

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
}
