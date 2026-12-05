package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import java.io.Serializable;
import java.util.Objects;

/** The composite key of a step row: the run and the step within it. */
@Embeddable
public class GenerationRunStepKey implements Serializable {

  @Column(name = "run_id", nullable = false, length = 26)
  private String runId;

  @Enumerated(EnumType.STRING)
  @Column(name = "step", nullable = false, length = 32)
  private StepName step;

  public GenerationRunStepKey() {}

  public GenerationRunStepKey(String runId, StepName step) {
    this.runId = runId;
    this.step = step;
  }

  public String getRunId() {
    return runId;
  }

  public StepName getStep() {
    return step;
  }

  @Override
  public boolean equals(Object o) {
    if (this == o) {
      return true;
    }
    if (!(o instanceof GenerationRunStepKey that)) {
      return false;
    }
    return Objects.equals(runId, that.runId) && step == that.step;
  }

  @Override
  public int hashCode() {
    return Objects.hash(runId, step);
  }
}
