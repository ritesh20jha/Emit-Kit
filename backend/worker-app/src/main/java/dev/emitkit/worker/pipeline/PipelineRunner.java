package dev.emitkit.worker.pipeline;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunEvents;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.StepRunStatus;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.worker.logs.RunLoggerFactory;
import dev.emitkit.worker.steps.RunGeneratorsStep;
import dev.emitkit.worker.steps.WorkDir;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs a generation run's steps in {@link StepName} order (spec v1 §5.1). Each write is its own
 * transaction, so a run that stopped partway resumes at the first step without a saved output.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.worker.pipeline", name = "enabled", havingValue = "true")
public class PipelineRunner {

  private static final Logger LOG = LoggerFactory.getLogger(PipelineRunner.class);

  /** Fails a run whose spec source is missing, before any step runs. */
  private static final StepResult.Fail MISSING_SOURCE =
      new StepResult.Fail(ErrorCode.SPEC_NOT_FOUND, "spec source missing");

  private static final EnumSet<StepName> FILE_STEPS =
      EnumSet.range(StepName.RUN_GENERATORS, StepName.PACKAGE_ARTIFACT);

  private final Map<StepName, PipelineStep> steps;
  private final GenerationRunRepository runs;
  private final ProjectRepository projects;
  private final ProjectConfigRepository configs;
  private final SpecSourceRepository specSources;
  private final VcsProvider vcsProvider;
  private final TransactionTemplate transactions;
  private final CancellationRegistry cancellation;
  private final Function<String, RunLogger> loggers;
  private final InstantSource clock;
  private final WorkDir workDir;
  private final StepTimings timings;
  private final RunEvents runEvents;

  @Autowired
  public PipelineRunner(
      List<PipelineStep> steps,
      GenerationRunRepository runs,
      ProjectRepository projects,
      ProjectConfigRepository configs,
      SpecSourceRepository specSources,
      VcsProvider vcsProvider,
      PlatformTransactionManager transactionManager,
      CancellationRegistry cancellation,
      RunLoggerFactory loggers,
      WorkDir workDir,
      StepTimings timings,
      RunEvents runEvents) {
    this(
        steps,
        runs,
        projects,
        configs,
        specSources,
        vcsProvider,
        transactionManager,
        cancellation,
        loggers::create,
        InstantSource.system(),
        workDir,
        timings,
        runEvents);
  }

  public PipelineRunner(
      List<PipelineStep> steps,
      GenerationRunRepository runs,
      ProjectRepository projects,
      ProjectConfigRepository configs,
      SpecSourceRepository specSources,
      VcsProvider vcsProvider,
      PlatformTransactionManager transactionManager,
      CancellationRegistry cancellation,
      Function<String, RunLogger> loggers,
      InstantSource clock,
      WorkDir workDir,
      StepTimings timings,
      RunEvents runEvents) {
    this.steps = indexSteps(steps);
    this.runs = runs;
    this.projects = projects;
    this.configs = configs;
    this.specSources = specSources;
    this.vcsProvider = vcsProvider;
    this.transactions = new TransactionTemplate(transactionManager);
    this.cancellation = cancellation;
    this.loggers = loggers;
    this.clock = clock;
    this.workDir = workDir;
    this.timings = timings;
    this.runEvents = runEvents;
  }

