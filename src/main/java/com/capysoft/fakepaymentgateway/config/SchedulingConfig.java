package com.capysoft.fakepaymentgateway.config;

import java.time.Clock;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Reloj de la aplicación: la hora del outbox sale de aquí, nunca de now() de la base.
 * El despachador de webhooks solo se programa con webhook.dispatch.enabled=true (por defecto).
 */
@Configuration
public class SchedulingConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }

    /** Separada para que el reloj exista aunque el despacho esté apagado (p. ej. en las pruebas). */
    @Configuration
    @EnableScheduling
    @ConditionalOnProperty(name = "webhook.dispatch.enabled", havingValue = "true", matchIfMissing = true)
    static class DispatchSchedulingConfig {
    }
}
