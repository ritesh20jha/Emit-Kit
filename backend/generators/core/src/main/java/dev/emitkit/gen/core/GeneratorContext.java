package dev.emitkit.gen.core;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Settings shared by all generators for one run.
 *
 * <p>{@code outputDir} is the directory prefix for generated output, conventionally {@code
 * ".emitkit/"}. The default is applied where the project configuration is parsed, not here.
 *
 * @param outputDir relative directory prefix for generated output
 * @param version version stamped into generated packages
 * @param names package coordinates for each ecosystem
 * @param sdkLanguages SDK languages requested for this run
 * @param ai optional AI assistant for docs examples
 * @param options per-run generator switches; {@link GeneratorOptions#DEFAULTS} when none are set
 * @param templateOverrides user template overrides; {@link TemplateOverrides#NONE} when there are
 *     none
 */
public record GeneratorContext(
    String outputDir,
    String version,
    PackageNames names,
    List<String> sdkLanguages,
    Optional<DocsAiAssistant> ai,
    GeneratorOptions options,
    TemplateOverrides templateOverrides) {

  public GeneratorContext {
    Objects.requireNonNull(outputDir, "outputDir");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(names, "names");
    sdkLanguages = List.copyOf(Objects.requireNonNull(sdkLanguages, "sdkLanguages"));
    Objects.requireNonNull(ai, "ai");
    Objects.requireNonNull(options, "options");
    Objects.requireNonNull(templateOverrides, "templateOverrides");
  }

  /** A context with default options and no template overrides. */
  public GeneratorContext(
      String outputDir,
      String version,
      PackageNames names,
      List<String> sdkLanguages,
      Optional<DocsAiAssistant> ai) {
    this(
        outputDir,
        version,
        names,
        sdkLanguages,
        ai,
        GeneratorOptions.DEFAULTS,
        TemplateOverrides.NONE);
  }

  /** A copy of this context that runs with {@code options}. */
  public GeneratorContext withOptions(GeneratorOptions options) {
    return new GeneratorContext(
        outputDir, version, names, sdkLanguages, ai, options, templateOverrides);
  }

  /** A copy of this context that renders with {@code overrides}. */
  public GeneratorContext withTemplateOverrides(TemplateOverrides overrides) {
    return new GeneratorContext(outputDir, version, names, sdkLanguages, ai, options, overrides);
  }
}
