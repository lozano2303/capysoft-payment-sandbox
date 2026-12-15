package com.capysoft.fakepaymentgateway.infrastructure.persistence;

import com.capysoft.fakepaymentgateway.application.dto.response.WebhookOutboxResponse;
import com.capysoft.fakepaymentgateway.application.port.out.WebhookOutboxPort.ResendResult;
import com.capysoft.fakepaymentgateway.support.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(WebhookOutboxStore.class)
class WebhookOutboxStoreTest extends PostgresIntegrationTest {

    private static final Instant AHORA = Instant.parse("2026-12-15T10:00:00.123456Z");
    private static final Duration RESERVA = Duration.ofSeconds(60);

    @Autowired
    private WebhookOutboxStore store;

    @Autowired
    private WebhookOutboxJpaRepository repository;

    @Autowired
    private jakarta.persistence.EntityManager entityManager;

    @Test
    void secuenciaEmpiezaEnUnoYCrecePorPago() {
        assertEquals(1, store.nextSequence("p1"));

        store.insert("evt-1", "p1", 1, "payment.processing", "{}", AHORA);

        assertEquals(2, store.nextSequence("p1"));
        assertEquals(1, store.nextSequence("p2"));
    }

    @Test
    void secuenciaVeLaInsercionNoConfirmadaDeLaMismaTransaccion() {
        store.insert("evt-1", "p1", store.nextSequence("p1"), "payment.processing", "{}", AHORA);

        assertEquals(2, store.nextSequence("p1"));
    }