  /**
   * Runs a generation run from where it stopped. A finished run does nothing, so a redelivered
   * message is harmless. An {@link AppException} from a step fails the run. A {@link
   * TransientException} or a {@link CancelledException} propagates and leaves the run RUNNING.
   */
  public void run(String runId) {
    GenerationRun run = found(runs.findById(runId), "generation run " + runId);
    if (run.getStatus().isTerminal()) {
      return;
    }
    String projectId = run.getProjectId();
    String configId = run.getConfigId();
    Project project = found(projects.findById(projectId), "project " + projectId);
    ProjectConfig config = found(configs.findById(configId), "config " + configId);
    Optional<SpecSource> source = specSource(run);
    RunLogger log = loggers.apply(runId);
    // Resolved on first use inside a step, so a run whose steps never need VCS never asks.
    Supplier<VcsClient> vcs = once(() -> vcsProvider.forProject(project.getCreatedBy()));
    cancellation.begin(runId);
    try {
      Optional<GenerationRun> started =
          update(
              runId,
              r -> {
                if (r.getStartedAt() == null) {
                  r.setStartedAt(clock.instant());
                }
                r.setStatus(RunStatus.RUNNING);
              });
      if (started.isEmpty()) {
        return;
      }
      run = started.get();
      if (source.isEmpty()) {
        // Nothing to generate from, so no step runs. The run fails at FETCH_SPEC, its first step.
        LOG.warn(
            "generation run {}: spec source {} is missing or not in the run's project",
            runId,
            run.getSpecSourceId());
        recordFailure(runId, StepName.FETCH_SPEC, MISSING_SOURCE, log);
        log.done();
        return;
      }
      SpecSource spec = source.get();
      // The work dir's files are the saved ones only if it holds RUN_GENERATORS' saved generation.
      // A saved COMMIT_OUTPUT means a PR exists, so nothing is re-run then.
      Optional<String> savedGeneration =
          StepOutputs.read(
                  run.getStepOutputs(), StepName.RUN_GENERATORS, RunGeneratorsStep.Output.class)
              .map(RunGeneratorsStep.Output::generationId);
      boolean workDirLost =
          !StepOutputs.has(run.getStepOutputs(), StepName.COMMIT_OUTPUT)
              && !(savedGeneration.isPresent()
                  && savedGeneration.equals(workDir.generation(runId)));
      for (StepName name : StepName.values()) {
        boolean regenerate = workDirLost && FILE_STEPS.contains(name);
        if (!regenerate && StepOutputs.has(run.getStepOutputs(), name)) {
          LOG.debug("generation run {}: step {} already has a saved output, skipping", runId, name);
          timings.skipped(runId, name, clock.instant());
          continue;
        }
        cancellation.checkCancelled(runId);
        log.step(name);
        timings.started(runId, name, clock.instant());
        // current_step names the running step, so it is written before the step runs.
        Optional<GenerationRun> entered = update(runId, r -> r.setCurrentStep(name));
        if (entered.isEmpty()) {
          return;
        }
        run = entered.get();
        StepResult result;
        try {
          result =
              execute(
                  steps.get(name),
                  new RunContext(run, project, config, vcs, log, cancellation, spec));
        } catch (CancelledException e) {
          // The caller must see the cancellation, so a failed timing write is only attached to it.
          try {
            timings.finished(runId, name, StepRunStatus.CANCELLED, clock.instant());
          } catch (RuntimeException writeFailure) {
            e.addSuppressed(writeFailure);
          }
          throw e;
        }
        switch (result) {
          case StepResult.Continue c -> {
            Optional<GenerationRun> saved = update(runId, r -> saveOutput(r, name, c.output()));
            // Also written when the run was already terminal: FINALIZE sets SUCCESS in its step.
            timings.finished(runId, name, StepRunStatus.SUCCESS, clock.instant());
            if (saved.isEmpty()) {
              return;
            }
            run = saved.get();
          }
          case StepResult.Park p -> {
            return;
          }
          case StepResult.Fail f -> {
            recordFailure(runId, name, f, log);
            timings.finished(runId, name, StepRunStatus.FAILED, clock.instant());
            log.done();
            return;
          }
        }
      }
    } finally {
      // Stops this logger's periodic flush on every exit; done() already did it on a finish.
      log.close();
      cancellation.release(runId);
    }
  }

  /**
   * The spec source a run generates from: the one it names, or the project's default source for a
   * run that names none. Empty if the source is missing or belongs to another project.
   */
  private Optional<SpecSource> specSource(GenerationRun run) {
    String projectId = run.getProjectId();
    Optional<SpecSource> source =
        run.getSpecSourceId() == null
            ? specSources.findDefault(projectId)
            : specSources.findById(run.getSpecSourceId());
    return source.filter(found -> projectId.equals(found.getProjectId()));
  }

