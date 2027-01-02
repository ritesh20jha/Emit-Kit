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
import tools.jackson.dataformat.toml.TomlMapper;

/**
 * Publishes the Python SDK to PyPI. The sandbox builds the sdist and wheel, then uploads them with
 * twine, using a {@code .pypirc} that holds the token. Exists only when the publish sandbox is on.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.publish.sandbox", name = "enabled", havingValue = "true")
public class PypiPublisher implements RegistryPublisher {

  static final String PYPIRC = ".pypirc";
  private static final String CONFIG_FILE = "/run/publish/.pypirc";
  // The image's TMPDIR is /work: without the override hatchling packs its temp files into the
  // sdist. The dist is emptied first, so a dist/ committed to the repo is not uploaded. in.tar is
  // the runner's copy of the package, already unpacked into /work: hatchling would pack it into the
  // sdist too, with bytes that change on every rebuild, so it is removed first.
  private static final String COMMAND =
      "rm -rf /work/dist /work/in.tar && mkdir /work/dist && TMPDIR=/work/dist python -m build"
          + " --sdist --wheel"
          + " --no-isolation --outdir /work/dist . && twine upload --non-interactive"
          + " --config-file "
          + CONFIG_FILE
          + " --repository pypi /work/dist/*";
  // Twine colours its output even without a TTY.
  private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[ -/]*[@-~]");
  private static final Pattern BUILT_LINE =
      Pattern.compile("(?m)^Successfully built ([^-\\s]+)-([^-\\s]+)\\.tar\\.gz");
  private static final Pattern TWINE_HTTP_ERROR =
      Pattern.compile("(?m)^ERROR\\s+HTTPError: (\\d{3}) .*$");
  private static final String FILE_EXISTS = "File already exists";
  private static final TomlMapper TOML = TomlMapper.builder().build();

  private final String repository;
  private final String projectUrl;

  public PypiPublisher(PublishRegistryProperties properties) {
    String url = properties.pypi().url();
    if (URI.create(url).getHost() == null) {
      throw new IllegalArgumentException(
          "emitkit.publish.registries.pypi.url must name a host, got a URL without one");
    }
    // Twine takes the repository as configured, trailing slash included.
    this.repository = url;
    this.projectUrl = PublishText.stripTrailingSlashes(properties.pypi().projectUrl()) + "/";
  }

  @Override
  public PublishRegistry registry() {
    return PublishRegistry.PYPI;
  }

  @Override
  public Map<String, byte[]> credentialFiles(PublishSecrets secrets, PublishTarget target) {
    String token = secrets.token();
    if (token == null || token.isBlank() || token.indexOf('\n') >= 0 || token.indexOf('\r') >= 0) {
      throw new PermanentPublishException("PyPI token is missing or malformed");
    }
    // Twine reads the token from this file, so it never reaches the command or the environment.
    String pypirc =
        "[distutils]\n"
            + "index-servers = pypi\n"
            + "\n"
            + "[pypi]\n"
            + "repository = "
            + repository
            + "\n"
            + "username = __token__\n"
            + "password = "
            + token
            + "\n";
    return Map.of(PYPIRC, pypirc.getBytes(StandardCharsets.UTF_8));
  }

  @Override
  public String command(PublishTarget target) {
    return COMMAND;
  }

  /**
   * Success needs exit 0. The URL comes from the last build line, since the upload lines wrap at 80
   * columns. On a non-zero exit only twine's last HTTP error counts: a 409, or a 400 that says the
   * file already exists, is SKIPPED. Anything else, including the same words in the build's output,
   * is FAILED.
   */
  @Override
  public PublishOutcome classify(int exitCode, String output) {
    String text = ANSI.matcher(output).replaceAll("");
    if (exitCode == 0) {
      return new PublishOutcome(PublishOutcome.Status.SUCCEEDED, registryUrl(text));
    }
    String status = null;
    int start = -1;
    Matcher error = TWINE_HTTP_ERROR.matcher(text);
    while (error.find()) {
      status = error.group(1);
      start = error.start();
    }
    if (status == null) {
      return new PublishOutcome(PublishOutcome.Status.FAILED, null);
    }
    if (status.equals("409")) {
      return new PublishOutcome(PublishOutcome.Status.SKIPPED, null);
    }
    // Twine wraps the reason over several lines, so whitespace is collapsed before the match.
    String reason = text.substring(start).replaceAll("\\s+", " ");
    if (status.equals("400") && reason.contains(FILE_EXISTS)) {
      return new PublishOutcome(PublishOutcome.Status.SKIPPED, null);
    }
    return new PublishOutcome(PublishOutcome.Status.FAILED, null);
  }

  /** The project page of the last built package, or null when the build did not name one. */
  private String registryUrl(String text) {
    String name = null;
    String version = null;
    Matcher built = BUILT_LINE.matcher(text);
    while (built.find()) {
      name = built.group(1);
      version = built.group(2);
    }
    if (name == null) {
      return null;
    }
    // PyPI's project URL uses the dash form of the name and the PEP 440 version that build wrote.
    return projectUrl + name.replace('_', '-') + "/" + version + "/";
  }

  @Override
  public void verifyPackage(Path packageDir, PublishTarget target) {
    JsonNode root;
    try {
      root = TOML.readTree(Files.readString(packageDir.resolve("pyproject.toml")));
    } catch (IOException | JacksonException e) {
      throw new PermanentPublishException("pyproject.toml is missing or unreadable");
    }
    // Only [project].version counts: a version under another table is not the package's.
    JsonNode version = root.path("project").path("version");
    if (!version.isString()) {
      throw new PermanentPublishException("pyproject.toml has no version");
    }
    if (!version.asString().equals(target.version())) {
      throw new PermanentPublishException(
          "pyproject.toml version "
              + PublishText.shownVersion(version.asString())
              + " does not match release "
              + target.version());
    }
  }
}
