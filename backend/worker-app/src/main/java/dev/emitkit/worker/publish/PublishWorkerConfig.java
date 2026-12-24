package dev.emitkit.worker.publish;

import dev.emitkit.domain.PublishJobFinisher;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** Registers the publish job finisher and the registry properties for the worker. */
@Configuration(proxyBeanMethods = false)
@Import(PublishJobFinisher.class)
@EnableConfigurationProperties(PublishRegistryProperties.class)
class PublishWorkerConfig {}
