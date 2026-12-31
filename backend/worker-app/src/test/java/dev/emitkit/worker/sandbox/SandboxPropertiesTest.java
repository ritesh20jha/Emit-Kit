package dev.emitkit.worker.sandbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class SandboxPropertiesTest {

  // Gradle runs the worker's tests from backend/worker-app, so the VERSION file is two levels up.
  private static final Path TOOLCHAIN_VERSION = Path.of("../../deploy/docker/toolchain/VERSION");

  @Test
  void defaultImageTagEqualsToolchainVersionFile() throws IOException {
    String version = Files.readString(TOOLCHAIN_VERSION).trim();

    assertThat(defaults().image()).isEqualTo("emitkit/toolchain:" + version);
  }

  // bindOrCreate is the path @ConfigurationProperties beans take, so defaults apply with no props.
  private static SandboxProperties defaults() {
    return new Binder(new MapConfigurationPropertySource(Map.of()))
        .bindOrCreate("emitkit.sandbox", SandboxProperties.class);
  }
}
