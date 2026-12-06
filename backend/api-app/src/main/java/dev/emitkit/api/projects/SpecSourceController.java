package dev.emitkit.api.projects;

import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * A project's spec sources. The list is ungated, because the default source's id is needed even
 * when {@code MULTI_SPEC} is off. Every write and the usage count need {@code MULTI_SPEC}.
 */
@RestController
@Tag(name = "Spec sources", description = "The API specs of a project.")
public class SpecSourceController {

  private final SpecSourceService sources;

  public SpecSourceController(SpecSourceService sources) {
    this.sources = sources;
  }

  @GetMapping("/api/v1/projects/{id}/spec-sources")
  @Operation(summary = "List a project's spec sources, the default first")
  public List<SpecSourceView> listSources(@PathVariable("id") String id) {
    return sources.list(id);
  }

  @PostMapping("/api/v1/projects/{id}/spec-sources")
  @ResponseStatus(HttpStatus.CREATED)
  @RequiresFlag(FeatureFlag.MULTI_SPEC)
  @Operation(summary = "Create a spec source")
  public SpecSourceView createSource(
      @PathVariable("id") String id, @Valid @RequestBody CreateSpecSourceRequest request) {
    return sources.create(id, request);
  }

  @PatchMapping("/api/v1/spec-sources/{sid}")
  @RequiresFlag(FeatureFlag.MULTI_SPEC)
  @Operation(summary = "Edit a spec source")
  public SpecSourceView updateSource(
      @PathVariable("sid") String sid, @Valid @RequestBody UpdateSpecSourceRequest request) {
    return sources.update(sid, request);
  }

  @DeleteMapping("/api/v1/spec-sources/{sid}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @RequiresFlag(FeatureFlag.MULTI_SPEC)
  @Operation(summary = "Remove a spec source with its runs and versions")
  public void deleteSource(
      @PathVariable("sid") String sid,
      @RequestParam(name = "confirm", defaultValue = "false") boolean confirm) {
    sources.delete(sid, confirm);
  }

  @GetMapping("/api/v1/spec-sources/{sid}/usage")
  @RequiresFlag(FeatureFlag.MULTI_SPEC)
  @Operation(summary = "Count the runs and released versions of a spec source")
  public SpecSourceUsage usage(@PathVariable("sid") String sid) {
    return sources.usage(sid);
  }
}
