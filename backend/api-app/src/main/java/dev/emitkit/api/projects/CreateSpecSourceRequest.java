package dev.emitkit.api.projects;

import dev.emitkit.domain.SpecSourceKind;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/**
 * The fields of a new spec source. {@code specPath} is for a {@code REPO_FILE} source; {@code url}
 * and {@code urlAuthHeader} are for a {@code URL} source. The service checks which of them each
 * kind takes.
 */
public record CreateSpecSourceRequest(
    @NotBlank @Size(max = 100) String name,
    @NotNull String slug,
    @NotNull SpecSourceKind kind,
    @Schema(types = {"string", "null"}) @Nullable String specPath,
    @Schema(types = {"string", "null"}) @Nullable String url,
    @Schema(types = {"string", "null"}) @Nullable String urlAuthHeader,
    @Schema(types = {"string", "null"}) @Nullable String packageSuffix) {

  /** Hides the header, so a logged request never shows the secret. */
  @Override
  public String toString() {
    return "CreateSpecSourceRequest[name="
        + name
        + ", slug="
        + slug
        + ", kind="
        + kind
        + ", specPath="
        + specPath
        + ", url="
        + url
        + ", urlAuthHeader=***, packageSuffix="
        + packageSuffix
        + "]";
  }
}
