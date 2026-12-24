package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.worker.sandbox.CancellationToken;
import dev.emitkit.worker.sandbox.PublishSandboxRequest;
import dev.emitkit.worker.sandbox.PublishSandboxResult;
import dev.emitkit.worker.sandbox.PublishStack;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs the npm publisher's real command through the real publish sandbox runner, against a pinned
 * Verdaccio on the publish network. Skipped when Docker or docker compose is absent.
 */
class NpmPublisherIT {

  private static final String PACKAGE = "emitkit-it-pkg";
  private static final String PASSWORD = "pub04-it-password";
  private static final String WRONG_TOKEN = "npm_WRONGtokenNeverIssuedByVerdaccio";

  private static PublishStack stack;
  private static NpmPublisher publisher;
  private static String token;

  @TempDir static Path tmp;

  @BeforeAll
  static void startRegistry() {
    assumeTrue(PublishStack.available(), "Docker and docker compose are required");
    stack = PublishStack.start();
    publisher =
        new NpmPublisher(
            new PublishRegistryProperties(
                new PublishRegistryProperties.Npm(PublishStack.REGISTRY_URL), null, null));
    token = stack.createUser("publisher", PASSWORD);
  }

  @AfterAll
  static void stopRegistry() {
    if (stack != null) {
      stack.close();
    }
  }

  @Test
  void publish_toVerdaccio_succeeds() {
    PublishSandboxResult result = publish("1.0.0", token);

    assertThat(result.timedOut()).isFalse();
    assertThat(result.output()).doesNotContain(token);
    assertThat(publisher.classify(result.exitCode(), result.output()))
        .isEqualTo(
            new PublishOutcome(
                PublishOutcome.Status.SUCCEEDED,
                PublishStack.REGISTRY_URL + "/" + PACKAGE + "/1.0.0"));
  }

  @Test
  void secondPublish_sameVersion_isSkipped() {
    PublishSandboxResult first = publish("2.0.0", token);
    assertThat(publisher.classify(first.exitCode(), first.output()).status())
        .isEqualTo(PublishOutcome.Status.SUCCEEDED);

    PublishSandboxResult second = publish("2.0.0", token);

    assertThat(second.exitCode()).isNotZero();
    assertThat(publisher.classify(second.exitCode(), second.output()))
        .isEqualTo(new PublishOutcome(PublishOutcome.Status.SKIPPED, null));
  }

  @Test
  void wrongToken_isFailed_notSkipped() {
    PublishSandboxResult result = publish("3.0.0", WRONG_TOKEN);

    assertThat(result.exitCode()).isNotZero();
    assertThat(result.output()).doesNotContain(WRONG_TOKEN);
    assertThat(publisher.classify(result.exitCode(), result.output()))
        .isEqualTo(new PublishOutcome(PublishOutcome.Status.FAILED, null));
  }

  /** Runs the publisher's command for one version with the given token, as the runner would. */
  private static PublishSandboxResult publish(String version, String token) {
    PublishTarget target =
        new PublishTarget(
            "job-" + version,
            "org1",
            "acme/sdk",
            "sdk/v" + version,
            version,
            "sdk/typescript/",
            Map.of());
    Map<String, byte[]> files =
        publisher.credentialFiles(new PublishSecrets(token, null, null), target);
    return stack
        .runner()
        .run(
            new PublishSandboxRequest(
                stack.image(),
                packageTar(version),
                PublishStack.tarOf(files),
                List.of(token),
                publisher.command(target),
                Duration.ofMinutes(4)),
            new CancellationToken());
  }

  /**
   * A package with no dependencies and a build script that writes {@code dist/}. Like the generated
   * package, it publishes only {@code dist/}, so the sandbox's own files stay out of the tarball.
   */
  private static Path packageTar(String version) {
    String packageJson =
        "{\"name\":\""
            + PACKAGE
            + "\",\"version\":\""
            + version
            + "\",\"files\":[\"dist\"],\"scripts\":{\"build\":\"mkdir -p dist && echo 'export {};' > dist/index.js\"}}\n";
    Path archive = tmp.resolve("pkg-" + version + ".tar");
    PublishStack.tarFile(archive, "package.json", packageJson);
    return archive;
  }
}
