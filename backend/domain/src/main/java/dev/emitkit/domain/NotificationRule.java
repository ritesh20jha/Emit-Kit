package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;

/**
 * Routes one event to one channel, for one project or for every project of the org when {@code
 * projectId} is {@code null}. Maps to {@code notification_rules}.
 */
@Entity
@Table(name = "notification_rules")
public class NotificationRule extends BaseEntity {

  @Column(name = "org_id", nullable = false, length = 26)
  private String orgId;

  @Column(name = "project_id", length = 26)
  private String projectId;

  @Enumerated(EnumType.STRING)
  @Column(name = "event", nullable = false, length = 32)
  private NotificationEvent event;

  @Column(name = "channel_id", nullable = false, length = 26)
  private String channelId;

  protected NotificationRule() {}

  /**
   * Creates a rule.
   *
   * @param id the ULID to use, or {@code null} to generate one
   * @param projectId the project the rule covers, or {@code null} for all projects
   */
  public NotificationRule(
      String id, String orgId, String projectId, NotificationEvent event, String channelId) {
    super(id);
    this.orgId = orgId;
    this.projectId = projectId;
    this.event = event;
    this.channelId = channelId;
  }

  public String getOrgId() {
    return orgId;
  }

  public String getProjectId() {
    return projectId;
  }

  public NotificationEvent getEvent() {
    return event;
  }

  public String getChannelId() {
    return channelId;
  }
}
