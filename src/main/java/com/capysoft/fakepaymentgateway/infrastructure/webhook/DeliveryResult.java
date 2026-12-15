package com.capysoft.fakepaymentgateway.infrastructure.webhook;

/**
 * Resultado de un intento de entrega.
 *
 * @param delivered  true si el receptor respondió 2xx
 * @param httpStatus código recibido, o null si no hubo respuesta (red, timeout)
 * @param error      mensaje de error, o null si se entregó
 */
public record DeliveryResult(boolean delivered, Integer httpStatus, String error) {
}
