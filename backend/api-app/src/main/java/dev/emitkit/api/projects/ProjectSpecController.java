package dev.emitkit.api.projects;

import dev.emitkit.api.auth.CurrentUser;
import dev.emitkit.api.auth.EmitKitUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The API spec of a project: read and save, held in the project's repository. Snapshots and diffs
 * are in {@code dev.emitkit.api.spec}.
 */
@RestController
@RequestMapping("/api/v1/projects/{id}/spec")
@Tag(name = "Project spec", description = "The API spec of a project, its snapshots and diffs.")
public class ProjectSpecController {

  private final SpecService specs;

  public ProjectSpecController(SpecService specs) {
    this.specs = specs;
  }

  @GetMapping
  @Operation(summary = "Read the current spec of a project, or of one of its spec sources")
  public SpecResponse getSpec(
      @PathVariable("id") String id,
      @Parameter(description = "Read the spec of this spec source; the default source when absent")
          @RequestParam(name = "specSource", required = false)
          @Nullable String specSource) {
    return specs.get(id, specSource);
  }

  @PutMapping
  @Operation(summary = "Save the spec, optionally starting a generation run")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Saved; runId is set when a generation run was started"),
    @ApiResponse(
        responseCode = "202",
        description = "Saved, but the generation run could not be started; see runError")
  })
  public ResponseEntity<SaveSpecResponse> saveSpec(
      @PathVariable("id") String id,
      @Valid @RequestBody SaveSpecRequest request,
      @Parameter(description = "Save the spec of this spec source; the default source when absent")
          @RequestParam(name = "specSource", required = false)
          @Nullable String specSource,
      @CurrentUser EmitKitUser user) {
    SaveSpecResponse saved = specs.save(id, request, user.userId(), specSource);
    HttpStatus status = saved.runError() == null ? HttpStatus.OK : HttpStatus.ACCEPTED;
    return ResponseEntity.status(status).body(saved);
  }
}
