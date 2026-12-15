package com.capysoft.fakepaymentgateway.interfaces.rest;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.capysoft.fakepaymentgateway.config.SchedulingConfig;
import com.capysoft.fakepaymentgateway.application.dto.response.WebhookOutboxResponse;
import com.capysoft.fakepaymentgateway.application.port.out.WebhookOutboxPort;
import com.capysoft.fakepaymentgateway.application.port.out.WebhookOutboxPort.ResendResult;
import com.capysoft.fakepaymentgateway.interfaces.rest.admin.AdminWebhookController;

/**
 * Contrato HTTP de GET /admin/webhooks y POST /admin/webhooks/{eventId}/resend (ADR-007 §6).
 */
@Import(SchedulingConfig.class)
@WebMvcTest(controllers = AdminWebhookController.class, properties = "gateway.admin.api-key=test-admin-key-0123456789")
class AdminWebhookApiTest {

    private static final String KEY_HEADER = "X-Api-Key";
    private static final String KEY = "test-admin-key-0123456789";
    private static final String EVENT_ID = "evt_1";

    @Autowired
    private MockMvc mvc;

    @MockitoBean private WebhookOutboxPort webhookOutboxPort;

    private WebhookOutboxResponse aviso() {
        Instant ahora = Instant.parse("2026-12-15T10:00:00Z");
        return new WebhookOutboxResponse(EVENT_ID, "fake_1", 2, "payment.approved", "DEAD", 9, 500,
            "boom", ahora, ahora, null);
    }

    @Test
    void listarSinClaveDevuelve401() throws Exception {
        mvc.perform(get("/admin/webhooks"))
            .andExpect(status().isUnauthorized());
        verifyNoInteractions(webhookOutboxPort);
    }

    @Test
    void listarDevuelveLosAvisosConSuEstado() throws Exception {
        when(webhookOutboxPort.find(any(), any(), anyInt())).thenReturn(List.of(aviso()));

        mvc.perform(get("/admin/webhooks").header(KEY_HEADER, KEY))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].eventId").value(EVENT_ID))
            .andExpect(jsonPath("$[0].sequence").value(2))
            .andExpect(jsonPath("$[0].status").value("DEAD"));
        verify(webhookOutboxPort).find(null, null, 100);
    }

    @Test
    void listarConLimiteNoNumericoDevuelve400() throws Exception {
        mvc.perform(get("/admin/webhooks?limit=abc").header(KEY_HEADER, KEY))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.message").value("Invalid value for parameter 'limit'"));
        verifyNoInteractions(webhookOutboxPort);
    }

    @Test
    void listarPasaLosFiltrosYElLimite() throws Exception {
        when(webhookOutboxPort.find(any(), any(), anyInt())).thenReturn(List.of());

        mvc.perform(get("/admin/webhooks?status=dead&paymentId=fake_1&limit=20").header(KEY_HEADER, KEY))
            .andExpect(status().isOk());
        verify(webhookOutboxPort).find("DEAD", "fake_1", 20);
    }

    @Test
    void limiteFueraDeRangoDevuelve400() throws Exception {
        mvc.perform(get("/admin/webhooks?limit=0").header(KEY_HEADER, KEY))
            .andExpect(status().isBadRequest());
        mvc.perform(get("/admin/webhooks?limit=501").header(KEY_HEADER, KEY))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(webhookOutboxPort);
    }

    @Test
    void estadoInvalidoDevuelve400() throws Exception {
        mvc.perform(get("/admin/webhooks?status=FOO").header(KEY_HEADER, KEY))
            .andExpect(status().isBadRequest());
        verifyNoInteractions(webhookOutboxPort);
    }

    @Test
    void reenviarDevuelve202() throws Exception {
        when(webhookOutboxPort.resend(eq(EVENT_ID), any(Instant.class))).thenReturn(ResendResult.RESCHEDULED);

        mvc.perform(post("/admin/webhooks/" + EVENT_ID + "/resend").header(KEY_HEADER, KEY))
            .andExpect(status().isAccepted());
    }

    @Test
    void reenviarInexistenteDevuelve404() throws Exception {
        when(webhookOutboxPort.resend(eq("nope"), any(Instant.class))).thenReturn(ResendResult.NOT_FOUND);

        mvc.perform(post("/admin/webhooks/nope/resend").header(KEY_HEADER, KEY))
            .andExpect(status().isNotFound());
    }

    @Test
    void reenviarPendienteDevuelve409() throws Exception {
        when(webhookOutboxPort.resend(eq(EVENT_ID), any(Instant.class))).thenReturn(ResendResult.ALREADY_PENDING);

        mvc.perform(post("/admin/webhooks/" + EVENT_ID + "/resend").header(KEY_HEADER, KEY))
            .andExpect(status().isConflict());
    }
}
