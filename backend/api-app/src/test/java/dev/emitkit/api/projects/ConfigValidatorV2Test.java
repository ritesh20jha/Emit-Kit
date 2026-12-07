package dev.emitkit.api.projects;

import static dev.emitkit.common.flags.FeatureFlag.OUTPUT_DOCS_SITE;
import static dev.emitkit.common.flags.FeatureFlag.OUTPUT_REACT_QUERY;
import static dev.emitkit.common.flags.FeatureFlag.SDK_CSHARP;
import static dev.emitkit.common.flags.FeatureFlag.SDK_GO;
import static dev.emitkit.common.flags.FeatureFlag.SDK_KOTLIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.emitkit.common.error.AppException;
import dev.emitkit.domain.BreakingGate;
import dev.emitkit.domain.LintFailOn;
import dev.emitkit.domain.OutputKind;
import dev.emitkit.domain.VersionStrategy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class ConfigValidatorV2Test {

  @Test
  void goLanguage_flagOff_rejectedOnSdkLanguages() {
    var e = catchThrowable(() -> ConfigValidator.check(req(sdk(), "go"), Set.of()));
    assertFieldError(e, "sdkLanguages", "go is not available.");
  }

  @Test
  void goLanguage_flagOn_withoutModulePath_namesGoModulePath() {
    var e = catchThrowable(() -> ConfigValidator.check(req(sdk(), "go"), Set.of(SDK_GO)));
    assertFieldError(e, "goModulePath", "goModulePath is required for go.");
  }

  @Test
  void postmanOutput_flagOff_rejectedOnOutputs() {
    var e = catchThrowable(() -> ConfigValidator.check(reqOutputs(OutputKind.POSTMAN), Set.of()));
    assertFieldError(e, "outputs", "POSTMAN is not available.");
  }

  @Test
  void reactQuery_withoutTypescript_rejected() {
    var e =
        catchThrowable(() ->
            ConfigValidator.check(
                request(
                    List.of(OutputKind.REACT_QUERY),
                    List.of("python"),
                    "pets",
                    null,
                    null,
                    null,
                    null,
                    null),
                Set.of(OUTPUT_REACT_QUERY)));
    assertFieldError(e, "outputs", "React Query hooks need the TypeScript SDK.");
  }

  @Test
  void reactQuery_withTypescriptButNoSdkOutput_rejected() {
    var e =
        catchThrowable(() ->
            ConfigValidator.check(
                reqOutputs(OutputKind.REACT_QUERY, "typescript"), Set.of(OUTPUT_REACT_QUERY)));
    assertFieldError(e, "outputs", "React Query hooks need the TypeScript SDK.");
  }

  @Test
  void reactQuery_flagOff_reportsOnlyNotAvailable() {
    var e =
        catchThrowable(() ->
            ConfigValidator.check(reqOutputs(OutputKind.REACT_QUERY, "typescript"), Set.of()));
    assertFieldError(e, "outputs", "REACT_QUERY is not available.");
  }

  @Test
  void reactQuery_withSdkAndTypescript_accepted() {
    assertThatCode(() ->
            ConfigValidator.check(
                req(List.of(OutputKind.SDK, OutputKind.REACT_QUERY), "typescript"),
                Set.of(OUTPUT_REACT_QUERY)))
        .doesNotThrowAnyException();
  }

  @Test
  void csharp_flagOn_withoutNugetPackageId_namesNugetPackageId() {
    var e = catchThrowable(() -> ConfigValidator.check(req(sdk(), "csharp"), Set.of(SDK_CSHARP)));
    assertFieldError(e, "nugetPackageId", "nugetPackageId is required for csharp.");
  }

  @Test
  void csharp_withSpaceInNugetPackageId_rejected() {
    var e = catchThrowable(() -> ConfigValidator.check(csharp("Acme Pets"), Set.of(SDK_CSHARP)));
    assertFieldError(e, "nugetPackageId", "nugetPackageId must be a NuGet ID such as Acme.Pets.");
  }

  @Test
  void kotlin_flagOn_withBothCoordinates_accepted() {
    assertThatCode(() -> ConfigValidator.check(kotlin("com.acme", "pets-kt"), Set.of(SDK_KOTLIN)))
        .doesNotThrowAnyException();
  }

  @Test
  void docsSiteBasePath_withoutLeadingSlash_rejected() {
    var e =
        catchThrowable(() -> ConfigValidator.check(docsSite("docs/"), Set.of(OUTPUT_DOCS_SITE)));
    assertFieldError(e, "docsSiteBasePath", "docsSiteBasePath must start with a slash.");
  }

  @Test
  void goModulePath_withQuote_rejected() {
    var e = catchThrowable(() -> ConfigValidator.check(go("github.com/acme/\"x"), Set.of(SDK_GO)));
    assertFieldError(
        e, "goModulePath", "goModulePath must be a module path such as github.com/acme/pets-sdk.");
  }

  @Test
  void goModulePath_withNewline_rejected() {
    var e = catchThrowable(() -> ConfigValidator.check(go("github.com/acme/x\n"), Set.of(SDK_GO)));
    assertFieldError(
        e, "goModulePath", "goModulePath must be a module path such as github.com/acme/pets-sdk.");
  }

  @Test
  void goModulePath_withSpace_rejected() {
    var e = catchThrowable(() -> ConfigValidator.check(go("github.com/acme x"), Set.of(SDK_GO)));
    assertFieldError(
        e, "goModulePath", "goModulePath must be a module path such as github.com/acme/pets-sdk.");
  }

  @Test
  void goModulePath_withDotDotSegment_rejected() {
    var e = catchThrowable(() -> ConfigValidator.check(go("github.com/../x"), Set.of(SDK_GO)));
    assertFieldError(
        e, "goModulePath", "goModulePath must be a module path such as github.com/acme/pets-sdk.");
  }

  @Test
  void kotlinArtifactId_startingWithDot_rejected() {
    var e =
        catchThrowable(() -> ConfigValidator.check(kotlin("com.acme", "..x"), Set.of(SDK_KOTLIN)));
    assertFieldError(
        e,
        "kotlinArtifactId",
        "kotlinArtifactId must contain only letters, digits, '.', '-' or '_'.");
  }

  @Test
  void v1Request_noFlags_accepted() {
    // Every flag off: a v1 config still saves.
    assertThatCode(() -> ConfigValidator.check(req(sdk(), "typescript"), Set.of()))
        .doesNotThrowAnyException();
  }

  private static void assertFieldError(Throwable thrown, String field, String message) {
    assertThat(thrown).isInstanceOf(AppException.class);
    assertThat(((AppException) thrown).extra().get("errors"))
        .isEqualTo(List.of(Map.of("field", field, "message", message)));
  }

  private static List<OutputKind> sdk() {
    return List.of(OutputKind.SDK);
  }

  private static ConfigRequest req(List<OutputKind> outputs, String... languages) {
    return request(outputs, List.of(languages), null, null, null, null, null, null);
  }

  private static ConfigRequest reqOutputs(OutputKind output, String... languages) {
    return req(List.of(output), languages);
  }

  private static ConfigRequest go(String goModulePath) {
    return request(sdk(), List.of("go"), null, goModulePath, null, null, null, null);
  }

  private static ConfigRequest csharp(String nugetPackageId) {
    return request(sdk(), List.of("csharp"), null, null, nugetPackageId, null, null, null);
  }

  private static ConfigRequest kotlin(String groupId, String artifactId) {
    return request(sdk(), List.of("kotlin"), null, null, null, groupId, artifactId, null);
  }

  private static ConfigRequest docsSite(String basePath) {
    return request(
        List.of(OutputKind.DOCS_SITE), List.of(), null, null, null, null, null, basePath);
  }

  /**
   * A valid v1 baseline with the v2 components set as given; the rest are null. {@code pypiName} is
   * the Python package name, needed only when python is in {@code languages}.
   */
  private static ConfigRequest request(
      List<OutputKind> outputs,
      List<String> languages,
      @Nullable String pypiName,
      @Nullable String goModulePath,
      @Nullable String nugetPackageId,
      @Nullable String kotlinGroupId,
      @Nullable String kotlinArtifactId,
      @Nullable String docsSiteBasePath) {
    return new ConfigRequest(
        outputs,
        languages,
        ".emitkit/",
        null,
        pypiName,
        "com.acme",
        "pets",
        VersionStrategy.EMITKIT_MANAGED,
        BreakingGate.ALLOW,
        LintFailOn.NEVER,
        "gemini",
        null,
        null,
        goModulePath,
        nugetPackageId,
        kotlinGroupId,
        kotlinArtifactId,
        docsSiteBasePath,
        null);
  }
}
