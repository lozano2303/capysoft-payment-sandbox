package com.capysoft.fakepaymentgateway.infrastructure.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.capysoft.fakepaymentgateway.infrastructure.persistence.OutboxMessage;
import com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookOutboxStore;

class WebhookDispatcherTest {

    private static final Instant AHORA = Instant.parse("2026-12-15T12:00:00Z");
    private static final long[] ESPERAS = {2000, 10000};
    private static final int LOTE = 50;
    private static final Duration RESERVA = Duration.ofMillis(60000);

    private WebhookOutboxStore store;
    private WebhookDeliveryClient client;
    private WebhookDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        store = mock(WebhookOutboxStore.class);
        client = mock(WebhookDeliveryClient.class);
        Clock clock = Clock.fixed(AHORA, ZoneOffset.UTC);
        dispatcher = new WebhookDispatcher(store, client, clock, ESPERAS, LOTE, RESERVA.toMillis());
    }

    @Test
    void entregaExitosaMarcaDelivered() {
        OutboxMessage msg = aviso(7L, 0);
        when(store.claimDue(AHORA, LOTE, RESERVA)).thenReturn(List.of(msg));
        when(client.deliver(msg, 1)).thenReturn(new DeliveryResult(true, 200, null));

        assertThat(dispatcher.runCycle()).isEqualTo(1);

        verify(store).markDelivered(7L, 200, AHORA);
        verify(store, never()).markRetry(anyLong(), any(), any(), any());
        verify(store, never()).markDead(anyLong(), any(), any());
    }

    @Test
    void falloReprogramaConLaEsperaDelIntento() {
        OutboxMessage primero = aviso(1L, 0);
        OutboxMessage segundo = aviso(2L, 1);
        when(store.claimDue(AHORA, LOTE, RESERVA)).thenReturn(List.of(primero, segundo));
        when(client.deliver(any(), anyInt())).thenReturn(new DeliveryResult(false, 500, "boom"));

        assertThat(dispatcher.runCycle()).isZero();

        verify(store).markRetry(1L, 500, "boom", AHORA.plusSeconds(2));
        verify(store).markRetry(2L, 500, "boom", AHORA.plusSeconds(10));
        verify(store, never()).markDead(anyLong(), any(), any());
    }

    @Test
    void fallosRepetidosTerminanEnDeadAlAgotarLasEsperas() {
        OutboxMessage msg = aviso(3L, 2);
        when(store.claimDue(AHORA, LOTE, RESERVA)).thenReturn(List.of(msg));
        when(client.deliver(msg, 3)).thenReturn(new DeliveryResult(false, 400, "bad request"));

        dispatcher.runCycle();

        verify(store).markDead(3L, 400, "bad request");
        verify(store, never()).markRetry(anyLong(), any(), any(), any());
    }

    @Test
    void elIntentoEnviadoEsAttemptsMasUno() {
        OutboxMessage msg = aviso(4L, 5);
        when(store.claimDue(AHORA, LOTE, RESERVA)).thenReturn(List.of(msg));
        when(client.deliver(any(), anyInt())).thenReturn(new DeliveryResult(true, 200, null));

        dispatcher.runCycle();

        verify(client).deliver(msg, 6);
    }

    @Test
    void cicloSeDetieneTrasElMaximoDeVueltas() {
        when(store.claimDue(AHORA, LOTE, RESERVA)).thenReturn(List.of(aviso(1L, 0)));
        when(client.deliver(any(), anyInt())).thenReturn(new DeliveryResult(true, 200, null));

        dispatcher.dispatch();

        verify(store, times(10)).claimDue(AHORA, LOTE, RESERVA);
    }

    @Test
    void cicloSinEntregasNoRepite() {
        when(store.claimDue(AHORA, LOTE, RESERVA)).thenReturn(List.of(aviso(1L, 0)));
        when(client.deliver(any(), anyInt())).thenReturn(new DeliveryResult(false, null, "Connection refused"));

        dispatcher.dispatch();

        verify(store, times(1)).claimDue(eq(AHORA), eq(LOTE), eq(RESERVA));
    }

    private static OutboxMessage aviso(long id, int attempts) {
        return new OutboxMessage(id, "evt-" + id, "p" + id, 1, "payment.approved", "{\"eventId\":\"evt-" + id + "\"}", attempts);
    }
}
