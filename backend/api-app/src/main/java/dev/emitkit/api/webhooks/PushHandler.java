package dev.emitkit.api.webhooks;

import dev.emitkit.api.runs.RunService;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * Queues one webhook run per repository spec file that a push to the project's default branch adds,
 * modifies or removes. The runs are created in one transaction, so a failure before its commit
 * leaves none of them behind for GitHub's redelivery to duplicate. Every other push is ignored.
 */
@Component
class PushHandler {

  private static final List<String> CHANGE_KEYS = List.of("added", "modified", "removed");

  private final RunService runs;
  private final SpecSourceRepository specSources;
  private final TransactionTemplate transaction;

  PushHandler(
      RunService runs, SpecSourceRepository specSources, PlatformTransactionManager transactions) {
    this.runs = runs;
    this.specSources = specSources;
    this.transaction = new TransactionTemplate(transactions);
  }

  WebhookOutcome handle(Project project, WebhookEvent event) {
    JsonNode payload = event.payload();
    // A push to the separate output repository is not the source: it must not queue a run.
    String pushed = payload.path("repository").path("full_name").asStringOpt().orElse(null);
    if (!project.getRepoFullName().equals(pushed)) {
      return WebhookOutcome.ignored("repo");
    }
    String defaultRef = "refs/heads/" + project.getDefaultBranch();
    if (!defaultRef.equals(payload.path("ref").asStringOpt().orElse(null))) {
      return WebhookOutcome.ignored("branch");
    }
    List<SpecSource> changed = changedSources(project, changedPaths(payload));
    if (changed.isEmpty()) {
      return WebhookOutcome.ignored("spec-not-changed");
    }
    List<String> runIds =
        transaction.execute(status ->
            changed.stream()
                .map(source -> runs.create(source, RunTrigger.WEBHOOK, false, null, null).getId())
                .toList());
    return WebhookOutcome.queued(runIds);
  }

  /** The project's repository sources whose file the push touched, oldest source first. */
  private List<SpecSource> changedSources(Project project, Set<String> changedPaths) {
    return specSources.findByProjectIdOrderByCreatedAtAscIdAsc(project.getId()).stream()
        .filter(source -> source.getKind() == SpecSourceKind.REPO_FILE)
        .filter(source -> changedPaths.contains(source.getSpecPath()))
        .toList();
  }

  /** Every path the push added, modified or removed, in any of its commits. */
  private static Set<String> changedPaths(JsonNode payload) {
    Set<String> paths = new HashSet<>();
    for (JsonNode commit : payload.path("commits")) {
      for (String key : CHANGE_KEYS) {
        for (JsonNode file : commit.path(key)) {
          file.asStringOpt().ifPresent(paths::add);
        }
      }
    }
    return paths;
  }
}