  /**
   * Applies {@code change} in its own transaction, on a row locked and read there. Writes nothing
   * and returns empty if the run has become terminal, so a finished run is never written again.
   */
  private Optional<GenerationRun> update(String runId, Consumer<GenerationRun> change) {
    return transactions.execute(tx -> {
      GenerationRun saved = found(runs.findByIdForUpdate(runId), "generation run " + runId);
      if (saved.getStatus().isTerminal()) {
        return Optional.empty();
      }
      change.accept(saved);
      return Optional.of(saved);
    });
  }

  private void saveOutput(GenerationRun run, StepName step, @Nullable Object output) {
    run.setCurrentStep(step);
    String outputs = StepOutputs.with(run.getStepOutputs(), step, output);
    if (step == StepName.RUN_GENERATORS) {
      // A new generation makes the saved outputs of the later file steps stale.
      outputs = StepOutputs.without(outputs, StepName.SYNTAX_CHECK, StepName.PACKAGE_ARTIFACT);
    }
    if (step == StepName.COMMIT_OUTPUT) {
      // Nothing is regenerated once COMMIT_OUTPUT has an output, so the template contents go.
      outputs = StepOutputs.withoutTemplateOverrides(outputs);
    }
    run.setStepOutputs(outputs);
  }

  /**
   * Marks the run failed at {@code step} and logs the failure, unless the run is already terminal.
   */
  private void recordFailure(String runId, StepName step, StepResult.Fail failure, RunLogger log) {
    if (update(runId, r -> markFailed(r, step, failure)).isPresent()) {
      log.error(failure.message());
    }
  }

  private void markFailed(GenerationRun run, StepName step, StepResult.Fail failure) {
    run.setCurrentStep(step);
    run.setStatus(RunStatus.FAILED);
    run.setFailure(failure.code().name(), failure.message());
    // A failed run is never resumed, so its template contents are not kept on the row.
    run.setStepOutputs(StepOutputs.withoutTemplateOverrides(run.getStepOutputs()));
    run.setFinishedAt(clock.instant());
    runEvents.runFinished(run);
  }

  /** Runs one step. An {@link AppException} becomes a {@link StepResult.Fail}. */
  private static StepResult execute(PipelineStep step, RunContext ctx) {
    try {
      return step.execute(ctx);
    } catch (TransientException e) {
      throw e;
    } catch (AppException e) {
      return new StepResult.Fail(e.code(), e.getMessage());
    } catch (RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("step " + step.name() + " threw a checked exception", e);
    }
  }

  private static <T> T found(Optional<T> row, String what) {
    return row.orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, what + " not found"));
  }

  /** Calls {@code supplier} on first use and returns that value from then on. */
  private static <T> Supplier<T> once(Supplier<T> supplier) {
    AtomicReference<T> value = new AtomicReference<>();
    return () -> value.updateAndGet(v -> v != null ? v : supplier.get());
  }

  /** Indexes the steps by name. Fails unless there is exactly one step per {@link StepName}. */
  private static Map<StepName, PipelineStep> indexSteps(List<PipelineStep> steps) {
    Map<StepName, PipelineStep> byName = new EnumMap<>(StepName.class);
    List<StepName> duplicates = new ArrayList<>();
    for (PipelineStep step : steps) {
      if (byName.put(step.name(), step) != null) {
        duplicates.add(step.name());
      }
    }
    List<StepName> missing =
        Arrays.stream(StepName.values()).filter(n -> !byName.containsKey(n)).toList();
    if (!missing.isEmpty() || !duplicates.isEmpty()) {
      throw new IllegalStateException(
          "one step bean per StepName is needed; missing " + missing + ", duplicate " + duplicates);
    }
    return byName;
  }
}
