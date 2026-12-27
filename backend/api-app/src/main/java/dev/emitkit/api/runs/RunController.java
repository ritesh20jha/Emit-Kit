package dev.emitkit.api.runs;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.auth.CurrentUser;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.api.common.Page;
import dev.emitkit.api.projects.SpecSourceResolver;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.spec.lint.LintIssue;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Runs: list, start, read, cancel, rerun, approve them, and read their lint findings. */
@RestController
@Tag(name = "Runs", description = "Generation runs: start, read, cancel, rerun and approve them.")
public class RunController {

  private final RunService runs;
  private final SpecSourceResolver resolver;
  private final RunFilesService runFiles;

  public RunController(RunService runs, SpecSourceResolver resolver, RunFilesService runFiles) {
    this.runs = runs;
    this.resolver = resolver;
    this.runFiles = runFiles;
  }

  @GetMapping("/api/v1/projects/{id}/runs")
  @Operation(summary = "List the runs of a project, newest first, one page at a time")
  public Page<RunSummary> listRuns(
      @PathVariable("id") String id,
      @Parameter(description = "Only runs of this spec source; the default source when absent")
          @RequestParam(name = "specSource", required = false)
          @Nullable String specSource,
      @RequestParam(name = "cursor", required = false) @Nullable String cursor,
      @RequestParam(name = "limit", required = false) @Nullable Integer limit,
      @Parameter(description = "Only runs with this status")
          @RequestParam(name = "status", required = false)
          @Nullable RunStatus status,
      @Parameter(description = "Only runs started by this trigger")
          @RequestParam(name = "trigger", required = false)
          @Nullable RunTrigger trigger) {
    SpecSource source = resolver.resolve(id, specSource, Permission.RUN_VIEW);
    return runs.list(id, source.getId(), status, trigger, cursor, limit);
  }

  @PostMapping("/api/v1/projects/{id}/runs")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "Start a generation run for a project")
  public RunDetail startRun(
      @PathVariable("id") String id, @Valid @RequestBody TriggerRunRequest request) {
    SpecSource source = resolver.resolve(id, request.specSourceId(), Permission.RUN_TRIGGER);
    GenerationRun run =
        runs.create(
            source,
            RunTrigger.MANUAL,
            request.dryRun(),
            OrgAccessService.currentUserIdOrNull(),
            null);
    return runs.detail(run);
  }

  @GetMapping("/api/v1/runs/{runId}")
  @Operation(summary = "Read one run")
  public RunDetail getRun(@PathVariable("runId") String runId) {
    return runs.detail(runs.require(runId, Permission.RUN_VIEW));
  }

  @PostMapping("/api/v1/runs/{runId}/cancel")
  @Operation(summary = "Cancel a run that has not finished")
  public RunDetail cancelRun(@PathVariable("runId") String runId) {
    GenerationRun run = runs.require(runId, Permission.RUN_CANCEL);
    return runs.detail(runs.cancel(run.getId()));
  }

  @PostMapping("/api/v1/runs/{runId}/rerun")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "Start a new run with the same spec as this one")
  public RunDetail rerunRun(@PathVariable("runId") String runId, @CurrentUser EmitKitUser user) {
    GenerationRun source = runs.require(runId, Permission.RUN_RERUN);
    return runs.detail(runs.rerun(source.getId(), user.userId()));
  }

  @PostMapping("/api/v1/runs/{runId}/approval")
  @Operation(summary = "Approve or reject a run that is awaiting approval")
  public RunDetail decideApproval(
      @PathVariable("runId") String runId,
      @Valid @RequestBody ApprovalRequest request,
      @CurrentUser EmitKitUser user) {
    GenerationRun run = runs.require(runId, Permission.RUN_APPROVE);
    return runs.detail(
        runs.decideApproval(run.getId(), user.userId(), request.decision(), request.comment()));
  }

  @GetMapping("/api/v1/runs/{runId}/lint")
  @Operation(summary = "List the lint issues found in the spec of a run")
  public List<LintIssue> listRunLint(@PathVariable("runId") String runId) {
    return runFiles.lint(runId);
  }
}
