package dev.emitkit.worker.publish;

import static dev.emitkit.worker.publish.SecretLogs.assertNoSecret;
import static dev.emitkit.worker.publish.SecretLogs.assertNoSecretInFields;
import static dev.emitkit.worker.publish.SecretLogs.assertNoSecretInObjects;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.PublishJobStatus;
import dev.emitkit.worker.sandbox.PublishSandboxRunner;
import dev.emitkit.worker.sandbox.PublishStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The real publish path, with Verdaccio and the real sandbox: the token never reaches a log, a
 * stored object, the job row, or the container's configuration while the container runs. The
 * package's build waits a few seconds, so the container is up long enough to inspect.
 */
class PublishLogCaptureIT extends PublishRunnerTestBase {

  private static final String PASSWORD = "pub04-capture-password";
  private static final String WRONG_TOKEN = "npm_WRONGtokenNeverIssuedByVerdaccio";
  private static final String AUTH_ERROR = "npm error code E401";

  /**
   * The build waits, then prints the credentials file and the Base64 of the token: the real output
   * path carries the token in both forms, so the stored log proves both redaction layers.
   */
  private static final String CAPTURE_PACKAGE_JSON =
      "{\"name\":\"emitkit-it\",\"version\":\"1.2.3\",\"files\":[\"dist\"],"
          + "\"scripts\":{\"build\":\"sleep 4 && cat /run/publish/.npmrc"
          + " && sed -n 's/.*_authToken=//p' /run/publish/.npmrc | tr -d '[:space:]' | base64 -w0"
          + " && echo && mkdir -p dist && echo 'export {};' > dist/index.js\"}}\n";

  private static PublishStack stack;
  private static String token;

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

  @BeforeEach
  void setWireLog() {
    pinWireLog();
  }

  @AfterEach
  void resetWireLog() {
    restoreWireLog();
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
    runJobInspecting(stack::runningSandboxConfigs, token);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.SUCCEEDED);
    assertThat(job.getRegistryUrl()).isEqualTo(PublishStack.REGISTRY_URL + "/emitkit-it/1.2.3");
    assertThat(storage.objects).containsKey(LOG_KEY);
    assertThat(storedLog().lines()).as("masked Base64 line").contains("****");
    assertThat(storedLog())
        .contains("+ emitkit-it@1.2.3")
        .contains("_authToken=****")
        .doesNotContain(token)
        .doesNotContain(encoded);
    assertNoSecret(logs.list, token);
    assertNoSecretInFields(job, token);
    assertNoSecretInObjects(storage.objects.values(), token);
  }

  @Test
  void wrongToken_failedJob_logHoldsNoWrongToken() {
    when(cipher.decrypt(eq(CIPHERTEXT), any(SecretContext.class)))
        .thenReturn(new PublishSecrets(WRONG_TOKEN, null, null).toJson());

    runner.run(JOB, 1, false);

    assertThat(job.getStatus()).isEqualTo(PublishJobStatus.FAILED);
    assertThat(job.getLogRef()).isEqualTo(LOG_KEY);
    assertThat(storedLog())
        .contains(AUTH_ERROR)
        .doesNotContain("publish failed before the sandbox ran");
    assertNoSecret(logs.list, WRONG_TOKEN);
    assertNoSecretInFields(job, WRONG_TOKEN);
    assertNoSecretInObjects(storage.objects.values(), WRONG_TOKEN);
  }
}
