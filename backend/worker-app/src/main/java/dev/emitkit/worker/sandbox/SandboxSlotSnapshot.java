package dev.emitkit.worker.sandbox;

/**
 * How the sandbox permits stand at one moment: {@code used} of {@code total} are held, and {@code
 * waiting} checks are queued for one.
 */
public record SandboxSlotSnapshot(int used, int total, int waiting) {}
