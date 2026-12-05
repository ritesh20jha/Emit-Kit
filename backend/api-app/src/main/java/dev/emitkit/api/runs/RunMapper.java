package dev.emitkit.api.runs;

import dev.emitkit.api.runs.StepState.StepStatus;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunLogRepository;
import dev.emitkit.domain.GenerationRunStep;
import dev.emitkit.domain.GenerationRunStepRepository;
import dev.emitkit.domain.LintResultRepository;
import dev.emitkit.domain.RunApprovalRepository;
import dev.emitkit.domain.RunArtifactRepository;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.SeverityCount;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.StepRunStatus;
import dev.emitkit.domain.StepSpan;
import dev.emitkit.domain.User;
import dev.emitkit.domain.UserRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Builds the API views of a run from its row and the rows that hang off it. */
@Component
class RunMapper {

  private final GenerationRunLogRepository logs;
  private final GenerationRunStepRepository stepRows;
  private final LintResultRepository lintResults;
  private final RunApprovalRepository approvals;
  private final RunArtifactRepository artifacts;
  private final UserRepository users;

  RunMapper(
      GenerationRunLogRepository logs,
      GenerationRunStepRepository stepRows,
      LintResultRepository lintResults,
      RunApprovalRepository approvals,
      RunArtifactRepository artifacts,
      UserRepository users) {
    this.logs = logs;
    this.stepRows = stepRows;
    this.lintResults = lintResults;
    this.approvals = approvals;
    this.artifacts = artifacts;
    this.users = users;
  }

  RunSummary toSummary(GenerationRun run) {
    return new RunSummary(
        run.getId(),
        run.getStatus(),
        run.getTrigger(),
        run.isDryRun(),
        run.getSdkVersion(),
        elapsedMs(run.getStartedAt(), run.getFinishedAt()),
        run.getPrNumber(),
        run.getPrUrl(),
        run.getCreatedAt(),
        run.getSourceRef(),
        run.getPreviewPrNumber());
  }

  RunDetail toDetail(GenerationRun run) {
    String runId = run.getId();
    return new RunDetail(
        runId,
        run.getProjectId(),
        run.getStatus(),
        run.getTrigger(),
        run.isDryRun(),
        run.getCurrentStep(),
        steps(run),
        run.getFailureCode(),
        run.getFailureMessage(),
        run.getCommitSha(),
        run.getSdkVersion(),
        run.getChangeType(),
        null,
        lintCounts(runId),
        approval(runId),
        run.getBranchName(),
        run.getPrUrl(),
        run.getParentRunId(),
        run.getCreatedAt(),
        run.getStartedAt(),
        run.getFinishedAt(),
        artifacts.findByRunId(runId).isPresent(),
        run.getSourceRef(),
        run.getPreviewPrNumber());
  }

  /**
   * Steps before the current one are DONE with log lines, else SKIPPED. A step's duration comes
   * from its row in {@code generation_run_steps} when the row can give one, else from its log span.
   */
  private List<StepState> steps(GenerationRun run) {
    String runId = run.getId();
    Map<StepName, StepSpan> spans =
        logs.findStepSpans(runId).stream()
            .collect(Collectors.toMap(StepSpan::step, Function.identity()));
    Map<StepName, GenerationRunStep> rows =
        stepRows.findByKeyRunId(runId).stream()
            .collect(Collectors.toMap(row -> row.getKey().getStep(), Function.identity()));
    StepName current = run.getCurrentStep();
    int currentIndex = current == null ? -1 : current.ordinal();
    return Arrays.stream(StepName.values())
        .map(step -> {
          StepSpan span = spans.get(step);
          Long durationMs = durationMs(run.getStatus(), rows.get(step), span);
          return new StepState(
              step,
              stepStatus(run.getStatus(), run.isDryRun(), step, currentIndex, span != null),
              durationMs);
        })
        .toList();
  }

  private static StepStatus stepStatus(
      RunStatus runStatus, boolean dryRun, StepName step, int currentIndex, boolean hasLogs) {
    if (runStatus == RunStatus.SUCCESS) {
      // A dry run generates and checks but never commits, so its commit step is skipped.
      return dryRun && step == StepName.COMMIT_OUTPUT ? StepStatus.SKIPPED : StepStatus.DONE;
    }
    int index = step.ordinal();
    if (index < currentIndex) {
      return hasLogs ? StepStatus.DONE : StepStatus.SKIPPED;
    }
    if (index == currentIndex) {
      boolean stopped = runStatus == RunStatus.FAILED || runStatus == RunStatus.CANCELLED;
      return stopped ? StepStatus.FAILED : StepStatus.RUNNING;
    }
    return StepStatus.PENDING;
  }

  private LintCounts lintCounts(String runId) {
    int errors = 0;
    int warnings = 0;
    int infos = 0;
    for (SeverityCount count : lintResults.countBySeverity(runId)) {
      switch (count.severity()) {
        case ERROR -> errors = Math.toIntExact(count.count());
        case WARNING -> warnings = Math.toIntExact(count.count());
        case INFO -> infos = Math.toIntExact(count.count());
      }
    }
    return new LintCounts(errors, warnings, infos);
  }

  /** The approval view, or null when the run has no approval gate. */
  private @Nullable ApprovalView approval(String runId) {
    return approvals
        .findByRunId(runId)
        .map(a ->
            new ApprovalView(
                a.getDecision(), loginOf(a.getDecidedBy()), a.getComment(), a.getDecidedAt()))
        .orElse(null);
  }

  private @Nullable String loginOf(@Nullable String userId) {
    return userId == null ? null : users.findById(userId).map(User::getLogin).orElse(null);
  }

  /**
   * The step row's duration when the row can give one, else the log span's. A SKIPPED row records
   * no work, so it counts as no row. An open row (still RUNNING) is null while its run is live,
   * since the step is running or parked. On a finished run it can stay open after a rejection,
   * cancel, exhausted retries or crash, so the log span stands in.
   */
  private static @Nullable Long durationMs(
      RunStatus runStatus, @Nullable GenerationRunStep row, @Nullable StepSpan span) {
    if (row != null && row.getStatus() != StepRunStatus.SKIPPED) {
      if (row.getFinishedAt() != null) {
        return elapsedMs(row.getStartedAt(), row.getFinishedAt());
      }
      if (!runStatus.isTerminal()) {
        return null;
      }
    }
    return span == null ? null : elapsedMs(span.first(), span.last());
  }

  private static @Nullable Long elapsedMs(@Nullable Instant from, @Nullable Instant to) {
    return from == null || to == null ? null : Duration.between(from, to).toMillis();
  }
}
