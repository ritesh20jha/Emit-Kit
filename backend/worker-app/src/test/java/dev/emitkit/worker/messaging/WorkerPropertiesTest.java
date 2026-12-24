package dev.emitkit.worker.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Defaults of {@code emitkit.worker.*} that need no broker. */
class WorkerPropertiesTest {

  @Test
  void publishRetryTtl_defaultsTo30Seconds() {
    new ApplicationContextRunner()
        .withUserConfiguration(Config.class)
        .run(ctx ->
            assertThat(ctx.getBean(WorkerProperties.class).publishRetryTtl())
                .isEqualTo(Duration.ofSeconds(30)));
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(WorkerProperties.class)
  static class Config {}
}
