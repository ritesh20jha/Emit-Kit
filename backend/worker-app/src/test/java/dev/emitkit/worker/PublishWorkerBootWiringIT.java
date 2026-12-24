package dev.emitkit.worker;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.vcs.VcsProvider;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Proves the worker boots with only the publish sandbox on, as the production compose file sets it,
 * and the pipeline flag unset. The VCS provider and the publish listener must both exist.
 */
@SpringBootTest(
    classes = WorkerApplication.class,
    properties = {
      "emitkit.publish.sandbox.enabled=true",
      "emitkit.publish.sandbox.network=emitkit-publish",
      "emitkit.vault.cipher=local",
      "spring.flyway.enabled=true",
      // With runc the startup check never reads the daemon, so no sandbox daemon is needed.
      "emitkit.sandbox.runtime=runc"
    })
@ActiveProfiles("test")
@Testcontainers
@DirtiesContext(classMode = ClassMode.AFTER_CLASS)
class PublishWorkerBootWiringIT {

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.6-alpine");

  @Container @ServiceConnection
  static final RabbitMQContainer RABBIT = new RabbitMQContainer("rabbitmq:4.4.0-management-alpine");

  @Container
  @ServiceConnection(name = "redis")
  static final GenericContainer<?> REDIS =
      new GenericContainer<>(DockerImageName.parse("redis:8.10.3-alpine")).withExposedPorts(6379);

  @Autowired private ApplicationContext context;

  @Test
  void contextLoadsWithPublishOnAndPipelineOff() {
    assertThat(context.getBean(VcsProvider.class)).isNotNull();
    // The listener is package-private in the publish package, so look it up by bean name.
    assertThat(context.getBean("publishJobListener")).isNotNull();
  }
}
