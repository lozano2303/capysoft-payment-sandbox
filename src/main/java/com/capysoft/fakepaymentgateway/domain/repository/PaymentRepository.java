package com.capysoft.fakepaymentgateway.domain.repository;

import com.capysoft.fakepaymentgateway.domain.model.Payment;

import java.util.List;
import java.util.Optional;

/**
 * Interfaz pura del dominio para persistencia de pagos.
 * Las implementaciones de infraestructura deben adaptar JPA a este contrato.
 */
public interface PaymentRepository {
    Payment save(Payment payment);
    Optional<Payment> findByPaymentId(String paymentId);

    /**
     * Carga el pago bloqueando su fila hasta el fin de la transacción.
     * Lo usan las transiciones de estado para que dos no corran a la vez sobre el mismo pago.
     */
    Optional<Payment> findByPaymentIdForUpdate(String paymentId);
    boolean existsByPaymentId(String paymentId);
    List<Payment> findAll();
}
