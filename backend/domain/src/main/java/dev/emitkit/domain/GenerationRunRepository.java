package dev.emitkit.domain;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.lang.Nullable;

/** Generation runs, keyed by ULID. */
public interface GenerationRunRepository extends JpaRepository<GenerationRun, String> {

  /** Loads a run and locks its row until the transaction ends. Call only inside a transaction. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r from GenerationRun r where r.id = :id")
  Optional<GenerationRun> findByIdForUpdate(@Param("id") String id);

  /**
   * The newest run that succeeded and was not a dry run. The next diff is taken against its spec
   * snapshot (spec v1 §5.1, step 4).
   */
  default Optional<GenerationRun> findLastSuccessfulNonDryRun(String projectId) {
    return findFirstByProjectIdAndStatusAndDryRunFalseOrderByCreatedAtDescIdDesc(
        projectId, RunStatus.SUCCESS);
  }

  /**
   * One page of a project's runs, newest first. Callers decode a client's token with {@link
   * RunCursor#decode} first, so a malformed token surfaces as an {@link IllegalArgumentException}
   * rather than a persistence exception.
   *
   * @param after the position just after the last run of the previous page, or {@code null} for the
   *     first page
   * @param limit the maximum number of runs to return
   * @return at most {@code limit} runs, empty when there are no more
   */
  default List<GenerationRun> findByProjectId(
      String projectId, @Nullable RunCursor after, int limit) {
    return findByProjectId(projectId, null, null, null, after, limit);
  }

  /**
   * One page of a project's runs, newest first, narrowed to a spec source, a status and a trigger
   * where given.
   *
   * @param specSourceId the only spec source to return runs of, or {@code null} for every source
   */
  default List<GenerationRun> findByProjectId(
      String projectId,
      @Nullable String specSourceId,
      @Nullable RunStatus status,
      @Nullable RunTrigger trigger,
      @Nullable RunCursor after,
      int limit) {
    Pageable page = PageRequest.of(0, limit);
    if (after == null) {
      return findFirstPageByProjectId(projectId, specSourceId, status, trigger, page);
    }
    return findPageAfter(
        projectId, specSourceId, status, trigger, after.createdAt(), after.id(), page);
  }

  /**
   * Loads a project's runs in the given statuses and locks their rows until the transaction ends.
   * Call only inside a transaction.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r from GenerationRun r where r.projectId = :projectId and r.status in :statuses")
  List<GenerationRun> findByProjectIdAndStatusInForUpdate(
      @Param("projectId") String projectId, @Param("statuses") Collection<RunStatus> statuses);

  /**
   * Takes a transaction-scoped advisory lock on {@code key}, waiting for another transaction that
   * holds it. The lock ends with the transaction. Call only inside a transaction. The function
   * returns void, so its result is cast to text for the mapping.
   */
  @Query(value = "SELECT CAST(pg_advisory_xact_lock(hashtext(:key)) AS text)", nativeQuery = true)
  String lockKey(@Param("key") String key);

  /**
   * The preview runs of one pull request and spec source that have not finished, oldest id first,
   * with their rows locked until the transaction ends. Call only inside a transaction, after {@link
   * #lockKey} has taken the lock for that pull request and source. The rows are locked so a cancel
   * reads their current status, not one loaded before the lock.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      "select r from GenerationRun r where r.projectId = :projectId"
          + " and r.trigger = dev.emitkit.domain.RunTrigger.PR_PREVIEW"
          + " and r.previewPrNumber = :prNumber and r.specSourceId = :specSourceId"
          + " and r.status in (dev.emitkit.domain.RunStatus.QUEUED,"
          + " dev.emitkit.domain.RunStatus.RUNNING,"
          + " dev.emitkit.domain.RunStatus.AWAITING_APPROVAL)"
          + " order by r.id")
  List<GenerationRun> findSupersedable(
      @Param("projectId") String projectId,
      @Param("prNumber") int prNumber,
      @Param("specSourceId") String specSourceId);

  Optional<GenerationRun> findFirstByProjectIdAndStatusAndDryRunFalseOrderByCreatedAtDescIdDesc(
      String projectId, RunStatus status);

  /** The newest successful non-dry run of one spec source. The per-source form of the above. */
  default Optional<GenerationRun> findLastSuccessfulNonDryRunBySpecSourceId(String specSourceId) {
    return findFirstBySpecSourceIdAndStatusAndDryRunFalseOrderByCreatedAtDescIdDesc(
        specSourceId, RunStatus.SUCCESS);
  }

  Optional<GenerationRun> findFirstBySpecSourceIdAndStatusAndDryRunFalseOrderByCreatedAtDescIdDesc(
      String specSourceId, RunStatus status);

  /** The newest run of one spec source, whatever its status: the source's last fetch. */
  Optional<GenerationRun> findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(String specSourceId);

  /** How many runs one spec source has, whatever their status. */
  long countBySpecSourceId(String specSourceId);

  /** Whether one spec source has a run in any of the given statuses. */
  boolean existsBySpecSourceIdAndStatusIn(String specSourceId, Collection<RunStatus> statuses);

  @Query(
      "select r from GenerationRun r where r.projectId = :projectId"
          + " and (:specSourceId is null or r.specSourceId = :specSourceId)"
          + " and (:status is null or r.status = :status)"
          + " and (:trigger is null or r.trigger = :trigger)"
          + " order by r.createdAt desc, r.id desc")
  List<GenerationRun> findFirstPageByProjectId(
      @Param("projectId") String projectId,
      @Param("specSourceId") @Nullable String specSourceId,
      @Param("status") @Nullable RunStatus status,
      @Param("trigger") @Nullable RunTrigger trigger,
      Pageable page);

  @Query(
      "select r from GenerationRun r where r.projectId = :projectId"
          + " and (:specSourceId is null or r.specSourceId = :specSourceId)"
          + " and (:status is null or r.status = :status)"
          + " and (:trigger is null or r.trigger = :trigger)"
          + " and (r.createdAt < :createdAt or (r.createdAt = :createdAt and r.id < :id))"
          + " order by r.createdAt desc, r.id desc")
  List<GenerationRun> findPageAfter(
      @Param("projectId") String projectId,
      @Param("specSourceId") @Nullable String specSourceId,
      @Param("status") @Nullable RunStatus status,
      @Param("trigger") @Nullable RunTrigger trigger,
      @Param("createdAt") Instant createdAt,
      @Param("id") String id,
      Pageable page);
}
