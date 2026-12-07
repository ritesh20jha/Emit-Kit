package dev.emitkit.gen.core;

import org.jspecify.annotations.Nullable;

/** Per-run switches for generators. PUB-02 later appends directPublishGenerators. */
public record GeneratorOptions(@Nullable String docsSiteBasePath, boolean generateTests) {

  /** What a context built with the five-argument constructor gets: no base path, no tests. */
  public static final GeneratorOptions DEFAULTS = new GeneratorOptions(null, false);
}
