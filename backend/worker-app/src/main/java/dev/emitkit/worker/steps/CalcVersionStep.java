package dev.emitkit.worker.steps;

import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSnapshot;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.StepName;
import dev.emitkit.spec.diff.SpecDiff;
import dev.emitkit.spec.version.VersionCalculator;
import dev.emitkit.spec.version.VersionResult;
import dev.emitkit.spec.version.VersionStrategy;
import dev.emitkit.worker.pipeline.PipelineStep;
import dev.emitkit.worker.pipeline.RunContext;
import dev.emitkit.worker.pipeline.StepResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Chooses the version the run releases from the diff DIFF_SPEC stored and the latest version its
 * spec source released (spec v1 §5.1, step 5). The version and its change type are kept on the run.
 * Each spec source has its own version history.
 *
 * <p>A source with no released version here may still have releases in its output repo, for example
 * when it was connected again. Under {@link VersionStrategy#EMITKIT_MANAGED} the step then
 * continues from the highest tag of the source: {@code sdk/v} or {@code mcp/v} for the default
 * source, and {@code <slug>/sdk/v} or {@code <slug>/mcp/v} for any other, so it never reuses a
 * tagged version.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.worker.pipeline", name = "enabled", havingValue = "true")
public class CalcVersionStep implements PipelineStep {

  private static final VersionCalculator CALCULATOR = new VersionCalculator();
  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** What CALC_VERSION saves: the version, and whether it differs from the last one. */
  public record Output(String version, boolean changed) {}

  private final GenerationRunRepository runs;
  private final SpecSnapshotRepository snapshots;
  private final SdkVersionRepository sdkVersions;
  private final TransactionTemplate transactions;

  @Autowired
  public CalcVersionStep(
      GenerationRunRepository runs,
      SpecSnapshotRepository snapshots,
      SdkVersionRepository sdkVersions,
      PlatformTransactionManager transactionManager) {
    this.runs = runs;
    this.snapshots = snapshots;
    this.sdkVersions = sdkVersions;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  @Override
  public StepName name() {
    return StepName.CALC_VERSION;
  }

  @Override
  public StepResult execute(RunContext ctx) {
    GenerationRun run = ctx.run();
    SpecDiff diff =
        JSON.readValue(
            Objects.requireNonNull(run.getDiffSummary(), "DIFF_SPEC has saved no diff"),
            SpecDiff.class);
    SpecSource source = ctx.source();
    Optional<String> last =
        sdkVersions
            .findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(source.getId())
            .map(SdkVersion::getVersion);
    VersionStrategy strategy = VersionStrategy.valueOf(ctx.config().getVersionStrategy().name());
    Optional<String> tagged =
        last.isEmpty() && strategy == VersionStrategy.EMITKIT_MANAGED
            ? highestTaggedVersion(ctx)
            : Optional.empty();
    VersionResult result;
    if (tagged.isPresent()) {
      result = CALCULATOR.continueAfter(tagged.get());
      ctx.log().info(noReleaseMessage(source, tagged.get()));
    } else {
      result = CALCULATOR.next(strategy, last, diff, snapshot(run).getInfoVersion());
    }
    ChangeType changeType =
        result.changeType().map(change -> ChangeType.valueOf(change.name())).orElse(null);
    if (!save(run.getId(), result.version(), changeType)) {
      return new StepResult.Park();
    }
    return new StepResult.Continue(new Output(result.version(), result.changeType().isPresent()));
  }

  /**
   * In one transaction: stores the version and change type on the run. Returns false, and writes
   * nothing, if the run has become terminal.
   */
  private boolean save(String runId, String version, @Nullable ChangeType changeType) {
    Boolean saved =
        transactions.execute(tx ->
            runs.findByIdForUpdate(runId)
                .filter(run -> !run.getStatus().isTerminal())
                .map(run -> {
                  run.setSdkVersion(version);
                  run.setChangeType(changeType);
                  return true;
                })
                .orElse(false));
    return Boolean.TRUE.equals(saved);
  }

  /**
   * The log line for a source with no recorded release whose repo is tagged. The default source
   * keeps its v1 wording.
   */
  private static String noReleaseMessage(SpecSource source, String tagged) {
    String recorded =
        source.isDefault()
            ? "No release recorded for this project"
            : "No release recorded for spec source " + source.getSlug();
    return recorded
        + ", but its repo has v"
        + tagged
        + ": continuing from it with a breaking-change bump";
  }

  /**
   * The highest version tagged in the output repo, under the release tag prefixes of the run's spec
   * source.
   */
  private static Optional<String> highestTaggedVersion(RunContext ctx) {
    Project project = ctx.project();
    String repo =
        project.getOutputMode() == OutputMode.SEPARATE
            ? project.getOutputRepoFullName()
            : project.getRepoFullName();
    List<String> versions = new ArrayList<>();
    for (String prefix : List.of(ctx.source().tagPrefix("sdk"), ctx.source().tagPrefix("mcp"))) {
      for (String tag : ctx.vcs().listTags(repo, prefix)) {
        versions.add(tag.substring(prefix.length()));
      }
    }
    return VersionCalculator.highest(versions);
  }

  private SpecSnapshot snapshot(GenerationRun run) {
    String id = Objects.requireNonNull(run.getSpecSnapshotId(), "run has no spec snapshot");
    return snapshots
        .findById(id)
        .orElseThrow(() -> new IllegalStateException("spec snapshot not found: " + id));
  }
}
