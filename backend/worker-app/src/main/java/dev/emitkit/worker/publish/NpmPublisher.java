package dev.emitkit.worker.publish;

import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.domain.PublishRegistry;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes the TypeScript SDK to npm. The sandbox installs and builds the package, then publishes
 * it with the token from a one-line {@code .npmrc}. Exists only when the publish sandbox is on.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.publish.sandbox", name = "enabled", havingValue = "true")
public class NpmPublisher implements RegistryPublisher {

  static final String NPMRC = ".npmrc";
  private static final String USERCONFIG = "/run/publish/.npmrc";
  private static final Pattern SUCCESS_LINE =
      Pattern.compile("(?m)^\\+ ((?:@[^/\\s]+/)?[^@\\s]+)@(\\S+)\\s*$");
  private static final Pattern ALREADY_PUBLISHED =
      Pattern.compile("EPUBLISHCONFLICT|previously published versions|already present");
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final String registry;

  public NpmPublisher(PublishRegistryProperties properties) {
    String url = stripTrailingSlashes(properties.npm().url());
    if (URI.create(url).getHost() == null) {
      throw new IllegalArgumentException(
          "emitkit.publish.registries.npm.url must name a host, got a URL without one");
    }
    this.registry = url;
  }

  @Override
  public PublishRegistry registry() {
    return PublishRegistry.NPM;
  }

  @Override
  public Map<String, byte[]> credentialFiles(PublishSecrets secrets, PublishTarget target) {
    String token = secrets.token();
    if (token == null || token.isBlank() || token.indexOf('\n') >= 0 || token.indexOf('\r') >= 0) {
      throw new PermanentPublishException("npm token is missing or malformed");
    }
    URI uri = URI.create(registry);
    String authority = uri.getHost() + (uri.getPort() == -1 ? "" : ":" + uri.getPort());
    String line = "//" + authority + uri.getPath() + "/:_authToken=" + token + "\n";
    return Map.of(NPMRC, line.getBytes(StandardCharsets.UTF_8));
  }

  @Override
  public String command(PublishTarget target) {
    return "npm install --ignore-scripts --no-audit --no-fund && npm run build"
        + " && npm publish --access public --ignore-scripts --registry "
        + shellQuote(registry)
        + " --userconfig "
        + USERCONFIG;
  }

  /**
   * Success needs exit 0 and npm's {@code + name@version} line. The last such line names the
   * package. A conflict or an already-published message on a non-zero exit is SKIPPED. Anything
   * else, including a bare E403 or E401, is FAILED.
   */
  @Override
  public PublishOutcome classify(int exitCode, String output) {
    if (exitCode == 0) {
      String name = null;
      String version = null;
      Matcher found = SUCCESS_LINE.matcher(output);
      while (found.find()) {
        name = found.group(1);
        version = found.group(2);
      }
      String url = name == null ? null : registry + "/" + name + "/" + version;
      return new PublishOutcome(PublishOutcome.Status.SUCCEEDED, url);
    }
    if (ALREADY_PUBLISHED.matcher(output).find()) {
      return new PublishOutcome(PublishOutcome.Status.SKIPPED, null);
    }
    return new PublishOutcome(PublishOutcome.Status.FAILED, null);
  }

  @Override
  public void verifyPackage(Path packageDir, PublishTarget target) {
    JsonNode root;
    try {
      root = JSON.readTree(Files.readString(packageDir.resolve("package.json")));
    } catch (IOException | JacksonException e) {
      throw new PermanentPublishException("package.json is missing or unreadable");
    }
    JsonNode version = root.path("version");
    if (!version.isString()) {
      throw new PermanentPublishException("package.json has no version");
    }
    if (!version.asString().equals(target.version())) {
      throw new PermanentPublishException(
          "package.json version "
              + version.asString()
              + " does not match release "
              + target.version());
    }
  }

  private static String shellQuote(String value) {
    return "'" + value.replace("'", "'\\''") + "'";
  }

  private static String stripTrailingSlashes(String url) {
    String result = url;
    while (result.endsWith("/")) {
      result = result.substring(0, result.length() - 1);
    }
    return result;
  }
}
