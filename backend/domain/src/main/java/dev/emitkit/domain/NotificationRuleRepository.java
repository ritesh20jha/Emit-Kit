package dev.emitkit.domain;

import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Notification rules, keyed by ULID. Every lookup from a request is scoped to an org. */
public interface NotificationRuleRepository extends JpaRepository<NotificationRule, String> {

  /** The org's rules. */
  List<NotificationRule> findByOrgId(String orgId);

  /** Removes the org's rules. Must run inside a transaction. */
  void deleteByOrgId(String orgId);

  /**
   * The distinct ids of the enabled channels that a rule of the org routes {@code event} to. A rule
   * matches when it covers all projects (its project is null) or the given project. A null {@code
   * projectId} matches only the all-projects rules. The channel must belong to the same org.
   */
  @Query(
      """
      select distinct r.channelId from NotificationRule r, NotificationChannel c
      where c.id = r.channelId and c.orgId = :orgId and c.enabled = true
        and r.orgId = :orgId and r.event = :event
        and (r.projectId is null or r.projectId = :projectId)
      """)
  List<String> findEnabledChannelIds(
      @Param("orgId") String orgId,
      @Param("event") NotificationEvent event,
      @Param("projectId") @Nullable String projectId);
}
