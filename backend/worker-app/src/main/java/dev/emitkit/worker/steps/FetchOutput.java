package dev.emitkit.worker.steps;

import java.util.Map;
import org.springframework.lang.Nullable;

/**
 * What FETCH_SPEC saves: the commit the spec was read at, its content, and the template overrides
 * read at that commit (empty when TEMPLATE_OVERRIDES is off). PARSE_SPEC drops the content once the
 * snapshot is stored, so a run that finished parsing keeps the commit sha and the overrides. The
 * worker keeps the overrides only until COMMIT_OUTPUT is saved or it ends the run: then they are
 * emptied, and the commit sha stays. Nothing is regenerated after COMMIT_OUTPUT, and a failed run
 * is not resumed.
 *
 * @param templateOverrides the override files by repository path; null, as in a row written before
 *     this field existed, reads as empty
 */
public record FetchOutput(
    String commitSha, @Nullable String content, Map<String, String> templateOverrides) {

  public FetchOutput {
    if (templateOverrides == null) {
      templateOverrides = Map.of();
    }
  }

  public FetchOutput(String commitSha, @Nullable String content) {
    this(commitSha, content, Map.of());
  }
}
