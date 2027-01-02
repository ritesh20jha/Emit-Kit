package dev.emitkit.worker.steps;

import static dev.emitkit.domain.StepName.FETCH_SPEC;

import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.StepName;
import dev.emitkit.gen.core.TemplateOverrides;
import dev.emitkit.vcs.FileContent;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.error.VcsAuthException;
import dev.emitkit.vcs.error.VcsNotFoundException;
import dev.emitkit.worker.pipeline.PipelineStep;
import dev.emitkit.worker.pipeline.RunContext;
import dev.emitkit.worker.pipeline.StepResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reads the run's spec source at the head of the project's default branch and records that commit
 * on the run (spec v1 §5.1, step 1). When TEMPLATE_OVERRIDES is on for the organization, it also
 * reads the template overrides at that commit. A revoked token fails the run and is not retried. A
 * URL source is not read yet, so a run of one fails before any VCS call.
 */
@Component
@ConditionalOnProperty(prefix = "emitkit.worker.pipeline", name = "enabled", havingValue = "true")
public class FetchSpecStep implements PipelineStep {

  /** The largest spec accepted, in UTF-8 bytes. The API applies the same limit on save. */
  static final int MAX_SPEC_BYTES = 2 * 1024 * 1024;

  /** The most template override files read for one run. */
  static final int MAX_TEMPLATE_FILES = 200;

  /** The largest total of template override contents for one run, in UTF-8 bytes. */
  static final int MAX_TEMPLATE_BYTES = 1024 * 1024;

  static final String REVOKED =
      "The project creator's GitHub access no longer works. An admin must re-link the project.";

  private static final Pattern REPO_NAME = Pattern.compile("^[\\w.-]+/[\\w.-]+$");

  private final GenerationRunRepository runs;
  private final TransactionTemplate transactions;
  private final FeatureFlags flags;

  @Autowired
  public FetchSpecStep(
      GenerationRunRepository runs,
      PlatformTransactionManager transactionManager,
      FeatureFlags flags) {
    this.runs = runs;
    this.transactions = new TransactionTemplate(transactionManager);
    this.flags = flags;
  }

  @Override
  public StepName name() {
    return FETCH_SPEC;
  }

  @Override
  public StepResult execute(RunContext ctx) {
    SpecSource source = ctx.source();
    if (source.getKind() == SpecSourceKind.URL) {
      // SRC-07 replaces this branch. Checked first, so no repository name or VCS call is needed.
      return new StepResult.Fail(
          ErrorCode.NOT_IMPLEMENTED, "URL spec sources are fetched once SRC-07 lands");
    }
    Project project = ctx.project();
    String repo = project.getRepoFullName();
    String branch = project.getDefaultBranch();
    String path = source.getSpecPath();
    if (!REPO_NAME.matcher(repo).matches()) {
      return new StepResult.Fail(ErrorCode.SPEC_NOT_FOUND, "invalid repository name: " + repo);
    }
    try {
      return fetch(ctx, repo, branch, path);
    } catch (VcsAuthException e) {
      return new StepResult.Fail(ErrorCode.VCS_AUTH, REVOKED);
    }
  }

  private StepResult fetch(RunContext ctx, String repo, String branch, String path) {
    VcsClient vcs = ctx.vcs();
    String commitSha;
    try {
      commitSha = vcs.branchHead(repo, branch);
    } catch (VcsNotFoundException e) {
      // GitHub answers 404 to a token that can no longer see a private repo, so this is not
      // necessarily a missing repo. The creator's access is the likely cause.
      return new StepResult.Fail(
          ErrorCode.SPEC_NOT_FOUND,
          "repository "
              + repo
              + " or branch "
              + branch
              + " was not found, or the project creator can no longer access it. "
              + "An admin must re-link the project.");
    }
    if (!recordCommit(ctx.run().getId(), commitSha)) {
      return new StepResult.Park();
    }
    FileContent file;
    try {
      file = vcs.getFile(repo, path, commitSha);
    } catch (VcsNotFoundException e) {
      return new StepResult.Fail(
          ErrorCode.SPEC_NOT_FOUND, "spec not found: " + path + " on " + branch);
    }
    if (file.content().getBytes(StandardCharsets.UTF_8).length > MAX_SPEC_BYTES) {
      return new StepResult.Fail(ErrorCode.SPEC_TOO_LARGE, "spec is larger than 2 MB");
    }
    Map<String, String> templateOverrides;
    try {
      templateOverrides =
          flags.isEnabled(FeatureFlag.TEMPLATE_OVERRIDES, ctx.project().getOrgId())
              ? fetchTemplates(ctx, repo, commitSha)
              : Map.of();
    } catch (TemplateFailure e) {
      return new StepResult.Fail(e.code, e.getMessage());
    }
    return new StepResult.Continue(new FetchOutput(commitSha, file.content(), templateOverrides));
  }

  /**
   * Lists the template override files at {@code commitSha} and reads them. Files that are not
   * override paths are skipped with a warning. A file whose content has U+0000 is skipped too,
   * because Postgres jsonb cannot store that character; its bytes still count toward the total.
   */
  private Map<String, String> fetchTemplates(RunContext ctx, String repo, String commitSha)
      throws TemplateFailure {
    VcsClient vcs = ctx.vcs();
    List<String> paths = new ArrayList<>();
    for (String path : vcs.listBlobShas(repo, commitSha, TemplateOverrides.ROOT).keySet()) {
      if (TemplateOverrides.isOverridePath(path)) {
        paths.add(path);
      } else {
        ctx.log().warn("skipped " + path + ": not a template override file");
      }
    }
    if (paths.size() > MAX_TEMPLATE_FILES) {
      throw new TemplateFailure(
          ErrorCode.TEMPLATE_LIMIT,
          "more than " + MAX_TEMPLATE_FILES + " template files under .emitkit/templates");
    }
    Map<String, String> templates = new TreeMap<>();
    long bytes = 0;
    for (String path : paths.stream().sorted().toList()) {
      ctx.checkCancelled();
      FileContent file;
      try {
        file = vcs.getFile(repo, path, commitSha);
      } catch (VcsNotFoundException e) {
        throw new TemplateFailure(ErrorCode.SPEC_NOT_FOUND, "template vanished: " + path);
      }
      bytes += file.content().getBytes(StandardCharsets.UTF_8).length;
      if (bytes > MAX_TEMPLATE_BYTES) {
        throw new TemplateFailure(ErrorCode.TEMPLATE_LIMIT, "template files exceed 1 MB");
      }
      if (file.content().indexOf('\0') >= 0) {
        ctx.log().warn("skipped " + path + ": it contains U+0000, which the database cannot store");
      } else {
        templates.put(path, file.content());
      }
    }
    return templates;
  }

  /** A template limit breach or a vanished template, reported to the run as a failure. */
  private static final class TemplateFailure extends Exception {

    private final ErrorCode code;

    TemplateFailure(ErrorCode code, String message) {
      super(message);
      this.code = code;
    }
  }

  /**
   * Saves the commit on the run in its own transaction. Returns false, and writes nothing, if the
   * run has become terminal.
   */
  private boolean recordCommit(String runId, String commitSha) {
    Boolean saved =
        transactions.execute(tx ->
            runs.findByIdForUpdate(runId)
                .filter(run -> !run.getStatus().isTerminal())
                .map(run -> {
                  run.setCommitSha(commitSha);
                  return true;
                })
                .orElse(false));
    return Boolean.TRUE.equals(saved);
  }
}
