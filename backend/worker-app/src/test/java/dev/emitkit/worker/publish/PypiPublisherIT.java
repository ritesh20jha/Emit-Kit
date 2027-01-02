package dev.emitkit.worker.publish;

import static dev.emitkit.worker.publish.SecretLogs.assertNoSecret;
import static dev.emitkit.worker.publish.SecretLogs.assertNoSecretInFields;
import static dev.emitkit.worker.publish.SecretLogs.assertNoSecretInObjects;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.worker.sandbox.CancellationToken;
import dev.emitkit.worker.sandbox.PublishSandboxRequest;
import dev.emitkit.worker.sandbox.PublishSandboxResult;
import dev.emitkit.worker.sandbox.PublishSandboxRunner;
import dev.emitkit.worker.sandbox.PublishStack;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/**
 * Runs the PyPI publisher's real command through the real publish sandbox runner, against a
 * pypiserver that checks the token, on the publish network. The package is a hatchling package
 * whose build prints the credentials file and the token's Base64, so the redaction is tested on
 * real output. Skipped when Docker or docker compose is absent.
 */
class PypiPublisherIT extends PublishRunnerTestBase {

  private static final String PYPI_TOKEN = "pypi-T0K3N_UNIQUE_4b7d";
  private static final String WRONG_TOKEN = "pypi-WRONGtokenNeverIssuedByPypiserver";
  private static final String PROJECT_URL = "http://pypiserver:8080/project/";
  private static final String PACKAGE_DIR = ".emitkit/sdk/python/";
  private static final String PACKAGE = "emitkit-it";

  /** The built package's name as the build prints it, with the underscore the wheel uses. */
  private static final String BUILT = "emitkit_it";

  /**
   * Runs after the upload, so the checks see the sdist and dist/ as twine left them. The exit
   * status is still the upload's, since each check runs only after the one before succeeds.
   */
  private static final String CHECKS = " && tar tzf /work/dist/*.tar.gz && ls /work/dist";

  private static final Duration INSPECT_FOR = Duration.ofMinutes(2);

  /**
   * The build waits, then prints the credentials file and the token's Base64. The real output path
   * carries the token in both forms, so the stored log proves both redaction layers.
   */
  private static final String HOOK =
      """
      import base64
      import time

      from hatchling.builders.hooks.plugin.interface import BuildHookInterface


      class CustomBuildHook(BuildHookInterface):
          PLUGIN_NAME = "custom"

          def initialize(self, version, build_data):
              time.sleep(4)
              with open("/run/publish/.pypirc") as f:
                  pypirc = f.read()
              print(pypirc)
              token = pypirc.split("password = ", 1)[1].split("\\n", 1)[0]
              print(base64.b64encode(token.encode()).decode())
      """;

  private static PublishStack stack;
  private static PypiPublisher publisher;

  @TempDir static Path tmp;

  private Logger wire;
  private Level previousWire;

  @BeforeAll
  static void startStack() {
    assumeTrue(PublishStack.available(), "Docker and docker compose are required");
    stack = PublishStack.startPypi(PYPI_TOKEN);
    publisher =
        new PypiPublisher(
            new PublishRegistryProperties(
                null,
                new PublishRegistryProperties.Pypi(PublishStack.PYPI_URL, PROJECT_URL),
                null));
  }

  @AfterAll
  static void stopStack() {
    if (stack != null) {
      stack.close();
    }
  }

  /** The shipped config pins the HTTP wire log to INFO; the test does the same. */
  @BeforeEach
  void pinWireLog() {
    wire = (Logger) LoggerFactory.getLogger("org.apache.hc.client5.http.wire");
    previousWire = wire.getLevel();
    wire.setLevel(Level.INFO);
  }

  @AfterEach
  void restoreWireLog() {
    wire.setLevel(previousWire);
  }

  @Override
  String token() {
    return PYPI_TOKEN;
  }

  @Override
  PublishSandboxRunner sandboxRunner() {
    return stack.runner();
  }

  @Override
  List<RegistryPublisher> publishers(PublishRegistryProperties registries) {
    return List.of(new PypiPublisher(registries));
  }

  @Override
  String pypiUrl() {
    return PublishStack.PYPI_URL;
  }

  @Override
  String pypiProjectUrl() {
    return PROJECT_URL;
  }

  @Override
  PublishGenerator generator() {
    return PublishGenerator.PYTHON;
  }

  @Override
  PublishRegistry registry() {
    return PublishRegistry.PYPI;
  }

  @Override
  String packageDir() {
    return PACKAGE_DIR;
  }

  @Override
  Map<String, String> packageFiles() {
    Map<String, String> files = new LinkedHashMap<>();
    fixture(VERSION).forEach((name, content) -> files.put(PACKAGE_DIR + name, content));
    return files;
  }

  @Test
  void upload_toPypiserver_succeeds() {
    PublishSandboxResult result = upload("1.0.0", PYPI_TOKEN);

    assertThat(result.timedOut()).isFalse();
    assertThat(result.output()).doesNotContain(PYPI_TOKEN);
    assertThat(publisher.classify(result.exitCode(), result.output()))
        .isEqualTo(
            new PublishOutcome(PublishOutcome.Status.SUCCEEDED, PROJECT_URL + PACKAGE + "/1.0.0/"));

    // The sdist holds no temp entry, and dist/ holds only the two built files: a stale file in
    // dist/ would reach twine, which refuses it.
    List<String> lines = result.output().lines().toList();
    List<String> sdist = lines.stream().filter(line -> line.startsWith(BUILT + "-1.0.0/")).toList();
    assertThat(sdist).as("sdist entries").contains(BUILT + "-1.0.0/PKG-INFO");
    assertThat(sdist).as("sdist entries in a temp dir").noneMatch(line -> line.contains("/tmp"));
    assertThat(lines.subList(lines.size() - 2, lines.size()))
        .as("dist/ after the upload")
        .containsExactlyInAnyOrder(BUILT + "-1.0.0-py3-none-any.whl", BUILT + "-1.0.0.tar.gz");
  }

