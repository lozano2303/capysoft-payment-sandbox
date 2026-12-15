package com.capysoft.fakepaymentgateway.application.usecase;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.capysoft.fakepaymentgateway.application.port.out.WebhookNotifierPort;
import com.capysoft.fakepaymentgateway.domain.event.PaymentStatusChanged;
import com.capysoft.fakepaymentgateway.domain.model.Payment;
import com.capysoft.fakepaymentgateway.domain.repository.PaymentRepository;

/**
 * Caso de uso para reembolsar un pago aprobado.
 * Transición válida: APPROVED → REFUNDED.
 * Cualquier otro estado origen lanza InvalidStatusTransitionException.
 */
@Service
public class RefundPaymentUseCase {
    private final PaymentRepository paymentRepository;
    private final WebhookNotifierPort webhookNotifier;

    public RefundPaymentUseCase(
        PaymentRepository paymentRepository,
        WebhookNotifierPort webhookNotifier
    ) {
        this.paymentRepository = paymentRepository;
        this.webhookNotifier = webhookNotifier;
    }

    @Transactional
    public void execute(String paymentId) {
        Payment payment = paymentRepository.findByPaymentIdForUpdate(paymentId)
            .orElseThrow(() -> new GetPaymentUseCase.PaymentNotFoundException(paymentId));

        // Dominio valida la transición: solo APPROVED → REFUNDED es válido.
        // Si el estado actual no es APPROVED lanza InvalidStatusTransitionException.
        PaymentStatusChanged refundedEvent = payment.refund();
        
        // IMPORTANTE: Persistir ANTES de notificar webhook
        // Si save() falla (ej. por constraint violation), la excepción aborta la transacción
        // y el webhook nunca se envía, manteniendo consistencia entre ambos sistemas
        paymentRepository.save(payment);
        
        // El aviso queda en el outbox dentro de esta misma transacción (ADR-007)
        webhookNotifier.notify(refundedEvent);
    }
}
