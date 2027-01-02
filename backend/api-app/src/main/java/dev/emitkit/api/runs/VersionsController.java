package dev.emitkit.api.runs;

import dev.emitkit.api.access.Permission;
import dev.emitkit.api.projects.SpecSourceResolver;
import dev.emitkit.domain.SpecSource;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The SDK versions a project has published. */
@RestController
@Tag(name = "Versions", description = "The SDK versions a project has published.")
public class VersionsController {

  private final SpecSourceResolver resolver;
  private final VersionService versions;

  public VersionsController(SpecSourceResolver resolver, VersionService versions) {
    this.resolver = resolver;
    this.versions = versions;
  }

  @GetMapping("/api/v1/projects/{id}/versions")
  @Operation(summary = "List the published versions of a spec source, newest first")
  public List<VersionResponse> listVersions(
      @PathVariable("id") String id,
      @Parameter(description = "Versions of this spec source; the default source when absent")
          @RequestParam(name = "specSource", required = false)
          @Nullable String specSource) {
    SpecSource source = resolver.resolve(id, specSource, Permission.RUN_VIEW);
    return versions.list(source.getProjectId(), source.getId());
  }
}
