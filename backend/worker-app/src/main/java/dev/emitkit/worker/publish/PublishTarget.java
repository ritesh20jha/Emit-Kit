package dev.emitkit.worker.publish;

import java.util.Map;

/**
 * What one publish job publishes.
 *
 * @param jobId the publish job
 * @param orgId the org that owns the project
 * @param repoFullName the repository the spec lives in
 * @param tag the release tag the package is read from
 * @param version the released version
 * @param packageDir the package directory inside the tag
 * @param credentialMetadata the credential's metadata JSON, as settings
 */
public record PublishTarget(
    String jobId,
    String orgId,
    String repoFullName,
    String tag,
    String version,
    String packageDir,
    Map<String, String> credentialMetadata) {}
