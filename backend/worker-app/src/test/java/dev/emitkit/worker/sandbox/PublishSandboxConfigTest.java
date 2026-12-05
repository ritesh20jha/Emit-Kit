package dev.emitkit.worker.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.dockerjava.api.DockerClient;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.ClassPathResource;

/** Publish sandbox wiring and request limits that need no Docker daemon. */
class PublishSandboxConfigTest {

  private final ApplicationContextRunner context =
      new ApplicationContextRunner()
          .withUserConfiguration(SandboxConfig.class)
          .withPropertyValues(
              "emitkit.sandbox.docker-host=unix:///nonexistent-emitkit/docker.sock");

  @Test
  void disabledByDefault_noRunnerBean() {
    context.run(ctx -> assertThat(ctx).doesNotHaveBean(PublishSandboxRunner.class));
  }

  @Test
  void enabledWithoutNetwork_failsStartup() {
    context
        .withPropertyValues("emitkit.publish.sandbox.enabled=true")
        .run(ctx -> {
          assertThat(ctx).hasFailed();
          assertThat(ctx.getStartupFailure()).hasStackTraceContaining("network");
        });
  }

  @Test
  void timeoutAboveSweeperMax_rejected() {
    context
        .withPropertyValues(
            "emitkit.publish.sandbox.enabled=true",
            "emitkit.publish.sandbox.network=emitkit-publish",
            "emitkit.publish.sandbox.timeout=9m")
        .run(ctx -> {
          assertThat(ctx).hasFailed();
          assertThat(ctx.getStartupFailure()).hasStackTraceContaining("timeout");
        });
  }

  @Test
  void requestTimeoutAtSweeperBound_rejectedBeforeDocker() throws IOException {
    var properties =
        new PublishSandboxProperties(
            true,
            "emitkit-publish",
            "http://emitkit-publish-proxy:3128",
            "emitkit/publisher:1",
            Duration.ofMinutes(5),
            2,
            1 << 20);
    var sandbox =
        new SandboxProperties(
            "unix:///nonexistent-emitkit/docker.sock",
            "runc",
            4,
            Duration.ofMinutes(3),
            "emitkit/toolchain:2",
            "/usr/local/bin/check.sh");
    try (DockerClient docker =
        SandboxConfig.newDockerClient("unix:///nonexistent-emitkit/docker.sock")) {
      var runner = new PublishSandboxRunner(docker, sandbox, properties);
      var request =
          new PublishSandboxRequest(
              null, Path.of("in.tar"), new byte[0], List.of(), "true", Duration.ofMinutes(9));

      assertThatThrownBy(() -> runner.run(request, new CancellationToken()))
          .isInstanceOf(IllegalArgumentException.class);
    }
  }

  /**
   * The HTTP wire log dumps the hijacked stdin of a publish run, which carries its registry
   * credentials, and the unredacted container output, at DEBUG. The shipped worker config must pin
   * it to INFO. The publish tests cannot see this pin, so this reads the file itself.
   */
  @Test
  void wireLogPinnedInShippedConfig() throws IOException {
    var sources =
        new YamlPropertySourceLoader()
            .load("application", new ClassPathResource("application.yml"));
    Object level =
        sources.stream()
            .map(source -> source.getProperty("logging.level.org.apache.hc.client5.http.wire"))
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(null);

    assertThat(level).isEqualTo("INFO");
  }
}
