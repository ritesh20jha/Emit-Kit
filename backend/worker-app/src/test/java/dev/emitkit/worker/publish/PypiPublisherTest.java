package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.worker.publish.PublishOutcome.Status;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

class PypiPublisherTest {

  private static final String TOKEN = "pypi-T0ps3cretTokenValue";
  private static final String UPLOAD = "https://upload.pypi.org/legacy/";
  private static final String PROJECT = "https://pypi.org/project/";
  private static final String ESC = "\u001B";
  private static final String COMMAND =
      "rm -rf /work/dist /work/in.tar && mkdir /work/dist && TMPDIR=/work/dist python -m build"
          + " --sdist --wheel"
          + " --no-isolation --outdir /work/dist . && twine upload --non-interactive"
          + " --config-file /run/publish/.pypirc --repository pypi /work/dist/*";
  // Twine colours its errors even without a TTY, so the samples carry ANSI escapes.
  private static final String FILE_EXISTS_400 =
      ESC
          + "[31mERROR   "
          + ESC
          + "[0m HTTPError: 400 Bad Request from https://upload.pypi.org/legacy/        \n"
          + "           File already exists ('emitkit_it_pkg-1.0.0-py3-none-any.whl', with     \n"
          + "           blake2_256 hash 'aaaa'). See https://pypi.org/help/#file-name-reuse\n";
  private static final String CONFLICT_409 =
      ESC
          + "[31mERROR   "
          + ESC
          + "[0m HTTPError: 409 Conflict from http://pypiserver:8080/                   \n"
          + "           Conflict\n";
  private static final String FORBIDDEN_403 =
      ESC
          + "[31mERROR   "
          + ESC
          + "[0m HTTPError: 403 Forbidden from http://pypiserver:8080/                  \n"
          + "           Forbidden\n";
  private static final String BUILT_100 =
      "Successfully built emitkit_it_pkg-1.0.0.tar.gz and"
          + " emitkit_it_pkg-1.0.0-py3-none-any.whl\n";
  private static final String BUILT_RC1 =
      "Successfully built emitkit_it_pkg-1.0.0rc1.tar.gz and"
          + " emitkit_it_pkg-1.0.0rc1-py3-none-any.whl\n";

  @TempDir Path dir;

  @Test
  void registry_isPypi() {
    assertThat(publisher(UPLOAD).registry()).isEqualTo(PublishRegistry.PYPI);
  }

  @Test
  void command_buildsWithNoIsolation_thenUploadsFromDist() {
    assertThat(publisher(UPLOAD).command(target("1.0.0"))).isEqualTo(COMMAND);
  }

  @Test
  void command_usesConfigFileOnTmpfs_notEnvVars() {
    String command = publisher(UPLOAD).command(target("1.0.0"));

    assertThat(command)
        .contains("--config-file /run/publish/.pypirc")
        .doesNotContain("TWINE_PASSWORD", "TWINE_USERNAME", "--password", TOKEN);
  }

  @Test
  void credentialFiles_pypircHasTokenUnderUsername__token__() {
    Map<String, byte[]> files =
        publisher(UPLOAD).credentialFiles(new PublishSecrets(TOKEN, null, null), target("1.0.0"));

    assertThat(files).containsOnlyKeys(".pypirc");
    assertThat(pypirc(publisher(UPLOAD), TOKEN))
        .isEqualTo(
            "[distutils]\n"
                + "index-servers = pypi\n"
                + "\n"
                + "[pypi]\n"
                + "repository = https://upload.pypi.org/legacy/\n"
                + "username = __token__\n"
                + "password = "
                + TOKEN
                + "\n");
  }

  @Test
  void credentialFiles_pypircUsesConfiguredRepositoryUrl() {
    String pypirc = pypirc(publisher("http://pypiserver:8080/"), TOKEN);

    assertThat(pypirc).contains("\n[pypi]\nrepository = http://pypiserver:8080/\n");
  }

  @Test
  void credentialFiles_blankOrMultiLineToken_rejectedWithoutEchoingIt() {
    PypiPublisher publisher = publisher(UPLOAD);
    for (String token :
        new String[] {null, " ", "", "sekret\nextra", "sekret\rextra", "sekret\r\nextra"}) {
      assertThatThrownBy(() ->
              publisher.credentialFiles(new PublishSecrets(token, null, null), target("1.0.0")))
          .isInstanceOf(PermanentPublishException.class)
          .hasMessage("PyPI token is missing or malformed")
          .satisfies(e -> assertThat(e.getMessage()).doesNotContain("sekret"));
    }
  }

  @Test
  void classify_exit0_isSucceeded() {
    PublishOutcome outcome = publisher(UPLOAD).classify(0, BUILT_100 + "Uploading done\n");

    assertThat(outcome.status()).isEqualTo(Status.SUCCEEDED);
    assertThat(outcome.registryUrl()).isEqualTo("https://pypi.org/project/emitkit-it-pkg/1.0.0/");
  }

