package dev.emitkit.worker.pipeline;

import static dev.emitkit.domain.StepName.BREAKING_GATE;
import static dev.emitkit.domain.StepName.FETCH_SPEC;
import static dev.emitkit.domain.StepName.RUN_GENERATORS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.domain.DomainEventPublisher;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectConfig;
import dev.emitkit.domain.ProjectConfigRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunEvents;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.StepName;
import dev.emitkit.domain.StepRunStatus;
import dev.emitkit.domain.VersionStrategy;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.worker.steps.WorkDir;
import dev.emitkit.worker.support.DefaultSpecSource;
import java.nio.file.Path;
import java.time.Instant;
import java.time.InstantSource;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;

/** The step rows PipelineRunner writes to {@code generation_run_steps} as a run moves through. */
class ANL01StepTimingTest {

  private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");
  private static final String RUN_ID = "run-anl01";
  private static final String PROJECT_ID = "project-anl01";
  private static final String CONFIG_ID = "config-anl01";

  private final GenerationRunRepository runs = mock(GenerationRunRepository.class);
  private final ProjectRepository projects = mock(ProjectRepository.class);
  private final ProjectConfigRepository configs = mock(ProjectConfigRepository.class);
  private final SpecSourceRepository specSources = mock(SpecSourceRepository.class);
  private final StepTimings timings = mock(StepTimings.class);
  private final Map<StepName, PipelineStep> steps = new EnumMap<>(StepName.class);
  private GenerationRun run;

  @TempDir Path workRoot;

  @BeforeEach
  void setUp() throws Exception {
    run = new GenerationRun(RUN_ID, PROJECT_ID, CONFIG_ID, RunTrigger.MANUAL, false, T0);
    Project project =
        new Project(
            PROJECT_ID,
            "org-anl01",
            "acme/PetStore",
            "openapi.yaml",
            "main",
            OutputMode.APPEND,
            "user-anl01");
    ProjectConfig config =
        new ProjectConfig(CONFIG_ID, PROJECT_ID, 1, VersionStrategy.EMITKIT_MANAGED, "user-anl01");
    when(runs.findById(RUN_ID)).thenReturn(Optional.of(run));
    when(runs.findByIdForUpdate(RUN_ID)).thenReturn(Optional.of(run));
    when(projects.findById(PROJECT_ID)).thenReturn(Optional.of(project));
    when(projects.findByIdIncludingDeleted(PROJECT_ID)).thenReturn(Optional.of(project));
    when(configs.findById(CONFIG_ID)).thenReturn(Optional.of(config));
    when(specSources.findDefault(PROJECT_ID))
        .thenReturn(Optional.of(DefaultSpecSource.of(PROJECT_ID, "openapi.yaml")));
    for (StepName name : StepName.values()) {
      PipelineStep step = mock(PipelineStep.class);
      when(step.name()).thenReturn(name);
      when(step.execute(any())).thenReturn(new StepResult.Continue(name.name() + "-out"));
      steps.put(name, step);
    }
  }

  @Test
  void stepStartIsRecordedBeforeTheStepRuns() throws Exception {
    PipelineStep fetch = steps.get(FETCH_SPEC);
    InOrder order = inOrder(timings, fetch);
    runner().run(RUN_ID);
    order.verify(timings).started(RUN_ID, FETCH_SPEC, T0);
    order.verify(fetch).execute(any());
  }

  @Test
  void continueWritesSuccess() {
    runner().run(RUN_ID);
    verify(timings).finished(RUN_ID, FETCH_SPEC, StepRunStatus.SUCCESS, T0);
  }

  @Test
  void failWritesFailedAndStopsRows() throws Exception {
    script(BREAKING_GATE, new StepResult.Fail(ErrorCode.BREAKING_BLOCKED, "breaking change"));
    runner().run(RUN_ID);
    verify(timings).finished(RUN_ID, BREAKING_GATE, StepRunStatus.FAILED, T0);
    verify(timings, never()).started(eq(RUN_ID), eq(RUN_GENERATORS), any());
  }

  @Test
  void parkLeavesTheRowRunning() throws Exception {
    script(BREAKING_GATE, new StepResult.Park());
    runner().run(RUN_ID);
    verify(timings, never()).finished(eq(RUN_ID), eq(BREAKING_GATE), any(), any());
  }

  @Test
  void resumedStepWithSavedOutputWritesSkipped() {
    run.setStepOutputs(StepOutputs.with("{}", FETCH_SPEC, "saved"));
    runner().run(RUN_ID);
    verify(timings).skipped(RUN_ID, FETCH_SPEC, T0);
    verify(timings, never()).started(eq(RUN_ID), eq(FETCH_SPEC), any());
  }

  @Test
  void cancelledStepWritesCancelled() throws Exception {
    when(steps.get(RUN_GENERATORS).execute(any())).thenThrow(new CancelledException(RUN_ID));
    assertThatThrownBy(() -> runner().run(RUN_ID)).isInstanceOf(CancelledException.class);
    verify(timings).finished(RUN_ID, RUN_GENERATORS, StepRunStatus.CANCELLED, T0);
  }

  @Test
  void stepThatEndsTheRunStillWritesSuccess() throws Exception {
    // FINALIZE sets SUCCESS itself, so the run is terminal when the runner comes to save its
    // output.
    when(steps.get(FETCH_SPEC).execute(any()))
        .thenAnswer(invocation -> {
          run.setStatus(RunStatus.SUCCESS);
          return new StepResult.Continue("out");
        });
    runner().run(RUN_ID);
    verify(timings).finished(RUN_ID, FETCH_SPEC, StepRunStatus.SUCCESS, T0);
  }

  @Test
  void cancelledStep_timingWriteFails_stillThrowsCancelled() throws Exception {
    when(steps.get(RUN_GENERATORS).execute(any())).thenThrow(new CancelledException(RUN_ID));
    RuntimeException writeFailure = new RuntimeException("database unavailable");
    doThrow(writeFailure)
        .when(timings)
        .finished(RUN_ID, RUN_GENERATORS, StepRunStatus.CANCELLED, T0);

    Throwable thrown = catchThrowable(() -> runner().run(RUN_ID));

    assertThat(thrown).isInstanceOf(CancelledException.class);
    assertThat(thrown.getSuppressed()).containsExactly(writeFailure);
  }

  @Test
  void transientExceptionLeavesRowRunning() throws Exception {
    // The first step, so no earlier step has written a finished row to match the any() below.
    when(steps.get(FETCH_SPEC).execute(any()))
        .thenThrow(new TransientException(ErrorCode.STORAGE_ERROR, "try again later"));
    assertThatThrownBy(() -> runner().run(RUN_ID)).isInstanceOf(TransientException.class);
    verify(timings, never()).finished(eq(RUN_ID), any(), any(), any());
  }

  private void script(StepName name, StepResult result) throws Exception {
    when(steps.get(name).execute(any())).thenReturn(result);
  }

  private PipelineRunner runner() {
    InstantSource clock = InstantSource.fixed(T0);
    return new PipelineRunner(
        List.copyOf(steps.values()),
        runs,
        projects,
        configs,
        specSources,
        mock(VcsProvider.class),
        mock(PlatformTransactionManager.class),
        new CancellationRegistry(runs, clock),
        id -> RunLogger.NOOP,
        clock,
        new WorkDir(workRoot),
        timings,
        new RunEvents(mock(DomainEventPublisher.class), projects));
  }
}
