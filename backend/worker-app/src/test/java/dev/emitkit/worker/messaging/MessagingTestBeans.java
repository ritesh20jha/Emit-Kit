package dev.emitkit.worker.messaging;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * Test-only: registers the worker's package-private messaging beans by type, so a test in another
 * package can boot them without component scanning. Not part of the production configuration.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WorkerProperties.class)
@Import({
  RabbitTopologyConfig.class,
  RunLock.class,
  ControlListener.class,
  GenerationJobListener.class,
  RetryRouter.class,
  CancelCleanup.class
})
public class MessagingTestBeans {}
