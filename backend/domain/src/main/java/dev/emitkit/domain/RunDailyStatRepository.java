package dev.emitkit.domain;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** Daily rollup rows, keyed by project and UTC day. */
public interface RunDailyStatRepository extends JpaRepository<RunDailyStat, RunDailyStatKey> {

  /** The rows of the given projects whose day falls in {@code [from, to]}, both inclusive. */
  List<RunDailyStat> findByKeyProjectIdInAndKeyDayBetween(
      Collection<String> projectIds, LocalDate from, LocalDate to);

  /** The rows of every project of the org whose day falls in {@code [from, to]}, both inclusive. */
  List<RunDailyStat> findByOrgIdAndKeyDayBetween(String orgId, LocalDate from, LocalDate to);
}
