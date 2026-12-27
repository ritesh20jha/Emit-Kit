package dev.emitkit.worker.notify;

import org.jspecify.annotations.Nullable;

/**
 * What a sender puts in front of the recipient: the title, the body and the link, with the org and
 * project the event belongs to. The link is {@code null} when there is nothing to open.
 */
public record NotificationMessage(
    String title, String body, @Nullable String link, String orgId, @Nullable String projectId) {}