  @Test
  void classify_exit0_prereleaseUsesTheNormalisedVersion() {
    PublishOutcome outcome = publisher(UPLOAD).classify(0, BUILT_RC1);

    assertThat(outcome.registryUrl())
        .isEqualTo("https://pypi.org/project/emitkit-it-pkg/1.0.0rc1/");
  }

  @Test
  void classify_exit0_lastBuiltLineWins() {
    PublishOutcome outcome =
        publisher(UPLOAD)
            .classify(
                0,
                "Successfully built other_pkg-0.1.0.tar.gz and other_pkg-0.1.0-py3-none-any.whl\n"
                    + BUILT_100.replace("1.0.0", "2.0.0"));

    assertThat(outcome.registryUrl()).isEqualTo("https://pypi.org/project/emitkit-it-pkg/2.0.0/");
  }

  @Test
  void classify_exit0_noBuiltLine_isSucceededWithNullUrl() {
    PublishOutcome outcome =
        publisher(UPLOAD).classify(0, "Uploading emitkit_it_pkg-1.0.0.tar.gz\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.SUCCEEDED, null));
  }

  @Test
  void classify_exit0_builtLineNotAtLineStart_isIgnored() {
    PublishOutcome outcome =
        publisher(UPLOAD).classify(0, "note: Successfully built emitkit_it_pkg-1.0.0.tar.gz\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.SUCCEEDED, null));
  }

  @Test
  void classify_nonZeroExit_neverSucceedsEvenWithABuiltLine() {
    PublishOutcome outcome = publisher(UPLOAD).classify(1, BUILT_100);

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void classify_400FileExists_isSkipped() {
    PublishOutcome outcome = publisher(UPLOAD).classify(1, FILE_EXISTS_400);

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.SKIPPED, null));
  }

  @Test
  void classify_fileExistsWithWrappedPhrase_isSkipped() {
    PublishOutcome outcome =
        publisher(UPLOAD)
            .classify(
                1,
                "ERROR HTTPError: 400 Bad Request from https://upload.pypi.org/legacy/\n"
                    + "  File already\n"
                    + "    exists ('x.whl')\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.SKIPPED, null));
  }

  @Test
  void classify_409Conflict_isSkipped() {
    PublishOutcome outcome = publisher(UPLOAD).classify(1, CONFLICT_409);

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.SKIPPED, null));
  }

