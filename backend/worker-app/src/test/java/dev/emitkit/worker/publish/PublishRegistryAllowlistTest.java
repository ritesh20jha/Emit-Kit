package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Every default registry host must be allowed by the publish egress proxy. */
class PublishRegistryAllowlistTest {

  private static final Path ALLOWLIST_SCRIPT =
      Path.of("../../deploy/sandbox/publish-egress/render-allowlist.sh")
          .toAbsolutePath()
          .normalize();
  private static final Pattern DEFAULT_ALLOWLIST = Pattern.compile("PUBLISH_ALLOWLIST:-([^}]*)}");

  @Test
  void everyDefaultRegistryHost_isInTheProxyAllowlist() throws IOException {
    Matcher allowlist = DEFAULT_ALLOWLIST.matcher(Files.readString(ALLOWLIST_SCRIPT));
    assertThat(allowlist.find()).isTrue();
    Set<String> allowed = Set.of(allowlist.group(1).trim().split("\\s+"));

    new ApplicationContextRunner()
        .withUserConfiguration(Config.class)
        .run(ctx -> {
          PublishRegistryProperties registries = ctx.getBean(PublishRegistryProperties.class);
          List<String> hosts =
              List.of(
                      registries.npm().url(),
                      registries.pypi().url(),
                      registries.pypi().projectUrl(),
                      registries.mavenCentral().url(),
                      registries.mavenCentral().repoUrl())
                  .stream()
                  .map(url -> URI.create(url).getHost())
                  .toList();

          assertThat(allowed).containsAll(hosts);
        });
  }

  @Configuration(proxyBeanMethods = false)
  @EnableConfigurationProperties(PublishRegistryProperties.class)
  static class Config {}
}
