package dev.emitkit.worker.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.core.DefaultDockerClientConfig;
import com.github.dockerjava.core.DockerClientImpl;
import com.github.dockerjava.httpclient5.ApacheDockerHttpClient;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Wires the sandbox Docker client, the runner, the startup check and the sweeper. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({SandboxProperties.class, PublishSandboxProperties.class})
@EnableScheduling
class SandboxConfig {

  @Bean
  DockerClient dockerClient(SandboxProperties properties) {
    return newDockerClient(properties.dockerHost());
  }

  @Bean
  DockerSandboxRunner sandboxRunner(DockerClient dockerClient, SandboxProperties properties) {
    return new DockerSandboxRunner(dockerClient, properties);
  }

  /** Exists only when the publish stack is deployed; a worker without it starts as before. */
  @Bean
  @ConditionalOnProperty(prefix = "emitkit.publish.sandbox", name = "enabled", havingValue = "true")
  PublishSandboxRunner publishSandboxRunner(
      DockerClient dockerClient, SandboxProperties sandbox, PublishSandboxProperties publish) {
    return new PublishSandboxRunner(dockerClient, sandbox, publish);
  }

  @Bean
  SandboxStartupCheck sandboxStartupCheck(DockerClient dockerClient, SandboxProperties properties) {
    return new SandboxStartupCheck(() -> SandboxStartupCheck.runtimesOf(dockerClient), properties);
  }

  @Bean
  SandboxSweeper sandboxSweeper(DockerClient dockerClient) {
    return new SandboxSweeper(dockerClient);
  }

  /** A docker-java client for {@code dockerHost}; the response timeout is per read. */
  static DockerClient newDockerClient(String dockerHost) {
    var config =
        DefaultDockerClientConfig.createDefaultConfigBuilder().withDockerHost(dockerHost).build();
    var http =
        new ApacheDockerHttpClient.Builder()
            .dockerHost(config.getDockerHost())
            .sslConfig(config.getSSLConfig())
            .connectionTimeout(Duration.ofSeconds(10))
            .responseTimeout(Duration.ofSeconds(60))
            .build();
    return DockerClientImpl.getInstance(config, http);
  }
}
