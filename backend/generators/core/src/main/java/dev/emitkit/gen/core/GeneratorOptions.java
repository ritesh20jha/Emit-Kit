package dev.emitkit.gen.core;

import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Per-run switches for generators.
 *
 * @param docsSiteBasePath base path for the docs site, or {@code null} when none is set
 * @param generateTests whether generated SDKs include tests
 * @param directPublishGenerators generators published straight to their registry per spec source;
 *     the Workflows generator omits their CI publish workflow. Copied on construction; never {@code
 *     null}, and empty unless direct publish is in use.
 */
public record GeneratorOptions(
    @Nullable String docsSiteBasePath,
    boolean generateTests,
    Set<GeneratorId> directPublishGenerators) {

  /** What a context built with the five-argument constructor gets: no base path, no tests. */
  public static final GeneratorOptions DEFAULTS = new GeneratorOptions(null, false);

  public GeneratorOptions {
    directPublishGenerators =
        Set.copyOf(Objects.requireNonNull(directPublishGenerators, "directPublishGenerators"));
  }

  /** Options with no direct-published generators. */
  public GeneratorOptions(@Nullable String docsSiteBasePath, boolean generateTests) {
    this(docsSiteBasePath, generateTests, Set.of());
  }
}
