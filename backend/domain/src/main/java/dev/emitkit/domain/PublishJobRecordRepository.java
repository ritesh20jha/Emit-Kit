package dev.emitkit.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** Publish jobs, keyed by ULID. */
public interface PublishJobRecordRepository extends JpaRepository<PublishJobRecord, String> {

  List<PublishJobRecord> findByRunId(String runId);
}
