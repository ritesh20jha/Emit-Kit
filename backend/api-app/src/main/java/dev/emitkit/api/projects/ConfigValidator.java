package dev.emitkit.api.projects;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.OutputKind;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Checks a config request against the rules the generators depend on. Every violation is collected
 * before the check fails, so one response names each field that is wrong, once.
 */
final class ConfigValidator {

  /** The only AI provider the worker supports (spec section 6.1); a blank one is stored as this. */
  static final String DEFAULT_PROVIDER = "gemini";

  private static final Set<String> LANGUAGES = Set.of("typescript", "python", "java");

  /** The languages that exist only behind a flag, each with the flag that turns it on. */
  private static final Map<String, FeatureFlag> FLAGGED_LANGUAGES =
      Map.of(
          "go", FeatureFlag.SDK_GO,
          "csharp", FeatureFlag.SDK_CSHARP,
          "kotlin", FeatureFlag.SDK_KOTLIN);

  /** The outputs that exist only behind a flag, each with the flag that turns it on. */
  private static final Map<OutputKind, FeatureFlag> FLAGGED_OUTPUTS =
      Map.of(
          OutputKind.POSTMAN, FeatureFlag.OUTPUT_POSTMAN,
          OutputKind.MOCK, FeatureFlag.OUTPUT_MOCK,
          OutputKind.REACT_QUERY, FeatureFlag.OUTPUT_REACT_QUERY,
          OutputKind.DOCS_SITE, FeatureFlag.OUTPUT_DOCS_SITE);

