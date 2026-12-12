package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.io.Serializable;
import java.time.LocalDate;
import java.util.Objects;

/** The composite key of a daily stat row: the project and the UTC day. */
@Embeddable
public class RunDailyStatKey implements Serializable {

  @Column(name = "project_id", nullable = false, length = 26)
  private String projectId;

  @Column(name = "day", nullable = false)
  private LocalDate day;

  public RunDailyStatKey() {}

  public RunDailyStatKey(String projectId, LocalDate day) {
    this.projectId = projectId;
    this.day = day;
  }

  public String getProjectId() {
    return projectId;
  }

  public LocalDate getDay() {
    return day;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof RunDailyStatKey that)) {
      return false;
    }
    return Objects.equals(projectId, that.projectId) && Objects.equals(day, that.day);
  }

  @Override
  public int hashCode() {
    return Objects.hash(projectId, day);
  }
}
