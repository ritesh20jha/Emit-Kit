package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.publish.PublishSecrets;
import dev.emitkit.domain.PublishGenerator;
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

class NpmPublisherTest {

  private static final String TOKEN = "npm_T0ps3cretTokenValue";
  private static final String REGISTRY = "https://registry.npmjs.org";

  @TempDir Path dir;

  @Test
  void command_installsBuildsThenPublishesWithUserconfigOnTmpfs() {
    String command = publisher(REGISTRY).command(target("1.0.0"));

    assertThat(command)
        .startsWith(
            "npm install --ignore-scripts --no-audit --no-fund && npm run build && npm publish ")
        .contains("--ignore-scripts --registry '" + REGISTRY + "'")
        .endsWith("--userconfig /run/publish/.npmrc");
  }

  @Test
  void command_sameForRegistryWithOrWithoutTrailingSlash() {
    assertThat(publisher(REGISTRY + "/").command(target("1.0.0")))
        .isEqualTo(publisher(REGISTRY).command(target("1.0.0")));
  }

  @Test
  void credentialFiles_npmrcHasTokenForTheConfiguredRegistryHost() {
    String npmrc = npmrc(publisher(REGISTRY), TOKEN);

    assertThat(npmrc).isEqualTo("//registry.npmjs.org/:_authToken=" + TOKEN + "\n");
  }

  @Test
  void credentialFiles_verdaccioUrlWithPort_keepsThePort() {
    String npmrc = npmrc(publisher("http://verdaccio:4873"), TOKEN);

    assertThat(npmrc).isEqualTo("//verdaccio:4873/:_authToken=" + TOKEN + "\n");
  }

  @Test
  void credentialFiles_pathAndTrailingSlashGiveOneSlashBeforeTheToken() {
    assertThat(npmrc(publisher("https://npm.example.test/npm/"), TOKEN))
        .isEqualTo("//npm.example.test/npm/:_authToken=" + TOKEN + "\n");
    assertThat(npmrc(publisher("https://npm.example.test/npm"), TOKEN))
        .isEqualTo("//npm.example.test/npm/:_authToken=" + TOKEN + "\n");
  }

  @Test
  void credentialFiles_neverPutTokenInAnyOtherFile() {
    Map<String, byte[]> files =
        publisher(REGISTRY).credentialFiles(new PublishSecrets(TOKEN, null, null), target("1.0.0"));

    assertThat(files).containsOnlyKeys(".npmrc");
    assertThat(new String(files.get(".npmrc"), StandardCharsets.UTF_8)).contains(TOKEN);
  }

  @Test
  void credentialFiles_blankOrMultiLineToken_rejectedWithoutEchoingIt() {
    NpmPublisher publisher = publisher(REGISTRY);
    for (String token : new String[] {null, " ", "", "sekret\nextra", "sekret\r\nextra"}) {
      assertThatThrownBy(() ->
              publisher.credentialFiles(new PublishSecrets(token, null, null), target("1.0.0")))
          .isInstanceOf(PermanentPublishException.class)
          .hasMessage("npm token is missing or malformed")
          .satisfies(e -> assertThat(e.getMessage()).doesNotContain("sekret"));
    }
  }

  @Test
  void classify_exit0_isSucceededWithRegistryUrl() {
    PublishOutcome outcome =
        publisher(REGISTRY).classify(0, "npm notice\n+ emitkit-it-pkg@1.0.0\n");

    assertThat(outcome.status()).isEqualTo(Status.SUCCEEDED);
    assertThat(outcome.registryUrl()).isEqualTo("https://registry.npmjs.org/emitkit-it-pkg/1.0.0");
  }

  @Test
  void classify_exit0_scopedNameFromTheLastSuccessLine() {
    PublishOutcome outcome =
        publisher(REGISTRY + "/").classify(0, "+ @acme/old@0.9.0\n+ @acme/sdk@2.0.0\n");

    assertThat(outcome.status()).isEqualTo(Status.SUCCEEDED);
    assertThat(outcome.registryUrl()).isEqualTo("https://registry.npmjs.org/@acme/sdk/2.0.0");
  }

