package dev.emitkit.domain;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Run schedules, keyed by ULID. */
public interface RunScheduleRepository extends JpaRepository<RunSchedule, String> {

  /** The schedule of one spec source, if it has one. */
  Optional<RunSchedule> findBySpecSourceId(String specSourceId);

  /** Removes the schedule of one spec source, if it has one. */
  void deleteBySpecSourceId(String specSourceId);
}