  @Test
  void classify_403Forbidden_isFailed_notSkipped() {
    PublishOutcome outcome = publisher(UPLOAD).classify(1, FORBIDDEN_403);

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void classify_otherError_isFailed() {
    PublishOutcome outcome =
        publisher(UPLOAD)
            .classify(
                1,
                ESC
                    + "[31mERROR   "
                    + ESC
                    + "[0m HTTPError: 500 Internal Server Error from https://upload.pypi.org/legacy/\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void classify_phraseInBuildOutputOnly_isFailed() {
    PublishOutcome outcome =
        publisher(UPLOAD)
            .classify(
                1,
                "* Building wheel\n"
                    + "ERROR    File already exists in dist\n"
                    + "CalledProcessError: build failed\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void classify_fileExistsBeforeALaterHttpError_isFailed() {
    PublishOutcome outcome = publisher(UPLOAD).classify(1, FILE_EXISTS_400 + FORBIDDEN_403);

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void classify_400OtherReason_afterFileExistsInBuildOutput_isFailed() {
    // The phrase is only in the build output, and the 400 that twine reports has another reason.
    PublishOutcome outcome =
        publisher(UPLOAD)
            .classify(
                1,
                "ERROR    File already exists in dist\n"
                    + ESC
                    + "[31mERROR   "
                    + ESC
                    + "[0m HTTPError: 400 Bad Request from https://upload.pypi.org/legacy/\n"
                    + "           The description failed to render in the default format.\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void classify_projectUrlWithoutSlash_getsExactlyOneSlash() {
    PublishOutcome outcome = publisher(UPLOAD, "https://pypi.org/project").classify(0, BUILT_100);

    assertThat(outcome.registryUrl()).isEqualTo("https://pypi.org/project/emitkit-it-pkg/1.0.0/");
  }

  @Test
  void classify_projectUrlWithExtraSlashes_getsExactlyOneSlash() {
    PublishOutcome outcome = publisher(UPLOAD, "https://pypi.org/project//").classify(0, BUILT_100);

    assertThat(outcome.registryUrl()).isEqualTo("https://pypi.org/project/emitkit-it-pkg/1.0.0/");
  }

  @Test
  void verifyPackage_versionMatches_passes() throws IOException {
    write("[project]\nname = \"emitkit-it-pkg\"\nversion = \"1.0.0\"\n");

    publisher(UPLOAD).verifyPackage(dir, target("1.0.0"));
  }

  @Test
  void verifyPackage_malformedToml_rejectedAsUnreadable() throws IOException {
    write("[project\nversion = ");

    assertThatThrownBy(() -> publisher(UPLOAD).verifyPackage(dir, target("1.0.0")))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("pyproject.toml is missing or unreadable");
  }

  @Test
  void verifyPackage_missingPyproject_rejectedAsUnreadable() {
    assertThatThrownBy(() -> publisher(UPLOAD).verifyPackage(dir, target("1.0.0")))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("pyproject.toml is missing or unreadable");
  }

  @Test
  void verifyPackage_noProjectVersion_rejected() throws IOException {
    write("[project]\nname = \"emitkit-it-pkg\"\n");

    assertThatThrownBy(() -> publisher(UPLOAD).verifyPackage(dir, target("1.0.0")))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("pyproject.toml has no version");
  }

  @Test
  void verifyPackage_versionOnlyUnderAnotherTable_rejected() throws IOException {
    write("[tool.x]\nversion = \"1.0.0\"\n\n[project]\nname = \"emitkit-it-pkg\"\n");

    assertThatThrownBy(() -> publisher(UPLOAD).verifyPackage(dir, target("1.0.0")))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("pyproject.toml has no version");
  }

  @Test
  void verifyPackage_versionNotAString_rejected() throws IOException {
    write("[project]\nversion = 1\n");

    assertThatThrownBy(() -> publisher(UPLOAD).verifyPackage(dir, target("1.0.0")))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("pyproject.toml has no version");
  }

  @Test
  void verifyPackage_versionMismatch_namesBothVersionsOnly() throws IOException {
    write("[project]\nname = \"emitkit-it-pkg\"\nversion = \"1.0.0\"\n");

    assertThatThrownBy(() -> publisher(UPLOAD).verifyPackage(dir, target("2.0.0")))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("pyproject.toml version 1.0.0 does not match release 2.0.0");
  }

  @Test
  void verifyPackage_repoVersionWithControlsAndLength_isStrippedAndCapped() throws IOException {
    write("[project]\nversion = \"9.9.9\\u0007\\n" + "a".repeat(100) + "\"\n");

    assertThatThrownBy(() -> publisher(UPLOAD).verifyPackage(dir, target("2.0.0")))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage(
            "pyproject.toml version 9.9.9" + "a".repeat(59) + " does not match release 2.0.0");
  }

  @Test
  void constructor_pypiUrlWithoutHost_rejected() {
    assertThatThrownBy(() -> publisher("registry-without-host"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("emitkit.publish.registries.pypi.url must name a host, got a URL without one");
  }

  @Test
  void packageSubdir_python_isSdkPython() {
    assertThat(publisher(UPLOAD).packageSubdir(PublishGenerator.PYTHON)).isEqualTo("sdk/python/");
  }

  @Test
  void pypiPublisher_beanOnlyWhenSandboxEnabled() {
    new ApplicationContextRunner()
        .withUserConfiguration(Config.class)
        .run(ctx -> assertThat(ctx).doesNotHaveBean(PypiPublisher.class));
    new ApplicationContextRunner()
        .withUserConfiguration(Config.class)
        .withPropertyValues("emitkit.publish.sandbox.enabled=true")
        .run(ctx -> assertThat(ctx).hasSingleBean(PypiPublisher.class));
  }

  private static PypiPublisher publisher(String pypiUrl) {
    return publisher(pypiUrl, PROJECT);
  }

  private static PypiPublisher publisher(String pypiUrl, String projectUrl) {
    return new PypiPublisher(
        new PublishRegistryProperties(
            new PublishRegistryProperties.Npm("https://registry.npmjs.org"),
            new PublishRegistryProperties.Pypi(pypiUrl, projectUrl),
            new PublishRegistryProperties.MavenCentral(
                "https://central.sonatype.com", "https://repo1.maven.org/maven2")));
  }

  private static PublishTarget target(String version) {
    return new PublishTarget(
        "job1", "org1", "acme/sdk", "sdk/v" + version, version, "sdk/python/", Map.of());
  }

  private static String pypirc(PypiPublisher publisher, String token) {
    return new String(
        publisher
            .credentialFiles(new PublishSecrets(token, null, null), target("1.0.0"))
            .get(".pypirc"),
        StandardCharsets.UTF_8);
  }

  private void write(String pyproject) throws IOException {
    Files.writeString(dir.resolve("pyproject.toml"), pyproject);
  }

  @Configuration(proxyBeanMethods = false)
  @Import(PypiPublisher.class)
  @EnableConfigurationProperties(PublishRegistryProperties.class)
  static class Config {}
}
