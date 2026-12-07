package dev.emitkit.worker.config;

import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.RunEvents;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;

/**
 * Registers the entities and repositories of {@code :domain} for the worker's JPA context, and the
 * outbox publisher, which NTF-02 uses to publish from the worker.
 */
@Configuration(proxyBeanMethods = false)
@EntityScan("dev.emitkit.domain")
@EnableJpaRepositories("dev.emitkit.domain")
@Import({DomainEventPublisher.class, RunEvents.class})
class WorkerPersistenceConfig {}