    @Test
    void secuenciaRepetidaParaElMismoPagoViolaLaRestriccion() {
        store.insert("evt-1", "p1", 1, "payment.processing", "{}", AHORA);

        assertThatThrownBy(() -> {
            store.insert("evt-2", "p1", 1, "payment.approved", "{}", AHORA);
            repository.flush();
        })
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void insertarDejaElAvisoPendienteListoParaYa() {
        String payload = "{\"eventId\":\"evt-1\", \"monto\": 1500.50,\n \"nota\":\"ñandú\"}";

        store.insert("evt-1", "p1", 1, "payment.approved", payload, AHORA);
        entityManager.flush();
        entityManager.clear();

        List<WebhookOutboxEntity> filas = repository.findAll();
        assertThat(filas).hasSize(1);
        WebhookOutboxEntity fila = filas.get(0);
        assertEquals(WebhookOutboxEntity.Status.PENDING, fila.getStatus());
        assertEquals(0, fila.getAttempts());
        assertEquals(AHORA, fila.getNextAttemptAt());
        assertEquals(payload, fila.getPayload());
    }

    @Test
    void soloSeReclamaElPrimerPendienteDeCadaPago() {
        store.insert("evt-1", "p1", 1, "payment.processing", "{}", AHORA);
        store.insert("evt-2", "p1", 2, "payment.approved", "{}", AHORA);

        List<OutboxMessage> primera = store.claimDue(AHORA, 50, RESERVA);

        assertThat(primera).extracting(OutboxMessage::eventId).containsExactly("evt-1");

        store.markDelivered(primera.get(0).id(), 200, AHORA);

        List<OutboxMessage> segunda = store.claimDue(AHORA, 50, RESERVA);
        assertThat(segunda).extracting(OutboxMessage::eventId).containsExactly("evt-2");
        assertEquals(2, segunda.get(0).sequence());
    }

    @Test
    void reservaVencidaVuelveASerReclamable() {
        store.insert("evt-1", "p1", 1, "payment.processing", "{}", AHORA);

        assertThat(store.claimDue(AHORA, 50, RESERVA)).hasSize(1);

        assertThat(store.claimDue(AHORA, 50, RESERVA)).isEmpty();
        assertThat(store.claimDue(AHORA.plusSeconds(61), 50, RESERVA))
                .extracting(OutboxMessage::eventId).containsExactly("evt-1");
    }

    @Test
    void avisoMuertoNoBloqueaAlSiguiente() {
        store.insert("evt-1", "p1", 1, "payment.processing", "{}", AHORA);
        store.insert("evt-2", "p1", 2, "payment.approved", "{}", AHORA);
        OutboxMessage primero = store.claimDue(AHORA, 50, RESERVA).get(0);

        store.markDead(primero.id(), 400, "rechazado");

        assertThat(store.claimDue(AHORA, 50, RESERVA))
                .extracting(OutboxMessage::eventId).containsExactly("evt-2");
    }

    @Test
    void noSeReclamaAntesDeTiempo() {
        store.insert("evt-1", "p1", 1, "payment.processing", "{}", AHORA.plusSeconds(5));

        assertThat(store.claimDue(AHORA, 50, RESERVA)).isEmpty();
    }

    @Test
    void respetaElLimiteDelLote() {
        store.insert("evt-1", "p1", 1, "payment.processing", "{}", AHORA);
        store.insert("evt-2", "p2", 1, "payment.processing", "{}", AHORA);
        store.insert("evt-3", "p3", 1, "payment.processing", "{}", AHORA);

        assertThat(store.claimDue(AHORA, 2, RESERVA)).hasSize(2);
    }

    @Test
    void marcarGuardaIntentosCodigoYErrorTruncado() {
        store.insert("evt-1", "p1", 1, "payment.processing", "{}", AHORA);
        store.insert("evt-2", "p2", 1, "payment.processing", "{}", AHORA);
        store.insert("evt-3", "p3", 1, "payment.processing", "{}", AHORA);
        List<OutboxMessage> lote = store.claimDue(AHORA, 50, RESERVA);
        Instant despues = AHORA.plusSeconds(2);

        store.markRetry(lote.get(0).id(), null, "x".repeat(1500), despues);
        store.markDead(lote.get(1).id(), 500, "boom");
        store.markDelivered(lote.get(2).id(), 204, despues);
        entityManager.flush();
        entityManager.clear();

        WebhookOutboxEntity reintento = repository.findById(lote.get(0).id()).orElseThrow();
        assertEquals(WebhookOutboxEntity.Status.PENDING, reintento.getStatus());
        assertEquals(1, reintento.getAttempts());
        assertEquals(despues, reintento.getNextAttemptAt());
        assertThat(reintento.getLastHttpStatus()).isNull();
        assertThat(reintento.getLastError()).hasSize(1000);

        WebhookOutboxEntity muerto = repository.findById(lote.get(1).id()).orElseThrow();
        assertEquals(WebhookOutboxEntity.Status.DEAD, muerto.getStatus());
        assertEquals(1, muerto.getAttempts());
        assertEquals(500, muerto.getLastHttpStatus());
        assertEquals("boom", muerto.getLastError());

        WebhookOutboxEntity entregado = repository.findById(lote.get(2).id()).orElseThrow();
        assertEquals(WebhookOutboxEntity.Status.DELIVERED, entregado.getStatus());
        assertEquals(1, entregado.getAttempts());
        assertEquals(204, entregado.getLastHttpStatus());
        assertEquals(despues, entregado.getDeliveredAt());
    }

    @Test
    void reenviarUnMuertoLoVuelvePendienteConCeroIntentos() {
        String payload = "{\"eventId\":\"evt-1\", \"nota\":\"ñandú\"}";
        store.insert("evt-1", "p1", 3, "payment.approved", payload, AHORA);
        OutboxMessage mensaje = store.claimDue(AHORA, 50, RESERVA).get(0);
        store.markDead(mensaje.id(), 500, "boom");
        Instant despues = AHORA.plusSeconds(3600);

        ResendResult resultado = store.resend("evt-1", despues);
        entityManager.flush();
        entityManager.clear();

        assertEquals(ResendResult.RESCHEDULED, resultado);
        WebhookOutboxEntity fila = repository.findById(mensaje.id()).orElseThrow();
        assertEquals(WebhookOutboxEntity.Status.PENDING, fila.getStatus());
        assertEquals(0, fila.getAttempts());
        assertEquals(despues, fila.getNextAttemptAt());
        assertNull(fila.getDeliveredAt());
        assertNull(fila.getLastHttpStatus());
        assertNull(fila.getLastError());
        assertEquals(payload, fila.getPayload());
        assertEquals(3, fila.getSequence());
        assertEquals("evt-1", fila.getEventId());
    }

    @Test
    void reenviarUnEntregadoLoVuelvePendiente() {
        store.insert("evt-1", "p1", 1, "payment.approved", "{}", AHORA);
        OutboxMessage mensaje = store.claimDue(AHORA, 50, RESERVA).get(0);
        store.markDelivered(mensaje.id(), 200, AHORA);

        assertEquals(ResendResult.RESCHEDULED, store.resend("evt-1", AHORA.plusSeconds(5)));
        entityManager.flush();
        entityManager.clear();

        WebhookOutboxEntity fila = repository.findById(mensaje.id()).orElseThrow();
        assertEquals(WebhookOutboxEntity.Status.PENDING, fila.getStatus());
        assertEquals(0, fila.getAttempts());
        assertEquals(AHORA.plusSeconds(5), fila.getNextAttemptAt());
    }

    @Test
    void reenviarUnPendienteDevuelveAlreadyPending() {
        store.insert("evt-1", "p1", 1, "payment.approved", "{}", AHORA);

        assertEquals(ResendResult.ALREADY_PENDING, store.resend("evt-1", AHORA.plusSeconds(5)));
    }

    @Test
    void reenviarInexistenteDevuelveNotFound() {
        assertEquals(ResendResult.NOT_FOUND, store.resend("no-existe", AHORA));
    }

    @Test
    void buscarFiltraPorEstadoYPagoYOrdenaDelMasReciente() {
        store.insert("evt-1", "p1", 1, "payment.processing", "{}", AHORA);
        store.insert("evt-2", "p1", 2, "payment.approved", "{}", AHORA);
        store.insert("evt-3", "p2", 1, "payment.processing", "{}", AHORA);
        List<OutboxMessage> lote = store.claimDue(AHORA, 50, RESERVA);
        lote.stream().filter(m -> m.eventId().equals("evt-1")).findFirst()
                .ifPresent(m -> store.markDead(m.id(), 500, "boom"));
        entityManager.flush();
        entityManager.clear();

        assertThat(store.find(null, null, 10)).extracting(WebhookOutboxResponse::eventId)
                .containsExactly("evt-3", "evt-2", "evt-1");
        assertThat(store.find("DEAD", null, 10)).extracting(WebhookOutboxResponse::eventId)
                .containsExactly("evt-1");
        assertThat(store.find(null, "p1", 10)).extracting(WebhookOutboxResponse::eventId)
                .containsExactly("evt-2", "evt-1");
        assertThat(store.find("PENDING", "p1", 10)).extracting(WebhookOutboxResponse::eventId)
                .containsExactly("evt-2");
        assertThat(store.find(null, null, 2)).hasSize(2);
        WebhookOutboxResponse muerto = store.find("DEAD", null, 10).get(0);
        assertEquals("DEAD", muerto.status());
        assertEquals(1, muerto.attempts());
        assertEquals(500, muerto.lastHttpStatus());
        assertEquals("p1", muerto.paymentId());
    }
}