  private static final Pattern NPM_SCOPE = Pattern.compile("^[a-z0-9-~][a-z0-9-._~]*$");
  private static final Pattern GO_MODULE_PATH =
      Pattern.compile("^[A-Za-z0-9.\\-_~]+(/[A-Za-z0-9.\\-_~]+)*$");
  private static final Pattern NUGET_PACKAGE_ID =
      Pattern.compile("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_\\-]+)*$");
  private static final Pattern KOTLIN_GROUP_ID =
      Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*(\\.[A-Za-z_][A-Za-z0-9_]*)*$");
  private static final Pattern KOTLIN_ARTIFACT_ID =
      Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_.\\-]*$");

  private static final String GO_MODULE_PATH_MESSAGE =
      "goModulePath must be a module path such as github.com/acme/pets-sdk.";

  /** The width of the project_configs text columns in V2__projects.sql. */
  private static final int TEXT_MAX = 255;

  private ConfigValidator() {}

  /**
   * Fails when the request breaks a rule. The error shape matches bean validation: a {@code errors}
   * list of {@code field} and {@code message} entries.
   *
   * @throws AppException VALIDATION_FAILED listing every invalid field
   */
  static void check(ConfigRequest request, Set<FeatureFlag> enabled) {
    List<Map<String, String>> errors = new ArrayList<>();
    checkSdk(request, enabled, errors);
    checkOutputs(request, enabled, errors);
    checkOutputDir(request.outputDir(), errors);
    checkProvider(request.aiProvider(), errors);
    checkLength(errors, "npmScope", request.npmScope());
    checkLength(errors, "pypiName", request.pypiName());
    checkLength(errors, "mavenGroupId", request.mavenGroupId());
    checkLength(errors, "mavenArtifactId", request.mavenArtifactId());
    checkLength(errors, "aiModel", request.aiModel());
    checkLength(errors, "goModulePath", request.goModulePath());
    checkLength(errors, "nugetPackageId", request.nugetPackageId());
    checkLength(errors, "kotlinGroupId", request.kotlinGroupId());
    checkLength(errors, "kotlinArtifactId", request.kotlinArtifactId());
    checkLength(errors, "docsSiteBasePath", request.docsSiteBasePath());
    checkDocsSiteBasePath(request.docsSiteBasePath(), errors);
    if (!errors.isEmpty()) {
      throw new AppException(
          ErrorCode.VALIDATION_FAILED,
          "Request validation failed.",
          Map.of("errors", errors),
          null);
    }
  }

  private static void checkSdk(
      ConfigRequest request, Set<FeatureFlag> enabled, List<Map<String, String>> errors) {
    if (request.outputs().stream().anyMatch(Objects::isNull)) {
      error(errors, "outputs", "outputs must not contain null.");
    }
    List<String> languages = sdkLanguages(request);
    if (request.outputs().contains(OutputKind.SDK) && languages.isEmpty()) {
      error(errors, "sdkLanguages", "An SDK output needs at least one language.");
    }
    for (String language : languages) {
      if (language == null) {
        error(errors, "sdkLanguages", "sdkLanguages must not contain null.");
      } else if (!LANGUAGES.contains(language) && !FLAGGED_LANGUAGES.containsKey(language)) {
        error(errors, "sdkLanguages", "Unknown SDK language: " + language + ".");
      } else if (FLAGGED_LANGUAGES.containsKey(language)
          && !enabled.contains(FLAGGED_LANGUAGES.get(language))) {
        error(errors, "sdkLanguages", language + " is not available.");
      }
    }
    if (languages.contains("typescript")) {
      checkNpmScope(request.npmScope(), errors);
    }
    if (languages.contains("python") && isBlank(request.pypiName())) {
      error(errors, "pypiName", "pypiName is required for python.");
    }
    if (languages.contains("java")) {
      if (isBlank(request.mavenGroupId())) {
        error(errors, "mavenGroupId", "mavenGroupId is required for java.");
      }
      if (isBlank(request.mavenArtifactId())) {
        error(errors, "mavenArtifactId", "mavenArtifactId is required for java.");
      }
    }
    checkFlaggedSdk(request, languages, enabled, errors);
  }

  /**
   * Package coordinates of the flagged languages. Each language is checked only when it is in
   * {@code sdkLanguages} and its flag is on, so a disabled language reports one error and no more.
   */
  private static void checkFlaggedSdk(
      ConfigRequest request,
      List<String> languages,
      Set<FeatureFlag> enabled,
      List<Map<String, String>> errors) {
    if (languages.contains("go") && enabled.contains(FeatureFlag.SDK_GO)) {
      requirePackage(errors, "goModulePath", request.goModulePath(), "go");
      checkGoModulePath(request.goModulePath(), errors);
    }
    if (languages.contains("csharp") && enabled.contains(FeatureFlag.SDK_CSHARP)) {
      requirePackage(errors, "nugetPackageId", request.nugetPackageId(), "csharp");
      checkFormat(
          errors,
          "nugetPackageId",
          request.nugetPackageId(),
          NUGET_PACKAGE_ID,
          "nugetPackageId must be a NuGet ID such as Acme.Pets.");
    }
    if (languages.contains("kotlin") && enabled.contains(FeatureFlag.SDK_KOTLIN)) {
      requirePackage(errors, "kotlinGroupId", request.kotlinGroupId(), "kotlin");
      checkFormat(
          errors,
          "kotlinGroupId",
          request.kotlinGroupId(),
          KOTLIN_GROUP_ID,
          "kotlinGroupId must be a package name such as com.acme.");
      requirePackage(errors, "kotlinArtifactId", request.kotlinArtifactId(), "kotlin");
      checkFormat(
          errors,
          "kotlinArtifactId",
          request.kotlinArtifactId(),
          KOTLIN_ARTIFACT_ID,
          "kotlinArtifactId must contain only letters, digits, '.', '-' or '_'.");
    }
  }

  /**
   * A Go module path must match the pattern and must not contain a {@code .} or {@code ..} segment,
   * because the generated paths are built from it.
   */
  private static void checkGoModulePath(@Nullable String path, List<Map<String, String>> errors) {
    if (path == null || path.isBlank()) {
      return;
    }
    boolean dotSegment =
        Arrays.stream(path.split("/", -1)).anyMatch(s -> s.equals(".") || s.equals(".."));
    if (!GO_MODULE_PATH.matcher(path).matches() || dotSegment) {
      error(errors, "goModulePath", GO_MODULE_PATH_MESSAGE);
    }
  }

  /** A required package field: it must be present once its language is usable. */
  private static void requirePackage(
      List<Map<String, String>> errors, String field, @Nullable String value, String language) {
    if (isBlank(value)) {
      error(errors, field, field + " is required for " + language + ".");
    }
  }

  /** A non-blank package field must match its pattern. The message names the field. */
  private static void checkFormat(
      List<Map<String, String>> errors,
      String field,
      @Nullable String value,
      Pattern pattern,
      String message) {
    if (value != null && !value.isBlank() && !pattern.matcher(value).matches()) {
      error(errors, field, message);
    }
  }

  /**
   * Outputs that exist only behind a flag, and the React Query rule. React Query builds on the
   * TypeScript SDK, so it needs the SDK output with TypeScript; the rule applies only once the
   * React Query flag is on, so a disabled output reports just that it is not available.
   */
  private static void checkOutputs(
      ConfigRequest request, Set<FeatureFlag> enabled, List<Map<String, String>> errors) {
    for (OutputKind output : request.outputs()) {
      if (output != null
          && FLAGGED_OUTPUTS.containsKey(output)
          && !enabled.contains(FLAGGED_OUTPUTS.get(output))) {
        error(errors, "outputs", output.name() + " is not available.");
      }
    }
    if (request.outputs().contains(OutputKind.REACT_QUERY)
        && enabled.contains(FeatureFlag.OUTPUT_REACT_QUERY)
        && !(request.outputs().contains(OutputKind.SDK)
            && sdkLanguages(request).contains("typescript"))) {
      error(errors, "outputs", "React Query hooks need the TypeScript SDK.");
    }
  }

  /** When set, the docs base path must start with a slash. Its length is checked elsewhere. */
  private static void checkDocsSiteBasePath(
      @Nullable String basePath, List<Map<String, String>> errors) {
    if (basePath != null && !basePath.isBlank() && !basePath.startsWith("/")) {
      error(errors, "docsSiteBasePath", "docsSiteBasePath must start with a slash.");
    }
  }

  private static List<String> sdkLanguages(ConfigRequest request) {
    return request.sdkLanguages() == null ? List.of() : request.sdkLanguages();
  }

  /** The npm scope may be empty or absent; when set it must match the npm name rule. */
  private static void checkNpmScope(@Nullable String scope, List<Map<String, String>> errors) {
    if (scope == null || scope.isEmpty()) {
      return;
    }
    if (!NPM_SCOPE.matcher(scope).matches()) {
      error(errors, "npmScope", "npmScope must be lowercase letters, digits, '-' or '.'.");
    }
  }

  private static void checkOutputDir(String outputDir, List<Map<String, String>> errors) {
    String problem = outputDirProblem(outputDir);
    if (problem != null) {
      error(errors, "outputDir", problem);
    }
  }

  /**
   * The first rule the output directory breaks, or null when it is usable. The generators build
   * paths as {@code outputDir + "sdk/..."} and the VCS matches them by prefix, so the directory
   * must be a clean relative path: slash-separated, with no empty, {@code .} or {@code ..} segment.
   */
  private static @Nullable String outputDirProblem(String outputDir) {
    if (outputDir.contains("\\")) {
      return "outputDir must use '/' separators, not backslashes.";
    }
    if (outputDir.startsWith("/")) {
      return "outputDir must be relative, without a leading slash.";
    }
    if (!outputDir.endsWith("/")) {
      return "outputDir must end with a slash.";
    }
    if (outputDir.codePointCount(0, outputDir.length()) > TEXT_MAX) {
      return "outputDir must be at most " + TEXT_MAX + " characters.";
    }
    // The trailing slash is the only one allowed; every segment before it must be a real name.
    for (String segment : outputDir.substring(0, outputDir.length() - 1).split("/", -1)) {
      if (segment.isEmpty()) {
        return "outputDir must not contain empty segments.";
      }
      if (segment.equals(".")) {
        return "outputDir must not contain '.' segments.";
      }
      if (segment.equals("..")) {
        return "outputDir must not contain '..' segments.";
      }
    }
    return null;
  }

  /** A blank provider means the default; any other value must be the one supported provider. */
  private static void checkProvider(@Nullable String provider, List<Map<String, String>> errors) {
    if (!isBlank(provider) && !DEFAULT_PROVIDER.equals(provider)) {
      error(errors, "aiProvider", "aiProvider must be \"gemini\", the only supported provider.");
    }
  }

  /** A value longer than its column is refused here, not by the database. */
  private static void checkLength(
      List<Map<String, String>> errors, String field, @Nullable String value) {
    if (value != null && value.codePointCount(0, value.length()) > TEXT_MAX) {
      error(errors, field, field + " must be at most " + TEXT_MAX + " characters.");
    }
  }

  private static void error(List<Map<String, String>> errors, String field, String message) {
    errors.add(Map.of("field", field, "message", message));
  }

  private static boolean isBlank(@Nullable String value) {
    return value == null || value.isBlank();
  }
}
