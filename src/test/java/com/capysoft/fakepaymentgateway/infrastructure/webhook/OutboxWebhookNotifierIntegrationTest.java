package com.capysoft.fakepaymentgateway.infrastructure.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.capysoft.fakepaymentgateway.application.dto.request.CreatePaymentRequest;
import com.capysoft.fakepaymentgateway.application.port.out.WebhookNotifierPort;
import com.capysoft.fakepaymentgateway.application.usecase.ApprovePaymentUseCase;
import com.capysoft.fakepaymentgateway.application.usecase.CreatePaymentUseCase;
import com.capysoft.fakepaymentgateway.application.usecase.DeclinePaymentUseCase;
import com.capysoft.fakepaymentgateway.domain.event.PaymentStatusChanged;
import com.capysoft.fakepaymentgateway.domain.model.InvalidStatusTransitionException;
import com.capysoft.fakepaymentgateway.domain.model.Money;
import com.capysoft.fakepaymentgateway.domain.model.PaymentMethod;
import com.capysoft.fakepaymentgateway.domain.model.PaymentStatus;
import com.capysoft.fakepaymentgateway.domain.repository.PaymentRepository;
import com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookOutboxEntity;
import com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookOutboxJpaRepository;
import com.capysoft.fakepaymentgateway.support.PostgresIntegrationTest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * El aviso se registra en el outbox dentro de la transacción del pago (ADR-007 §1 y §3).
 * Sin transacción gestionada por la prueba: cada caso de uso confirma o revierte la suya.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
    "gateway.admin.api-key=test-admin-key-0123456789",
    "webhook.dispatch.enabled=false"
})
class OutboxWebhookNotifierIntegrationTest extends PostgresIntegrationTest {

    @Autowired private CreatePaymentUseCase createPaymentUseCase;
    @Autowired private ApprovePaymentUseCase approvePaymentUseCase;
    @Autowired private DeclinePaymentUseCase declinePaymentUseCase;
    @Autowired private WebhookNotifierPort notifier;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private WebhookOutboxJpaRepository outboxRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private ObjectMapper objectMapper;

    private String crearPago() {
        return createPaymentUseCase.execute(
            new CreatePaymentRequest("ORDER-IT", new BigDecimal("50000"), "COP", PaymentMethod.PSE)
        ).paymentId();
    }

    private List<WebhookOutboxEntity> filasDe(String paymentId) {
        return outboxRepository.findAll().stream()
            .filter(fila -> fila.getPaymentId().equals(paymentId))
            .sorted(Comparator.comparingInt(WebhookOutboxEntity::getSequence))
            .toList();
    }

    @Test
    void aprobarDejaDosAvisosEnOrdenConSecuencia() throws Exception {
        String paymentId = crearPago();

        approvePaymentUseCase.execute(paymentId);

        List<WebhookOutboxEntity> filas = filasDe(paymentId);
        assertThat(filas)
            .extracting(WebhookOutboxEntity::getSequence, WebhookOutboxEntity::getEventType)
            .containsExactly(tuple(1, "payment.processing"), tuple(2, "payment.approved"));

        WebhookOutboxEntity segunda = filas.get(1);
        JsonNode payload = objectMapper.readTree(segunda.getPayload());
        assertThat(payload.get("sequence").asInt()).isEqualTo(2);
        assertThat(payload.get("status").asText()).isEqualTo("APPROVED");
        assertThat(payload.get("eventId").asText()).isEqualTo(segunda.getEventId());
    }

    @Test
    void siLaTransaccionRevierteNoQuedaAviso() {
        String paymentId = crearPago();

        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            approvePaymentUseCase.execute(paymentId);
            status.setRollbackOnly();
        });

        assertThat(filasDe(paymentId)).isEmpty();
        assertThat(paymentRepository.findByPaymentId(paymentId).orElseThrow().getStatus())
            .isEqualTo(PaymentStatus.PENDING);
    }

    @Test
    void notificarFueraDeTransaccionFalla() {
        PaymentStatusChanged evento = new PaymentStatusChanged(
            "evt-fuera", "fake_fuera", PaymentStatus.APPROVED, new Money(BigDecimal.TEN, "COP"), Instant.now());

        assertThatThrownBy(() -> notifier.notify(evento))
            .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void transicionesConcurrentesDejanSoloUnaSecuencia() throws Exception {
        String paymentId = crearPago();
        CountDownLatch salida = new CountDownLatch(1);
        ExecutorService hilos = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> resultados = new ArrayList<>();
            resultados.add(hilos.submit(() -> {
                salida.await();
                approvePaymentUseCase.execute(paymentId);
                return null;
            }));
            resultados.add(hilos.submit(() -> {
                salida.await();
                declinePaymentUseCase.execute(paymentId);
                return null;
            }));
            salida.countDown();

            int exitos = 0;
            List<Throwable> fallos = new ArrayList<>();
            for (Future<?> resultado : resultados) {
                try {
                    resultado.get(30, TimeUnit.SECONDS);
                    exitos++;
                } catch (ExecutionException e) {
                    fallos.add(e.getCause());
                }
            }

            assertThat(exitos).isEqualTo(1);
            assertThat(fallos).singleElement().isInstanceOf(InvalidStatusTransitionException.class);
        } finally {
            hilos.shutdownNow();
        }

        List<WebhookOutboxEntity> filas = filasDe(paymentId);
        assertThat(filas).extracting(WebhookOutboxEntity::getSequence).containsExactly(1, 2);
        PaymentStatus estadoFinal = paymentRepository.findByPaymentId(paymentId).orElseThrow().getStatus();
        assertThat(filas.get(1).getEventType()).isEqualTo("payment." + estadoFinal.name().toLowerCase());
    }
}
