package dev.emitkit.worker.support;

import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;

/** The default spec source every project gets, for tests that do not persist one. */
public final class DefaultSpecSource {

  private DefaultSpecSource() {}

  /**
   * A default source of {@code projectId}, reading {@code specPath} from the repository.
   *
   * @param projectId the project the source belongs to
   * @param specPath the spec path the project reads
   * @return an unsaved default source
   */
  public static SpecSource of(String projectId, String specPath) {
    return new SpecSource(
        null,
        projectId,
        "Default",
        SpecSource.DEFAULT_SLUG,
        SpecSourceKind.REPO_FILE,
        specPath,
        null);
  }
}
