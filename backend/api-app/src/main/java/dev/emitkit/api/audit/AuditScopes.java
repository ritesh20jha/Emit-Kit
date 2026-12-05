package dev.emitkit.api.audit;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Resolves the organization of a project or a run, for {@link Audited#org()} expressions such as
 * {@code @auditScopes.orgOfRun(#runId)}.
 *
 * <p>Deleted projects still resolve: audit rows outlive their targets, and a soft-deleted project
 * is the target of its own {@code project.delete} row. So the lookups read the tables directly
 * rather than through the entities, whose {@code deleted_at} restriction would hide those rows.
 *
 * <p>The lookups flush first, inside a transaction, so a project or run saved earlier in the same
 * transaction is found too. Ids are set in Java, so {@code persist()} defers the INSERT until a
 * flush, and JDBC cannot see it before then.
 */
@Component("auditScopes")
public class AuditScopes {

  private final JdbcClient jdbc;
  private final EntityManager em;

  AuditScopes(JdbcClient jdbc, EntityManager em) {
    this.jdbc = jdbc;
    this.em = em;
  }

  /**
   * The organization id of a project, deleted or not.
   *
   * @throws AppException NOT_FOUND when no project has this id
   */
  public String orgOfProject(String projectId) {
    flushPendingWrites();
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
    flushPendingWrites();
    return jdbc.sql(
            "select p.org_id from generation_runs r join projects p on p.id = r.project_id"
                + " where r.id = :id")
        .param("id", runId)
        .query(String.class)
        .optional()
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "run not found"));
  }

  /** Writes this transaction's queued inserts, so the SQL above sees them. A no-op outside one. */
  private void flushPendingWrites() {
    if (TransactionSynchronizationManager.isActualTransactionActive()) {
      em.flush();
    }
  }
}
