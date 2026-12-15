package com.capysoft.fakepaymentgateway.infrastructure.webhook;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;

import com.capysoft.fakepaymentgateway.infrastructure.persistence.OutboxMessage;
import com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookDeliveryLogEntity;
import com.capysoft.fakepaymentgateway.infrastructure.persistence.WebhookDeliveryLogRepository;

/**
 * Realiza un intento de entrega de un aviso del outbox: firma con HMAC-SHA256 los bytes
 * guardados, los envía tal cual y registra el resultado en la bitácora. Nunca lanza excepciones.
 */
@Component
public class WebhookDeliveryClient {
    private static final Logger log = LoggerFactory.getLogger(WebhookDeliveryClient.class);
    public static final String SIGNATURE_HEADER = "X-Signature";

    private final RestTemplate restTemplate;
    private final WebhookDeliveryLogRepository logRepository;
    private final String callbackUrl;
    private final String webhookSecret;

    public WebhookDeliveryClient(
        RestTemplate restTemplate,
        WebhookDeliveryLogRepository logRepository,
        @Value("${webhook.callback-url}") String callbackUrl,
        @Value("${webhook.secret}") String webhookSecret
    ) {
        this.restTemplate = restTemplate;
        this.logRepository = logRepository;
        this.callbackUrl = callbackUrl;
        this.webhookSecret = webhookSecret;
    }

    /**
     * Realiza un intento de entrega del aviso, sin re-serializar el payload guardado.
     */
    public DeliveryResult deliver(OutboxMessage message, int attemptNumber) {
        try {
            String payload = message.payload();

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.set(SIGNATURE_HEADER, sign(payload));

            // Bytes UTF-8 explícitos: lo firmado es exactamente lo que viaja
            ResponseEntity<String> response = restTemplate.exchange(
                callbackUrl,
                HttpMethod.POST,
                new HttpEntity<>(payload.getBytes(StandardCharsets.UTF_8), headers),
                String.class
            );

            int statusCode = response.getStatusCode().value();
            logDelivery(message, attemptNumber, statusCode, null);

            if (response.getStatusCode().is2xxSuccessful()) {
                log.info("Webhook delivered successfully: eventId={}, attempt={}",
                    message.eventId(), attemptNumber);
                return new DeliveryResult(true, statusCode, null);
            }

            log.warn("Webhook returned non-2xx status: eventId={}, attempt={}, status={}",
                message.eventId(), attemptNumber, statusCode);
            return new DeliveryResult(false, statusCode, "HTTP " + statusCode);

        } catch (RestClientResponseException e) {
            // RestTemplate lanza excepción para 4xx/5xx: se registra el código recibido
            int statusCode = e.getStatusCode().value();
            log.warn("Webhook returned non-2xx status: eventId={}, attempt={}, status={}",
                message.eventId(), attemptNumber, statusCode);
            logDelivery(message, attemptNumber, statusCode, e.getMessage());
            return new DeliveryResult(false, statusCode, e.getMessage());

        } catch (Exception e) {
            log.error("Webhook delivery failed: eventId={}, attempt={}, error={}",
                message.eventId(), attemptNumber, e.getMessage());
            logDelivery(message, attemptNumber, null, e.getMessage());
            return new DeliveryResult(false, null, String.valueOf(e.getMessage()));
        }
    }

    /**
     * Firma HMAC-SHA256 del payload, en hexadecimal minúsculo.
     */
    public String sign(String payload) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }

    private void logDelivery(OutboxMessage message, int attempt, Integer httpStatus, String errorMessage) {
        try {
            WebhookDeliveryLogEntity entry = new WebhookDeliveryLogEntity();
            entry.setEventId(message.eventId());
            entry.setPaymentId(message.paymentId());
            entry.setAttemptNumber(attempt);
            entry.setHttpStatus(httpStatus);
            entry.setErrorMessage(truncate(errorMessage));
            entry.setSentAt(Instant.now());
            logRepository.save(entry);
        } catch (Exception e) {
            // La bitácora no debe interrumpir la entrega
            log.warn("Could not persist webhook delivery log: eventId={}, error={}", message.eventId(), e.getMessage());
        }
    }

    private static String truncate(String message) {
        if (message == null || message.length() <= 1000) {
            return message;
        }
        return message.substring(0, 1000);
    }
}
