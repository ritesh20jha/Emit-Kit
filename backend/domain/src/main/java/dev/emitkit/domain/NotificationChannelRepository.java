package dev.emitkit.domain;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Notification channels, keyed by ULID. Every lookup from a request is scoped to an org. */
public interface NotificationChannelRepository extends JpaRepository<NotificationChannel, String> {

  /** The org's channels, oldest first. */
  List<NotificationChannel> findByOrgIdOrderByCreatedAtAsc(String orgId);

  /** The channel with this id, only if it belongs to the org. */
  Optional<NotificationChannel> findByIdAndOrgId(String id, String orgId);

  /**
   * Loads a channel and locks its row until the transaction ends. Call only inside a transaction,
   * and only to change the channel's delivery error: a copy loaded before a send must not be saved,
   * because saving writes every column.
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select c from NotificationChannel c where c.id = :id")
  Optional<NotificationChannel> findByIdForUpdate(@Param("id") String id);
}