  @Test
  void classify_exit0_noSuccessLine_isSucceededWithNullUrl() {
    PublishOutcome outcome = publisher(REGISTRY).classify(0, "npm notice nothing to publish\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.SUCCEEDED, null));
  }

  @Test
  void classify_previouslyPublishedVersions_isSkipped() {
    PublishOutcome outcome =
        publisher(REGISTRY)
            .classify(
                1,
                "npm error code E403\n"
                    + "npm error 403 You cannot publish over the previously published versions:"
                    + " 1.0.0.\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.SKIPPED, null));
  }

  @Test
  void classify_EPUBLISHCONFLICT_isSkipped() {
    PublishOutcome outcome = publisher(REGISTRY).classify(1, "npm error code EPUBLISHCONFLICT\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.SKIPPED, null));
  }

  @Test
  void classify_alreadyPresent_isSkipped() {
    PublishOutcome outcome =
        publisher("http://verdaccio:4873")
            .classify(
                1,
                "npm error code E409\n"
                    + "npm error 409 Conflict - PUT http://verdaccio:4873/emitkit-it-pkg"
                    + " - this package is already present\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.SKIPPED, null));
  }

  @Test
  void classify_bareE403Unauthorised_isFailed() {
    PublishOutcome outcome =
        publisher(REGISTRY)
            .classify(
                1,
                "npm error code E403\n"
                    + "npm error 403 Forbidden - PUT https://registry.npmjs.org/x - You do not"
                    + " have permission to publish \"x\". Are you logged in as the correct user?\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void classify_badToken_E401_isFailed() {
    PublishOutcome outcome =
        publisher(REGISTRY)
            .classify(1, "npm error code E401\nnpm error Unable to authenticate, your token\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void classify_networkError_isFailed() {
    PublishOutcome outcome =
        publisher(REGISTRY)
            .classify(1, "npm error code ECONNREFUSED\nnpm error connect ECONNREFUSED\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void classify_nonZeroExit_neverSucceedsEvenWithASuccessLine() {
    PublishOutcome outcome = publisher(REGISTRY).classify(1, "+ emitkit-it-pkg@1.0.0\n");

    assertThat(outcome).isEqualTo(new PublishOutcome(Status.FAILED, null));
  }

  @Test
  void verifyPackage_versionMatches_passes() throws IOException {
    write("{\"name\":\"emitkit-it-pkg\",\"version\":\"1.0.0\"}");

    publisher(REGISTRY).verifyPackage(dir, target("1.0.0"));
  }

  @Test
  void verifyPackage_versionMismatch_namesBothVersionsOnly() throws IOException {
    write("{\"name\":\"emitkit-it-pkg\",\"version\":\"1.0.0\"}");

    assertThatThrownBy(() -> publisher(REGISTRY).verifyPackage(dir, target("2.0.0")))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("package.json version 1.0.0 does not match release 2.0.0");
  }

  @Test
  void verifyPackage_missingOrUnreadablePackageJson_rejected() {
    assertThatThrownBy(() -> publisher(REGISTRY).verifyPackage(dir, target("1.0.0")))
        .isInstanceOf(PermanentPublishException.class)
        .hasMessage("package.json is missing or unreadable");
  }

  @Test
  void packageSubdir_typescript_isSdkTypescript() {
    assertThat(publisher(REGISTRY).packageSubdir(PublishGenerator.TYPESCRIPT))
        .isEqualTo("sdk/typescript/");
  }

  @Test
  void npmPublisher_beanOnlyWhenSandboxEnabled() {
    new ApplicationContextRunner()
        .withUserConfiguration(Config.class)
        .run(ctx -> assertThat(ctx).doesNotHaveBean(NpmPublisher.class));
    new ApplicationContextRunner()
        .withUserConfiguration(Config.class)
        .withPropertyValues("emitkit.publish.sandbox.enabled=true")
        .run(ctx -> assertThat(ctx).hasSingleBean(NpmPublisher.class));
  }

  private static NpmPublisher publisher(String npmUrl) {
    return new NpmPublisher(
        new PublishRegistryProperties(
            new PublishRegistryProperties.Npm(npmUrl),
            new PublishRegistryProperties.Pypi(
                "https://upload.pypi.org/legacy/", "https://pypi.org/project/"),
            new PublishRegistryProperties.MavenCentral(
                "https://central.sonatype.com", "https://repo1.maven.org/maven2")));
  }

  private static PublishTarget target(String version) {
    return new PublishTarget(
        "job1", "org1", "acme/sdk", "sdk/v" + version, version, "sdk/typescript/", Map.of());
  }

  private static String npmrc(NpmPublisher publisher, String token) {
    return new String(
        publisher
            .credentialFiles(new PublishSecrets(token, null, null), target("1.0.0"))
            .get(".npmrc"),
        StandardCharsets.UTF_8);
  }

  private void write(String packageJson) throws IOException {
    Files.writeString(dir.resolve("package.json"), packageJson);
  }

  @Configuration(proxyBeanMethods = false)
  @Import(NpmPublisher.class)
  @EnableConfigurationProperties(PublishRegistryProperties.class)
  static class Config {}
}
