package dev.emitkit.domain;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** Notification channels, keyed by ULID. Every lookup from a request is scoped to an org. */
public interface NotificationChannelRepository extends JpaRepository<NotificationChannel, String> {

  /** The org's channels, oldest first. */
  List<NotificationChannel> findByOrgIdOrderByCreatedAtAsc(String orgId);

  /** The channel with this id, only if it belongs to the org. */
  Optional<NotificationChannel> findByIdAndOrgId(String id, String orgId);
}
