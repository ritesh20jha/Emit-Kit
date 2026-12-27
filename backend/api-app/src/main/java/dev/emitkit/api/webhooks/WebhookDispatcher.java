package dev.emitkit.api.webhooks;

import dev.emitkit.domain.Project;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Acts on a verified push or pull_request delivery for one project: a push is handed to the {@link
 * PushHandler}. A pull_request opened, synchronized or reopened is handed to the {@link
 * PrPreviewHandler}; any other pull_request action to the {@link MergeTagHandler}. Any other event
 * is ignored.
 */
@Component
public class WebhookDispatcher {

  private final PushHandler push;
  private final PrPreviewHandler previews;
  private final MergeTagHandler mergeTag;

  WebhookDispatcher(PushHandler push, PrPreviewHandler previews, MergeTagHandler mergeTag) {
    this.push = push;
    this.previews = previews;
    this.mergeTag = mergeTag;
  }

  /** Handles {@code event} for {@code project}. */
  public WebhookOutcome handle(Project project, WebhookEvent event) {
    return switch (event.type()) {
      case "push" -> push.handle(project, event);
      case "pull_request" -> pullRequest(project, event);
      default -> WebhookOutcome.ignored("event");
    };
  }

  private WebhookOutcome pullRequest(Project project, WebhookEvent event) {
    JsonNode payload = event.payload();
    String action = payload.path("action").asStringOpt().orElse("");
    return switch (action) {
      case "opened", "synchronize", "reopened" -> previews.handle(project, event);
      default -> mergeTag.handle(project, event);
    };
  }
}
