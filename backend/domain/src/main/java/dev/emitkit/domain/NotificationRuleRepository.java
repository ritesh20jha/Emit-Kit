package dev.emitkit.domain;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** Notification rules, keyed by ULID. Every lookup from a request is scoped to an org. */
public interface NotificationRuleRepository extends JpaRepository<NotificationRule, String> {

  /** The org's rules. */
  List<NotificationRule> findByOrgId(String orgId);

  /** Removes the org's rules. Must run inside a transaction. */
  void deleteByOrgId(String orgId);
}
