package dev.emitkit.worker.sandbox;

/**
 * Outputs of one publish run. {@code output} is redacted and capped. {@code exitCode} is -1 when
 * the container was killed at its timeout.
 */
public record PublishSandboxResult(int exitCode, String output, boolean timedOut) {}
