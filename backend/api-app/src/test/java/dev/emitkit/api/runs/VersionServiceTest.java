package dev.emitkit.api.runs;

import static dev.emitkit.common.flags.FeatureFlag.DIRECT_PUBLISH;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import dev.emitkit.domain.ChangeType;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.OutputMode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobRecord;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.PublishMode;
import dev.emitkit.domain.PublishRegistry;
import dev.emitkit.domain.SdkVersion;
import dev.emitkit.domain.SdkVersionRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The version list with its repositories mocked, for cases a database cannot hold still. */
class VersionServiceTest {

  private final SdkVersionRepository versions = mock(SdkVersionRepository.class);
  private final ProjectRepository projects = mock(ProjectRepository.class);
  private final FeatureFlags flags = mock(FeatureFlags.class);
  private final PublishJobRecordRepository jobs = mock(PublishJobRecordRepository.class);
  private final ProjectPublishTargetRepository targets = mock(ProjectPublishTargetRepository.class);
  private final VersionService service =
      new VersionService(versions, projects, flags, jobs, targets);

  /**
   * A target deleted after its job was read leaves that job out, and the list still answers with
   * the other jobs of the version.
   */
  @Test
  void jobWhoseTargetIsGone_isSkipped_andTheListStillAnswers() {
    Project project =
        new Project(
            "project-1", "org-1", "acme/sdk", "openapi.yaml", "main", OutputMode.APPEND, "user-1");
    SdkVersion version =
        new SdkVersion(
            "version-1",
            "project-1",
            "1.0.0",
            "run-1",
            ChangeType.MINOR,
            "",
            Instant.parse("2026-11-10T09:00:00Z"));
    when(versions.findBySpecSourceIdOrderByCreatedAtDesc("source-1")).thenReturn(List.of(version));
    when(projects.findById("project-1")).thenReturn(Optional.of(project));
    when(flags.isEnabled(DIRECT_PUBLISH, "org-1")).thenReturn(true);
    PublishJobRecord gone = new PublishJobRecord("job-gone", "run-1", "target-gone");
    PublishJobRecord kept = new PublishJobRecord("job-kept", "run-1", "target-kept");
    when(jobs.findByRunIdIn(anyCollection())).thenReturn(List.of(gone, kept));
    ProjectPublishTarget keptTarget =
        new ProjectPublishTarget(
            "target-kept",
            "project-1",
            "source-1",
            PublishGenerator.PYTHON,
            "credential-1",
            PublishMode.ON_MERGE);
    when(targets.findAllById(anyIterable())).thenReturn(List.of(keptTarget));

    List<VersionResponse> listed = service.list("project-1", "source-1");

    assertThat(listed)
        .singleElement()
        .satisfies(v -> {
          assertThat(v.publishes())
              .singleElement()
              .satisfies(status -> {
                assertThat(status.jobId()).isEqualTo("job-kept");
                assertThat(status.registry()).isEqualTo(PublishRegistry.PYPI);
              });
        });
  }
}
