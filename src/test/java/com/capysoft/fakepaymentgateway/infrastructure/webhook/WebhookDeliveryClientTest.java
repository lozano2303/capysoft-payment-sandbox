package com.capysoft.fakepaymentgateway.infrastructure.webhook;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import com.capysoft.fakepaymentgateway.infrastructure.persistence.OutboxMessage;
import com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookDeliveryLogEntity;
import com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookDeliveryLogRepository;

class WebhookDeliveryClientTest {

    private static final String URL = "http://client.test/webhooks/payment";
    private static final String SECRET = "test-secret";

    // Espacios, salto de línea y no-ASCII a propósito: deben viajar byte a byte, sin re-serializar
    private static final String PAYLOAD = "{\"eventId\":\"5b0e9a52-7f0c-4a8a-9a3e-0c1d2e3f4a5b\", \"event\":\"payment.approved\",\n"
        + " \"paymentId\":\"fake_123\",\"sequence\":2,\"status\":\"APPROVED\",\"amount\":150000.0000,"
        + "\"currency\":\"COP\",\"nota\":\"ñandú\",\"timestamp\":\"2026-10-24T15:05:10Z\"}";

    private MockRestServiceServer server;
    private WebhookDeliveryLogRepository logRepository;
    private WebhookDeliveryClient client;

    private final OutboxMessage message = new OutboxMessage(
        11L, "5b0e9a52-7f0c-4a8a-9a3e-0c1d2e3f4a5b", "fake_123", 2, "payment.approved", PAYLOAD, 0
    );

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        logRepository = mock(WebhookDeliveryLogRepository.class);
        client = new WebhookDeliveryClient(restTemplate, logRepository, URL, SECRET);
    }

    @Test
    void firmaCoincideConVectorHmacSha256Conocido() throws Exception {
        // Vector de RFC 4231, caso 2: clave "Jefe", mensaje "what do ya want for nothing?"
        WebhookDeliveryClient rfcClient = new WebhookDeliveryClient(null, null, URL, "Jefe");

        assertThat(rfcClient.sign("what do ya want for nothing?"))
            .isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
    }

    @Test
    void enviaPayloadFirmadoYRegistraElIntento() throws Exception {
        server.expect(requestTo(URL))
            .andExpect(method(HttpMethod.POST))
            .andExpect(header(WebhookDeliveryClient.SIGNATURE_HEADER, client.sign(PAYLOAD)))
            .andExpect(content().bytes(PAYLOAD.getBytes(StandardCharsets.UTF_8)))
            .andRespond(withSuccess());

        DeliveryResult result = client.deliver(message, 1);

        assertThat(result).isEqualTo(new DeliveryResult(true, 200, null));
        server.verify();
        WebhookDeliveryLogEntity log = capturedLog();
        assertThat(log.getEventId()).isEqualTo(message.eventId());
        assertThat(log.getPaymentId()).isEqualTo("fake_123");
        assertThat(log.getAttemptNumber()).isEqualTo(1);
        assertThat(log.getHttpStatus()).isEqualTo(200);
        assertThat(log.getErrorMessage()).isNull();
    }

    @Test
    void respuestaNo2xxEsFalloYRegistraElCodigo() {
        server.expect(requestTo(URL)).andRespond(withStatus(HttpStatus.UNAUTHORIZED));

        DeliveryResult result = client.deliver(message, 2);

        assertThat(result.delivered()).isFalse();
        assertThat(result.httpStatus()).isEqualTo(401);
        assertThat(result.error()).isNotBlank();
        WebhookDeliveryLogEntity log = capturedLog();
        assertThat(log.getAttemptNumber()).isEqualTo(2);
        assertThat(log.getHttpStatus()).isEqualTo(401);
    }

    @Test
    void errorDeRedEsFalloSinCodigoHttp() {
        server.expect(requestTo(URL)).andRespond(request -> { throw new IOException("Connection refused"); });

        DeliveryResult result = client.deliver(message, 1);

        assertThat(result.delivered()).isFalse();
        assertThat(result.httpStatus()).isNull();
        assertThat(result.error()).contains("Connection refused");
        WebhookDeliveryLogEntity log = capturedLog();
        assertThat(log.getHttpStatus()).isNull();
        assertThat(log.getErrorMessage()).contains("Connection refused");
    }

    @Test
    void unFalloAlGuardarLaBitacoraNoRompeLaEntrega() {
        org.mockito.Mockito.when(logRepository.save(org.mockito.ArgumentMatchers.any()))
            .thenThrow(new IllegalStateException("db down"));
        server.expect(requestTo(URL)).andRespond(withServerError());

        assertThat(client.deliver(message, 1).delivered()).isFalse();
    }

    private WebhookDeliveryLogEntity capturedLog() {
        ArgumentCaptor<WebhookDeliveryLogEntity> captor = ArgumentCaptor.forClass(WebhookDeliveryLogEntity.class);
        verify(logRepository).save(captor.capture());
        return captor.getValue();
    }
}
