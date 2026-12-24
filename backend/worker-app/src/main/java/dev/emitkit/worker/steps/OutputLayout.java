package dev.emitkit.worker.steps;

import dev.emitkit.domain.SpecSource;

/** Where a spec source's generated output lives under the run's output directory. */
public final class OutputLayout {

  private OutputLayout() {}

  /**
   * The output directory of one spec source. The default source writes to the root; any other
   * source writes to a directory named after its slug.
   *
   * @param configOutputDir the project config's output directory
   * @param source the spec source
   * @return the directory, ending in {@code /}
   */
  public static String outputDir(String configOutputDir, SpecSource source) {
    if (source.isDefault()) {
      return configOutputDir;
    }
    String base = configOutputDir.endsWith("/") ? configOutputDir : configOutputDir + "/";
    return base + source.getSlug() + "/";
  }
}
