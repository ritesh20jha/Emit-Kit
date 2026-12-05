package dev.emitkit.domain;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;

/**
 * The timing of one step of a generation run. Maps to {@code generation_run_steps}. Rows are
 * written by {@link GenerationRunStepRepository} with native upserts, so this entity is read-only
 * in practice.
 */
@Entity
@Table(name = "generation_run_steps")
public class GenerationRunStep {

  @EmbeddedId private GenerationRunStepKey key;

  @Enumerated(EnumType.STRING)
  @Column(name = "status", nullable = false, length = 16)
  private StepRunStatus status;

  @Column(name = "started_at", nullable = false)
  private Instant startedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  protected GenerationRunStep() {}

  public GenerationRunStepKey getKey() {
    return key;
  }

  public StepRunStatus getStatus() {
    return status;
  }

  public Instant getStartedAt() {
    return startedAt;
  }

  public Instant getFinishedAt() {
    return finishedAt;
  }
}
