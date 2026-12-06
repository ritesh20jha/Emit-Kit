package dev.emitkit.api.projects;

import dev.emitkit.domain.SpecSourceKind;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/**
 * The fields to change on a spec source. A null field is kept. An empty {@code urlAuthHeader} or
 * {@code packageSuffix} clears that field. {@code slug} and {@code kind} are fixed at creation, so
 * the service rejects a body that sends either.
 */
public record UpdateSpecSourceRequest(
    @Size(max = 100) @Schema(types = {"string", "null"}) @Nullable String name,
    @Schema(types = {"string", "null"}) @Nullable String slug,
    @Schema(types = {"string", "null"}) @Nullable SpecSourceKind kind,
    @Schema(types = {"string", "null"}) @Nullable String specPath,
    @Schema(types = {"string", "null"}) @Nullable String url,
    @Schema(
            types = {"string", "null"},
            description = "Absent or null keeps the stored value; an empty string clears it.")
        @Nullable String urlAuthHeader,
    @Schema(
            types = {"string", "null"},
            description = "Absent or null keeps the stored value; an empty string clears it.")
        @Nullable String packageSuffix) {

  /** Hides the header, so a logged request never shows the secret. */
  @Override
  public String toString() {
    return "UpdateSpecSourceRequest[name="
        + name
        + ", specPath="
        + specPath
        + ", url="
        + url
        + ", urlAuthHeader=***, packageSuffix="
        + packageSuffix
        + "]";
  }
}
