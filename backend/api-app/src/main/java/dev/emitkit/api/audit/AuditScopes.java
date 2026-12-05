package dev.emitkit.api.audit;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Resolves the organization of a project or a run, for {@link Audited#org()} expressions such as
 * {@code @auditScopes.orgOfRun(#runId)}.
 *
 * <p>Deleted projects still resolve: audit rows outlive their targets, and a soft-deleted project
 * is the target of its own {@code project.delete} row. So the lookups read the tables directly
 * rather than through the entities, whose {@code deleted_at} restriction would hide those rows.
 */
@Component("auditScopes")
public class AuditScopes {

  private final JdbcClient jdbc;

  AuditScopes(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The organization id of a project, deleted or not.
   *
   * @throws AppException NOT_FOUND when no project has this id
   */
  public String orgOfProject(String projectId) {
    return jdbc.sql("select org_id from projects where id = :id")
        .param("id", projectId)
        .query(String.class)
        .optional()
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "project not found"));
  }

  /**
   * The organization id of a run's project, deleted or not. A run's project always exists, since
   * the run references it, so the join finds nothing only when the run is missing.
   *
   * @throws AppException NOT_FOUND when no run has this id
   */
  public String orgOfRun(String runId) {
    return jdbc.sql(
            "select p.org_id from generation_runs r join projects p on p.id = r.project_id"
                + " where r.id = :id")
        .param("id", runId)
        .query(String.class)
        .optional()
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "run not found"));
  }
}
