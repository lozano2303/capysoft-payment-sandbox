package com.capysoft.fakepaymentgateway.infrastructure.persistence;

import com.capysoft.fakepaymentgateway.support.PostgresIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(WebhookOutboxStore.class)
class WebhookOutboxStoreTest extends PostgresIntegrationTest {

    private static final Instant AHORA = Instant.parse("2026-12-15T10:00:00.123456Z");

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
}
