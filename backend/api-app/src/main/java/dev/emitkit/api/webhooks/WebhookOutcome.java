package dev.emitkit.api.webhooks;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * How a delivery was answered, as the response body: a {@code status}, a {@code reason} when the
 * delivery was ignored, and the runs it queued.
 *
 * @param status {@code pong}, {@code duplicate}, {@code ignored}, {@code queued} or {@code tagged}
 * @param reason why the delivery was ignored; null otherwise
 * @param runId the first of the runs the delivery queued; null otherwise
 * @param runIds the runs the delivery queued, one per spec source, oldest source first; null
 *     otherwise
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WebhookOutcome(
    String status, @Nullable String reason, @Nullable String runId, @Nullable List<String> runIds) {

  /** The answer to a ping, which proves the webhook reaches the API. */
  public static WebhookOutcome pong() {
    return new WebhookOutcome("pong", null, null, null);
  }

  /** The answer to a redelivery of a delivery that was already handled. */
  public static WebhookOutcome duplicate() {
    return new WebhookOutcome("duplicate", null, null, null);
  }

  /** The answer to a delivery that does not lead to any work. */
  public static WebhookOutcome ignored(String reason) {
    return new WebhookOutcome("ignored", reason, null, null);
  }

  /** The answer to a delivery that queued the single run {@code runId}. */
  public static WebhookOutcome queued(String runId) {
    return queued(List.of(runId));
  }

  /** The answer to a delivery that queued the runs {@code runIds}, one per spec source. */
  public static WebhookOutcome queued(List<String> runIds) {
    return new WebhookOutcome("queued", null, runIds.getFirst(), runIds);
  }

  /** The answer to a merged run whose version tags were created. */
  public static WebhookOutcome tagged() {
    return new WebhookOutcome("tagged", null, null, null);
  }
}
