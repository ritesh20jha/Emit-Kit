package dev.emitkit.api.projects;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A spec source as the API returns it. The auth header is never in it: {@code urlAuthHeaderSet} is
 * the only trace of a stored header.
 *
 * @param lastFetch the newest generation run of the source, or null when it has none
 */
public record SpecSourceView(
    @Schema(requiredMode = REQUIRED) String id,
    @Schema(requiredMode = REQUIRED) String projectId,
    @Schema(requiredMode = REQUIRED) String name,
    @Schema(requiredMode = REQUIRED) String slug,
    @Schema(requiredMode = REQUIRED) SpecSourceKind kind,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String specPath,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String url,
    @Schema(requiredMode = REQUIRED) boolean urlAuthHeaderSet,
    @Schema(
            requiredMode = REQUIRED,
            types = {"string", "null"})
        @Nullable String packageSuffix,
    @Schema(requiredMode = REQUIRED) boolean isDefault,
    @Schema(requiredMode = REQUIRED) Instant createdAt,
    @Schema(
            requiredMode = REQUIRED,
            types = {"object", "null"})
        @Nullable LastFetch lastFetch) {

  /** Builds the view of a stored source. */
  public static SpecSourceView of(SpecSource source, @Nullable LastFetch lastFetch) {
    return new SpecSourceView(
        source.getId(),
        source.getProjectId(),
        source.getName(),
        source.getSlug(),
        source.getKind(),
        source.getSpecPath(),
        source.getUrl(),
        source.getUrlAuthHeaderEnc() != null,
        source.getPackageSuffix(),
        source.isDefault(),
        source.getCreatedAt(),
        lastFetch);
  }

  /** The newest run of a source: its status, when it was created, and its id. */
  public record LastFetch(
      @Schema(requiredMode = REQUIRED) RunStatus status,
      @Schema(requiredMode = REQUIRED) Instant at,
      @Schema(requiredMode = REQUIRED) String runId) {}
}
