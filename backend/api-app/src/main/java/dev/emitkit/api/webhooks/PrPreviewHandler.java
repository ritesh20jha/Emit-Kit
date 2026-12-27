package dev.emitkit.api.webhooks;

import static dev.emitkit.common.flags.FeatureFlag.PR_PREVIEWS;

import dev.emitkit.api.runs.RunService;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.PrPreviews;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.vcs.PullRequestFile;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.VcsProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * Queues a dry-run preview for each repository spec file that a pull request opened, synchronized
 * or reopened changes, and supersedes the older previews of that pull request and source. A
 * delivery is ignored, without any VCS call, when previews are off for the project, when the pull
 * request comes from a fork or a deleted repository, or when its payload is malformed. Preview
 * handling makes no VCS write: the worker reports on the pull request later.
 */
@Component
class PrPreviewHandler {

  private static final Pattern HEAD_SHA = Pattern.compile("[0-9a-fA-F]{40}");

  private final FeatureFlags flags;
  private final RunService runs;
  private final SpecSourceRepository specSources;
  private final VcsProvider vcsProvider;

  PrPreviewHandler(
      FeatureFlags flags,
      RunService runs,
      SpecSourceRepository specSources,
      VcsProvider vcsProvider) {
    this.flags = flags;
    this.runs = runs;
    this.specSources = specSources;
    this.vcsProvider = vcsProvider;
  }

  WebhookOutcome handle(Project project, WebhookEvent event) {
    if (!flags.isEnabled(PR_PREVIEWS, project.getOrgId())
        || project.getPrPreviews() != PrPreviews.ON) {
      return WebhookOutcome.ignored("pr-previews-off");
    }
    JsonNode payload = event.payload();
    String repo = payload.path("repository").path("full_name").asStringOpt().orElse(null);
    if (!project.getRepoFullName().equals(repo)) {
      return WebhookOutcome.ignored("repo");
    }
    JsonNode pull = payload.path("pull_request");
    String headRepo = pull.path("head").path("repo").path("full_name").asStringOpt().orElse(null);
    String baseRepo = pull.path("base").path("repo").path("full_name").asStringOpt().orElse(null);
    if (headRepo == null || !headRepo.equals(baseRepo)) {
      return WebhookOutcome.ignored("fork");
    }
    String headSha = pull.path("head").path("sha").asStringOpt().orElse("");
    JsonNode number = pull.path("number");
    if (!HEAD_SHA.matcher(headSha).matches()
        || !number.isIntegralNumber()
        || !number.canConvertToInt()
        || number.asInt() <= 0) {
      return WebhookOutcome.ignored("payload");
    }
    int prNumber = number.asInt();
    VcsClient vcs = vcsProvider.forProject(project.getCreatedBy());
    Set<String> changed = changedPaths(vcs.listPullRequestFiles(repo, prNumber));
    List<SpecSource> matching = matchingSources(project, changed);
    if (matching.isEmpty()) {
      return WebhookOutcome.ignored("no-spec-changed");
    }
    // Each source is its own transaction. If a later one fails and GitHub redelivers, an earlier
    // source gets a second run, which supersedes the first. So that source does not end up with
    // two queued runs.
    List<String> runIds = new ArrayList<>();
    for (SpecSource source : matching) {
      GenerationRun run = runs.createPreview(source, headSha, prNumber);
      runIds.add(run.getId());
    }
    return WebhookOutcome.queued(runIds);
  }

  /** The paths the pull request changes and does not remove: a removed spec cannot be fetched. */
  private static Set<String> changedPaths(List<PullRequestFile> files) {
    return files.stream()
        .filter(file -> !"removed".equals(file.status()))
        .map(PullRequestFile::path)
        .collect(Collectors.toSet());
  }

  /** The project's repository sources whose file the pull request changes, oldest source first. */
  private List<SpecSource> matchingSources(Project project, Set<String> changed) {
    return specSources.findByProjectIdOrderByCreatedAtAscIdAsc(project.getId()).stream()
        .filter(source -> source.getKind() == SpecSourceKind.REPO_FILE)
        .filter(source -> changed.contains(stripLeadingSlash(source.getSpecPath())))
        .toList();
  }

  /** A spec path as GitHub names a file: relative to the repository root, with no leading slash. */
  private static String stripLeadingSlash(String specPath) {
    return specPath.startsWith("/") ? specPath.substring(1) : specPath;
  }
}
