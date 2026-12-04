package dev.emitkit.worker.config;

import dev.emitkit.domain.FeatureFlags;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The worker's {@link FeatureFlags}. Worker code has no route to check, so it calls {@code
 * isEnabled} with the org of the project a message or row belongs to.
 */
@Configuration(proxyBeanMethods = false)
class WorkerFlagsConfig {

  @Bean
  FeatureFlags featureFlags(JdbcClient jdbc) {
    return new FeatureFlags(jdbc, Clock.systemUTC());
  }
}
