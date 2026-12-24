package dev.emitkit.worker.publish;

import static dev.emitkit.worker.publish.SecretLogs.assertNoSecret;
import static dev.emitkit.worker.publish.SecretLogs.assertNoSecretInFields;
import static dev.emitkit.worker.publish.SecretLogs.assertNoSecretInObjects;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.worker.sandbox.PublishSandboxRunner;
import dev.emitkit.worker.sandbox.PublishStack;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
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
import org.slf4j.LoggerFactory;

/**
 * The real publish path, with Verdaccio and the real sandbox: the token never reaches a log, a
 * stored object, the job row, or the container's configuration while the container runs. The
 * package's build waits a few seconds, so the container is up long enough to inspect.
 */
class PublishLogCaptureIT extends PublishRunnerTestBase {

  private static final String PASSWORD = "pub04-capture-password";
  private static final String WRONG_TOKEN = "npm_WRONGtokenNeverIssuedByVerdaccio";
  private static final String CAPTURE_PACKAGE_JSON =
      "{\"name\":\"emitkit-it\",\"version\":\"1.2.3\",\"files\":[\"dist\"],"
          + "\"scripts\":{\"build\":\"sleep 4 && mkdir -p dist"
          + " && echo 'export {};' > dist/index.js\"}}\n";

  private static PublishStack stack;
  private static String token;

  private Logger wire;
  private Level previousWire;

  @BeforeAll
  static void startStack() {
    assumeTrue(PublishStack.available(), "Docker and docker compose are required");
    stack = PublishStack.start();
    token = stack.createUser("publisher", PASSWORD);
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
    return token;
  }

  @Override
  PublishSandboxRunner sandboxRunner() {
    return stack.runner();
  }

  @Override
  String npmUrl() {
    return PublishStack.REGISTRY_URL;
  }

  @Override
  String packageJson() {
    return CAPTURE_PACKAGE_JSON;
  }

  @Test
  void token_neverLogged() throws Exception {
    String encoded = encodedToken(token);
    assertThat(token).isNotBlank().hasSizeGreaterThanOrEqualTo(20);
    var finished = new AtomicBoolean(false);
    List<String> dumps;
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      Future<List<String>> inspected = pool.submit(() -> inspectWhileRunning(finished));
      runner.run(JOB, 1, false);
      finished.set(true);
      dumps = inspected.get(60, TimeUnit.SECONDS);
    }

    assertThat(dumps).as("sandbox containers inspected while running").isNotEmpty();
    for (String dump : dumps) {
      assertThat(dump).doesNotContain(token).doesNotContain(encoded);
    }
    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(job.getRegistryUrl()).isEqualTo(PublishStack.REGISTRY_URL + "/emitkit-it/1.2.3");
    assertThat(storage.objects).containsKey(LOG_KEY);
    assertThat(storedLog()).isNotEmpty().contains("+ emitkit-it@1.2.3");
    assertNoSecret(logs.list, token);
    assertNoSecretInFields(job, token);
    assertNoSecretInFields(job, encoded);
    assertNoSecretInObjects(storage.objects.values(), token);
    assertNoSecretInObjects(storage.objects.values(), encoded);
  }

  @Test
  void wrongToken_failedJob_logHoldsNoWrongToken() {
    String wrongEncoded = encodedToken(WRONG_TOKEN);
    when(cipher.decrypt(eq(CIPHERTEXT), any(SecretContext.class)))
        .thenReturn(new PublishSecrets(WRONG_TOKEN, null, null).toJson());

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    assertThat(job.getLogRef()).isEqualTo(LOG_KEY);
    assertThat(storedLog()).isNotEmpty().doesNotContain("publish failed before the sandbox ran");
    assertNoSecret(logs.list, WRONG_TOKEN);
    assertNoSecretInFields(job, WRONG_TOKEN);
    assertNoSecretInObjects(storage.objects.values(), WRONG_TOKEN);
    assertNoSecretInObjects(storage.objects.values(), wrongEncoded);
  }

  /**
   * Reads the configuration of the running sandbox containers until {@code finished} is set, and
   * returns every reading.
   */
  private List<String> inspectWhileRunning(AtomicBoolean finished) throws InterruptedException {
    List<String> readings = new ArrayList<>();
    while (!finished.get()) {
      readings.addAll(stack.runningSandboxConfigs());
      Thread.sleep(100);
    }
    return readings;
  }

  private static String encodedToken(String secret) {
    return Base64.getEncoder()
        .encodeToString(secret.getBytes(StandardCharsets.UTF_8))
        .replaceAll("=+$", "");
  }
}
