package dev.emitkit.common.messaging;

/**
 * Work item published to {@link Queues#PUBLISH_EXCHANGE}. It carries no secret and no org id: the
 * worker loads the job row, then the target and its credential, to publish.
 *
 * @param jobId the publish job row to run
 * @param attempt the delivery attempt, starting at 1; not stored on the row
 */
public record PublishJob(String jobId, int attempt) {}
