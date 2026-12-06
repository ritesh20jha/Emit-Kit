package dev.emitkit.worker.sandbox;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class PublishSandboxRequestTest {

  @Test
  void toString_containsNoSecretOrCredentialBytes() {
    String token = "npm_T0ps3cretTokenValue";
    byte[] credentials = ("//registry.npmjs.org/:_authToken=" + token + "\n").getBytes(UTF_8);
    String command = "npm publish --access public";
    PublishSandboxRequest request =
        new PublishSandboxRequest(
            "emitkit/publisher:1",
            Path.of("in.tar"),
            credentials,
            List.of(token),
            command,
            Duration.ofMinutes(5));

    assertThat(request.toString())
        .doesNotContain(token)
        .doesNotContain(command)
        .doesNotContain(new String(credentials, UTF_8))
        .doesNotContain(Arrays.toString(credentials))
        .contains("emitkit/publisher:1")
        .contains("PT5M");
  }
}