  @Test
  void secondUpload_sameVersion_skipped() {
    PublishSandboxResult first = upload("2.0.0", PYPI_TOKEN);
    assertThat(publisher.classify(first.exitCode(), first.output()).status())
        .isEqualTo(PublishOutcome.Status.SUCCEEDED);

    PublishSandboxResult second = upload("2.0.0", PYPI_TOKEN);

    assertThat(second.exitCode()).isNotZero();
    assertThat(publisher.classify(second.exitCode(), second.output()))
        .isEqualTo(new PublishOutcome(PublishOutcome.Status.SKIPPED, null));
  }

  @Test
  void wrongToken_isFailed_notSkipped() {
    PublishSandboxResult result = upload("3.0.0", WRONG_TOKEN);

    assertThat(result.exitCode()).isNotZero();
    assertThat(result.output()).doesNotContain(WRONG_TOKEN);
    assertThat(publisher.classify(result.exitCode(), result.output()))
        .isEqualTo(new PublishOutcome(PublishOutcome.Status.FAILED, null));
  }

  @Test
  void pypiToken_neverLogged() throws Exception {
    String encoded = encodedToken(PYPI_TOKEN);
    assertThat(PYPI_TOKEN).hasSizeGreaterThanOrEqualTo(20);
    var finished = new AtomicBoolean(false);
    List<String> readings;
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      Future<List<String>> inspected = pool.submit(() -> inspectWhileRunning(finished));
      try {
        runner.run(JOB, 1, false);
      } finally {
        finished.set(true);
      }
      readings = inspected.get(60, TimeUnit.SECONDS);
    }

    assertThat(readings).as("sandbox containers inspected while running").isNotEmpty();
    for (String reading : readings) {
      assertThat(reading).doesNotContain(PYPI_TOKEN).doesNotContain(encoded);
    }
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(job.getRegistryUrl()).isEqualTo(PROJECT_URL + PACKAGE + "/1.2.3/");
    assertThat(storage.objects).containsKey(LOG_KEY);
    // The build's output is in the stored log, with the token and its Base64 masked.
    assertThat(storedLog())
        .contains("Successfully built " + BUILT + "-1.2.3.tar.gz")
        .contains("password = ****")
        .doesNotContain(PYPI_TOKEN)
        .doesNotContain(encoded);
    assertThat(storedLog().lines())
        .as("masked Base64 line")
        .anyMatch(line -> line.matches("\\*{4}=*"));
    assertNoSecret(logs.list, PYPI_TOKEN);
    assertNoSecretInFields(job, PYPI_TOKEN);
    assertNoSecretInObjects(storage.objects.values(), PYPI_TOKEN);
  }

  /** Runs the publisher's upload for one version with the given token, as the runner would. */
  private static PublishSandboxResult upload(String version, String token) {
    PublishTarget target =
        new PublishTarget(
            "job-" + version,
            "org1",
            "acme/sdk",
            "sdk/v" + version,
            version,
            "sdk/python/",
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
                publisher.command(target) + CHECKS,
                Duration.ofMinutes(4)),
            new CancellationToken());
  }

  /** The fixture package at {@code version} as a package archive, as the publish flow sends it. */
  private static Path packageTar(String version) {
    Map<String, byte[]> files = new LinkedHashMap<>();
    fixture(version).forEach((name, content) -> files.put(name, content.getBytes(UTF_8)));
    Path archive = tmp.resolve("pkg-" + version + ".tar");
    try {
      Files.write(archive, PublishStack.tarOf(files));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return archive;
  }

  /**
   * A hatchling package like the generated one, with no dependencies. It ships a {@code dist/} with
   * a stale file, which the publish must not upload.
   */
  private static Map<String, String> fixture(String version) {
    return Map.of(
        "pyproject.toml",
        """
        [build-system]
        requires = ["hatchling"]
        build-backend = "hatchling.build"

        [project]
        name = "%s"
        version = "%s"
        description = "PUB-05 fixture"
        readme = "README.md"
        requires-python = ">=3.9"

        [tool.hatch.build.targets.wheel]
        packages = ["%s"]

        [tool.hatch.build.hooks.custom]
        """
            .formatted(PACKAGE, version, BUILT),
        "README.md",
        "# emitkit-it\n",
        "hatch_build.py",
        HOOK,
        BUILT + "/__init__.py",
        "\"\"\"PUB-05 fixture.\"\"\"\n",
        "dist/stale.txt",
        "stale\n");
  }

  /**
   * Reads the configuration of the running sandbox containers until {@code finished} is set, and
   * returns every reading.
   */
  private List<String> inspectWhileRunning(AtomicBoolean finished) throws InterruptedException {
    long deadline = System.nanoTime() + INSPECT_FOR.toNanos();
    List<String> readings = new ArrayList<>();
    while (!finished.get() && System.nanoTime() < deadline) {
      readings.addAll(stack.runningSandboxConfigs());
      Thread.sleep(100);
    }
    return readings;
  }

  private static String encodedToken(String secret) {
    return Base64.getEncoder().encodeToString(secret.getBytes(UTF_8)).replaceAll("=+$", "");
  }
}
