package dev.emitkit.api.publishing;

import static dev.emitkit.common.flags.FeatureFlag.DIRECT_PUBLISH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import dev.emitkit.api.access.ProjectAccess;
import dev.emitkit.api.auth.EmitKitUser;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.storage.ArtifactStorage;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * The merge path with a run that has no spec source id. The database never holds such a run (V11
 * fills the column on insert and then makes it NOT NULL), so this is the in-memory case only.
 */
class PublishJobServiceTest {

  @Test
  void nullSpecSource_usesTheProjectsDefaultSource() {
    Project project =
        new Project(
            "project-1", "org-1", "acme/sdk", "openapi.yaml", "main", OutputMode.APPEND, "user-1");
    GenerationRun run =
        new GenerationRun("run-1", project.getId(), "config-1", RunTrigger.WEBHOOK, false, null);
    SpecSource defaultSource =
        new SpecSource(
            "source-default",
            project.getId(),
            "Default",
            SpecSource.DEFAULT_SLUG,
            SpecSourceKind.REPO_FILE,
            "openapi.yaml",
            null);
    ProjectPublishTarget target =
        new ProjectPublishTarget(
            "target-1",
            project.getId(),
            "source-default",
            PublishGenerator.TYPESCRIPT,
            "credential-1",
            PublishMode.ON_MERGE);

    FeatureFlags flags = mock(FeatureFlags.class);
    when(flags.isEnabled(DIRECT_PUBLISH, "org-1")).thenReturn(true);
    ProjectRepository projects = mock(ProjectRepository.class);
    when(projects.findById(project.getId())).thenReturn(Optional.of(project));
    GenerationRunRepository runs = mock(GenerationRunRepository.class);
    when(runs.findByIdForUpdate("run-1")).thenReturn(Optional.of(run));
    SpecSourceRepository sources = mock(SpecSourceRepository.class);
    when(sources.findDefault(project.getId())).thenReturn(Optional.of(defaultSource));
    ProjectPublishTargetRepository targets = mock(ProjectPublishTargetRepository.class);
    when(targets.findEnabledBySpecSourceIdForKeyShare("source-default"))
        .thenReturn(List.of(target));
    PublishJobRecordRepository jobs = mock(PublishJobRecordRepository.class);
    PublishJobPublisher publisher = mock(PublishJobPublisher.class);
    PublishJobService service =
        new PublishJobService(
            flags,
            projects,
            runs,
            sources,
            targets,
            jobs,
            publisher,
            mock(SdkVersionRepository.class),
            mock(ProjectAccess.class),
            mock(ArtifactStorage.class));

    service.enqueueOnMerge(run);

    ArgumentCaptor<PublishJobRecord> saved = ArgumentCaptor.forClass(PublishJobRecord.class);
    verify(jobs).saveAndFlush(saved.capture());
    assertThat(saved.getValue().getRunId()).isEqualTo("run-1");
    assertThat(saved.getValue().getTargetId()).isEqualTo("target-1");
    verify(publisher).publishAfterCommit(saved.getValue().getId());
  }

  @Test
  void flagOff_neverLocksTheRunOrQueues() {
    Project project =
        new Project(
            "project-1", "org-1", "acme/sdk", "openapi.yaml", "main", OutputMode.APPEND, "user-1");
    GenerationRun run =
        new GenerationRun("run-1", project.getId(), "config-1", RunTrigger.WEBHOOK, false, null);
    FeatureFlags flags = mock(FeatureFlags.class);
    when(flags.isEnabled(any(), anyString())).thenReturn(false);
    ProjectRepository projects = mock(ProjectRepository.class);
    when(projects.findById(project.getId())).thenReturn(Optional.of(project));
    GenerationRunRepository runs = mock(GenerationRunRepository.class);
    PublishJobRecordRepository jobs = mock(PublishJobRecordRepository.class);
    PublishJobPublisher publisher = mock(PublishJobPublisher.class);
    PublishJobService service =
        new PublishJobService(
            flags,
            projects,
            runs,
            mock(SpecSourceRepository.class),
            mock(ProjectPublishTargetRepository.class),
            jobs,
            publisher,
            mock(SdkVersionRepository.class),
            mock(ProjectAccess.class),
            mock(ArtifactStorage.class));

    service.enqueueOnMerge(run);

    verify(runs, never()).findByIdForUpdate(anyString());
    verify(jobs, never()).saveAndFlush(any());
    verify(publisher, never()).publishAfterCommit(anyString());
  }

  @Test
  void runDeletedBeforeTheLock_publishAnswersVersionNotFound() {
    SdkVersion version =
        new SdkVersion("version-1", "project-1", "3.1.0", "run-1", ChangeType.MINOR, "", null);
    SdkVersionRepository versions = mock(SdkVersionRepository.class);
    when(versions.findById("version-1")).thenReturn(Optional.of(version));
    GenerationRunRepository runs = mock(GenerationRunRepository.class);
    when(runs.findByIdForUpdate("run-1")).thenReturn(Optional.empty());
    PublishJobService service =
        new PublishJobService(
            mock(FeatureFlags.class),
            mock(ProjectRepository.class),
            runs,
            mock(SpecSourceRepository.class),
            mock(ProjectPublishTargetRepository.class),
            mock(PublishJobRecordRepository.class),
            mock(PublishJobPublisher.class),
            versions,
            mock(ProjectAccess.class),
            mock(ArtifactStorage.class));
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                new EmitKitUser("user-1", "signed-in"), null, List.of()));
    try {
      assertThatThrownBy(() -> service.publishVersion("version-1", null))
          .isInstanceOfSatisfying(
              AppException.class,
              e -> {
                assertThat(e.code()).isEqualTo(ErrorCode.NOT_FOUND);
                assertThat(e.getMessage()).isEqualTo("version not found");
              });
    } finally {
      SecurityContextHolder.clearContext();
    }
  }
}
