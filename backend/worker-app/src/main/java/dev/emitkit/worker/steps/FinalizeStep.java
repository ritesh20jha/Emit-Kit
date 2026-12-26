package dev.emitkit.worker.steps;

import static dev.emitkit.domain.StepName.FINALIZE;

import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.RunEvents;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.StepName;
import dev.emitkit.worker.pipeline.PipelineStep;
import dev.emitkit.worker.pipeline.RunContext;
import dev.emitkit.worker.pipeline.StepResult;
import java.time.InstantSource;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Marks the run SUCCESS, records the version it released and closes the log (spec v1 §5.1 step 11).
 * A version is recorded once per spec source, so a rerun adds no second row, and two sources may
 * both release the same version.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.worker.pipeline", name = "enabled", havingValue = "true")
public final class FinalizeStep implements PipelineStep {

  private final WorkDir workDir;
  private final GenerationRunRepository runs;
  private final SdkVersionRepository sdkVersions;
  private final TransactionTemplate transactions;
  private final RunEvents runEvents;
  private final InstantSource clock;

  @Autowired
  public FinalizeStep(
      WorkDir workDir,
      GenerationRunRepository runs,
      SdkVersionRepository sdkVersions,
      PlatformTransactionManager transactionManager,
      RunEvents runEvents) {
    this(workDir, runs, sdkVersions, transactionManager, runEvents, InstantSource.system());
  }

  FinalizeStep(
      WorkDir workDir,
      GenerationRunRepository runs,
      SdkVersionRepository sdkVersions,
      PlatformTransactionManager transactionManager,
      RunEvents runEvents,
      InstantSource clock) {
    this.workDir = workDir;
    this.runs = runs;
    this.sdkVersions = sdkVersions;
    this.transactions = new TransactionTemplate(transactionManager);
    this.runEvents = runEvents;
    this.clock = clock;
  }

  @Override
  public StepName name() {
    return FINALIZE;
  }

  @Override
  public StepResult execute(RunContext ctx) {
    GenerationRun run = ctx.run();
    String runId = run.getId();
    CalcVersionStep.Output calc =
        ctx.output(StepName.CALC_VERSION, CalcVersionStep.Output.class)
            .orElseThrow(() -> new IllegalStateException("CALC_VERSION saved no output"));
    boolean release = calc.changed() && !run.isDryRun();
    String changelog =
        release ? PrBody.changelog(CommitOutputStep.parseDiff(run.getDiffSummary())) : null;

    Optional<Recording> recording = finish(runId, ctx.source(), calc.version(), release, changelog);
    if (recording.isEmpty()) {
      // The run is already terminal: whoever finished it owns the log and the work dir.
      return new StepResult.Park();
    }
    if (recording.get() == Recording.ALREADY_RELEASED) {
      ctx.log()
          .warn(
              "Version "
                  + calc.version()
                  + " was already released by another run; not recorded again");
    }
    ctx.log().done();
    workDir.delete(runId);
    return new StepResult.Continue(
        new Output(calc.version(), recording.get() == Recording.RECORDED));
  }

  /**
   * In one transaction, on the locked run: sets SUCCESS and inserts the version when it is to be
   * released and not yet recorded. Empty, writing nothing, if the run has become terminal.
   */
  private Optional<Recording> finish(
      String runId, SpecSource source, String version, boolean release, String changelog) {
    return transactions.execute(tx ->
        runs.findByIdForUpdate(runId)
            .filter(run -> !run.getStatus().isTerminal())
            .map(run -> {
              run.setStatus(RunStatus.SUCCESS);
              run.setFinishedAt(clock.instant());
              runEvents.runFinished(run);
              return release
                  ? insertVersion(run, source, version, changelog)
                  : Recording.NOT_RELEASED;
            }));
  }

  /** Inserts the version unless the run's spec source already released it. */
  private Recording insertVersion(
      GenerationRun run, SpecSource source, String version, String changelog) {
    String sourceId = source.getId();
    if (sdkVersions.existsBySpecSourceIdAndVersion(sourceId, version)) {
      return Recording.ALREADY_RELEASED;
    }
    ChangeType changeType = Objects.requireNonNull(run.getChangeType(), "changed run has no type");
    SdkVersion release =
        new SdkVersion(
            null, run.getProjectId(), version, run.getId(), changeType, changelog, clock.instant());
    release.setSpecSourceId(sourceId);
    sdkVersions.save(release);
    return Recording.RECORDED;
  }

  /** What the run did with its version. */
  private enum Recording {
    /** A changed version, not yet released: its row was inserted. */
    RECORDED,
    /** A changed version that the run's spec source had already released: no row was inserted. */
    ALREADY_RELEASED,
    /** An unchanged version, or a dry run: nothing to record. */
    NOT_RELEASED
  }

  /** The version the run ended with, and whether this run recorded it. */
  public record Output(String version, boolean versionRecorded) {}
}
