package com.capysoft.fakepaymentgateway.interfaces.rest.admin;

import com.capysoft.fakepaymentgateway.application.dto.response.WebhookOutboxResponse;
import com.capysoft.fakepaymentgateway.application.port.out.WebhookOutboxPort;
import com.capysoft.fakepaymentgateway.application.port.out.WebhookOutboxPort.ResendResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Visibilidad y reenvío de los avisos del outbox de webhooks (ADR-007 §6).
 */
@RestController
@RequestMapping("/admin/webhooks")
public class AdminWebhookController {

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 500;
    private static final List<String> STATUSES = List.of("PENDING", "DELIVERED", "DEAD");

    private final WebhookOutboxPort webhookOutboxPort;
    private final Clock clock;

    public AdminWebhookController(WebhookOutboxPort webhookOutboxPort, Clock clock) {
        this.webhookOutboxPort = webhookOutboxPort;
        this.clock = clock;
    }

    /** Lista los avisos del outbox, del más reciente al más antiguo. */
    @GetMapping
    public ResponseEntity<List<WebhookOutboxResponse>> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String paymentId,
            @RequestParam(defaultValue = "" + DEFAULT_LIMIT) int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("limit must be between 1 and " + MAX_LIMIT);
        }
        String normalizedStatus = null;
        if (status != null && !status.isBlank()) {
            normalizedStatus = status.trim().toUpperCase(Locale.ROOT);
            if (!STATUSES.contains(normalizedStatus)) {
                throw new IllegalArgumentException("status must be one of " + STATUSES);
            }
        }
        String normalizedPaymentId = (paymentId == null || paymentId.isBlank()) ? null : paymentId;
        return ResponseEntity.ok(webhookOutboxPort.find(normalizedStatus, normalizedPaymentId, limit));
    }

    /** Reencola un aviso DEAD o DELIVERED con el mismo eventId, sequence y payload. */
    @PostMapping("/{eventId}/resend")
    public ResponseEntity<Void> resend(@PathVariable String eventId) {
        ResendResult result = webhookOutboxPort.resend(eventId, Instant.now(clock));
        HttpStatus status = switch (result) {
            case RESCHEDULED -> HttpStatus.ACCEPTED;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case ALREADY_PENDING -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).build();
    }
}
