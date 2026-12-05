package dev.emitkit.worker.sandbox;

/** Reports the sandbox concurrency limit, for the worker heartbeat. */
public interface SandboxSlots {

  /** The current permits: held, the limit, and checks waiting for one. */
  SandboxSlotSnapshot snapshot();
}
