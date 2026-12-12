package dev.emitkit.domain;

import java.io.Serializable;
import java.util.Objects;

/** Composite key of {@link NotificationMute}: the user and the project. */
public class NotificationMuteId implements Serializable {

  private String userId;
  private String projectId;

  protected NotificationMuteId() {}

  public NotificationMuteId(String userId, String projectId) {
    this.userId = userId;
    this.projectId = projectId;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof NotificationMuteId other)) {
      return false;
    }
    return Objects.equals(userId, other.userId) && Objects.equals(projectId, other.projectId);
  }

  @Override
  public int hashCode() {
    return Objects.hash(userId, projectId);
  }
}
