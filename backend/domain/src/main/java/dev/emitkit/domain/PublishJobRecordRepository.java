package dev.emitkit.domain;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Publish jobs, keyed by ULID. */
public interface PublishJobRecordRepository extends JpaRepository<PublishJobRecord, String> {

  List<PublishJobRecord> findByRunId(String runId);

  /** The jobs of several runs, in any state. One query serves a whole version list. */
  List<PublishJobRecord> findByRunIdIn(Collection<String> runIds);

  /**
   * Loads the job with a row lock held until the transaction ends, so two writers cannot both
   * record an outcome for it.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select j from PublishJobRecord j where j.id = :id")
  Optional<PublishJobRecord> findByIdForUpdate(@Param("id") String id);

  /** Whether any job, in any state, was ever queued for this target. */
  boolean existsByTargetId(String targetId);

  /** Whether a job of this run and target is in one of the given states. */
  boolean existsByRunIdAndTargetIdAndStatusIn(
      String runId, String targetId, Collection<PublishJobStatus> statuses);

  /**
   * The job of this run and target in one of the given states. The partial unique index allows at
   * most one active job per pair, so this finds at most one row for the active states.
   */
  Optional<PublishJobRecord> findByRunIdAndTargetIdAndStatusIn(
      String runId, String targetId, Collection<PublishJobStatus> statuses);
}
