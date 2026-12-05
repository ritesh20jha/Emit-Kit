package dev.emitkit.api.audit;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import org.springframework.stereotype.Component;

/**
 * Resolves the organization of a project or a run, for {@link Audited#org()} expressions such as
 * {@code @auditScopes.orgOfRun(#runId)}. A project that is soft-deleted is missing here, as it is
 * for every lookup by id.
 */
@Component("auditScopes")
public class AuditScopes {

  private final ProjectRepository projects;
  private final GenerationRunRepository runs;

  AuditScopes(ProjectRepository projects, GenerationRunRepository runs) {
    this.projects = projects;
    this.runs = runs;
  }

  /**
   * The organization id of a project.
   *
   * @throws AppException NOT_FOUND when the project is missing
   */
  public String orgOfProject(String projectId) {
    return projects
        .findById(projectId)
        .map(Project::getOrgId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "project not found"));
  }

  /**
   * The organization id of a run's project.
   *
   * @throws AppException NOT_FOUND when the run is missing, or when its project is
   */
  public String orgOfRun(String runId) {
    GenerationRun run =
        runs.findById(runId)
            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "run not found"));
    return orgOfProject(run.getProjectId());
  }
}
