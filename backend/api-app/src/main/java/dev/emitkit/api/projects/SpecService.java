package dev.emitkit.api.projects;

import dev.emitkit.api.access.Permission;
import dev.emitkit.api.access.ProjectAccess;
import dev.emitkit.api.audit.AuditRecorder;
import dev.emitkit.api.runs.RunService;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.GenerationRun;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.RunTrigger;
import dev.emitkit.domain.SpecSnapshot;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.vcs.CommitRef;
import dev.emitkit.vcs.FileContent;
import dev.emitkit.vcs.GitBlob;
import dev.emitkit.vcs.VcsClient;
import dev.emitkit.vcs.VcsProvider;
import dev.emitkit.vcs.error.VcsConflictException;
import dev.emitkit.vcs.error.VcsNotFoundException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Reads and saves the API spec of a project, of its default source or of another named source. A
 * repository file is read and saved on the default branch; a URL source is read from its newest
 * snapshot and cannot be saved. The repository is the only store for a file: no database row
 * changes on a save. A save names the blob sha it replaces, so a save based on an older read is
 * refused with a conflict that carries the current sha. Reads and writes use the project's creator
 * token, as the worker does.
 */
@Service
public class SpecService {

  /** The largest spec accepted, in UTF-8 bytes. */
  static final int MAX_SPEC_BYTES = 2 * 1024 * 1024;

  static final String DEFAULT_MESSAGE = "Update API spec (EmitKit)";

  private static final String RUN_NOT_STARTED = "Could not start generation run";

  private static final Logger LOG = LoggerFactory.getLogger(SpecService.class);

  private final ProjectAccess projectAccess;
  private final ProjectRepository projects;
  private final SpecSourceResolver resolver;
  private final SpecSnapshotRepository snapshots;
  private final VcsProvider vcsProvider;
  private final RunService runs;
  private final AuditRecorder auditRecorder;
  private final TransactionTemplate transactions;

  public SpecService(
      ProjectAccess projectAccess,
      ProjectRepository projects,
      SpecSourceResolver resolver,
      SpecSnapshotRepository snapshots,
      VcsProvider vcsProvider,
      RunService runs,
      AuditRecorder auditRecorder,
      PlatformTransactionManager transactionManager) {
    this.projectAccess = projectAccess;
    this.projects = projects;
    this.resolver = resolver;
    this.snapshots = snapshots;
    this.vcsProvider = vcsProvider;
    this.runs = runs;
    this.auditRecorder = auditRecorder;
    this.transactions = new TransactionTemplate(transactionManager);
    this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * Reads the spec of a project, or of the spec source named by {@code specSource}.
   *
   * @param specSource the source's ULID, or {@code null} for the project's default source
   * @throws AppException NOT_FOUND when the project is missing, the user is not a member of its
   *     org, or the source is unknown or belongs to another project; FORBIDDEN when the member's
   *     role lacks SPEC_VIEW; SPEC_NOT_FOUND when the spec file is not on the default branch, or
   *     when a URL source has no snapshot yet
   */
  public SpecResponse get(String projectId, @Nullable String specSource) {
    SpecSource source = resolver.resolve(projectId, specSource, Permission.SPEC_VIEW);
    if (source.getKind() == SpecSourceKind.URL) {
      return newestSnapshot(source);
    }
    Project project = projectOf(source);
    VcsClient vcs = vcsProvider.forProject(project.getCreatedBy());
    FileContent file = readSpec(vcs, project, source.getSpecPath());
    return new SpecResponse(file.content(), file.sha(), formatOf(source.getSpecPath()));
  }

  /**
   * Saves the spec of a project, or of the spec source named by {@code specSource}, as one commit
   * on the default branch. With {@code generate}, a manual run is then started on the saved spec.
   * The run's permission is checked before the commit, so a caller who may not start runs gets
   * nothing committed.
   *
   * @param specSource the source's ULID, or {@code null} for the project's default source
   * @throws AppException NOT_FOUND or FORBIDDEN as for {@link #get}, with SPEC_EDIT, and with
   *     RUN_TRIGGER too when {@code generate} is set; SPEC_READ_ONLY when the source is a URL
   *     source, checked before any VCS call; SPEC_TOO_LARGE when the content is over 2 MB in UTF-8,
   *     checked before any VCS call; SPEC_CONFLICT when the file changed since the request's sha
   *     was read, with the current sha in {@code currentSha}
   */
  public SaveSpecResponse save(
      String projectId,
      SaveSpecRequest request,
      @Nullable String userId,
      @Nullable String specSource) {
    SpecSource source = resolver.resolve(projectId, specSource, Permission.SPEC_EDIT);
    if (source.getKind() == SpecSourceKind.URL) {
      throw new AppException(ErrorCode.SPEC_READ_ONLY, "this spec source is read-only");
    }
    if (request.generate()) {
      projectAccess.require(projectId, Permission.RUN_TRIGGER);
    }
    if (request.content().getBytes(StandardCharsets.UTF_8).length > MAX_SPEC_BYTES) {
      throw new AppException(ErrorCode.SPEC_TOO_LARGE, "spec is larger than 2 MB");
    }
    Project project = projectOf(source);
    VcsClient vcs = vcsProvider.forProject(project.getCreatedBy());
    String repo = project.getRepoFullName();
    String path = source.getSpecPath();
    CommitRef commit;
    try {
      commit =
          vcs.putFile(
              repo,
              path,
              request.content(),
              request.sha(),
              commitMessage(request.message()),
              project.getDefaultBranch());
    } catch (VcsConflictException e) {
      throw saveConflict(vcs, project, path, request.sha(), e);
    }
    auditSpecUpdate(projectId, project.getOrgId(), commit.sha());
    String newSha = GitBlob.sha(request.content());
    if (!request.generate()) {
      return new SaveSpecResponse(commit.sha(), newSha, null, null);
    }
    return startRun(source, userId, commit.sha(), newSha);
  }

  /**
   * Records the commit in its own short transaction. The commit is already on the VCS host and
   * cannot be undone, so a failed audit write is logged and the save still succeeds.
   */
  private void auditSpecUpdate(String projectId, String orgId, String commitSha) {
    try {
      transactions.executeWithoutResult(status ->
          auditRecorder.record(
              orgId, "spec.update", "project", projectId, Map.of("commitSha", commitSha)));
    } catch (RuntimeException e) {
      LOG.error("could not audit spec update of project {} at {}", projectId, commitSha, e);
    }
  }

  /**
   * Starts a manual run on the spec just committed. The commit stands whatever happens here, so a
   * run that cannot start is reported in {@code runError} instead of failing the save.
   */
  private SaveSpecResponse startRun(
      SpecSource source, @Nullable String userId, String commitSha, String newSha) {
    try {
      GenerationRun run = runs.create(source, RunTrigger.MANUAL, false, userId, null);
      return new SaveSpecResponse(commitSha, newSha, run.getId(), null);
    } catch (AppException e) {
      return new SaveSpecResponse(
          commitSha, newSha, null, new ProblemSummary(e.code().name(), e.getMessage()));
    } catch (RuntimeException e) {
      LOG.error("Could not start generation run for project {}", source.getProjectId(), e);
      return new SaveSpecResponse(
          commitSha, newSha, null, new ProblemSummary(ErrorCode.INTERNAL.name(), RUN_NOT_STARTED));
    }
  }

  /**
   * The error for a write the provider refused. The file is read again: if its sha still equals the
   * one the save named, nobody changed it, so the provider's own conflict (for example a branch
   * protection rule) is returned unchanged. Otherwise the file changed and the error carries the
   * current sha.
   */
  private static AppException saveConflict(
      VcsClient vcs,
      Project project,
      String path,
      String requestedSha,
      VcsConflictException refusal) {
    FileContent current = readSpec(vcs, project, path);
    if (current.sha().equals(requestedSha)) {
      return refusal;
    }
    return new AppException(
        ErrorCode.SPEC_CONFLICT,
        "Someone else changed this file",
        Map.of("currentSha", current.sha()),
        refusal);
  }

  /** The newest snapshot of a URL source, which is what a read of that source returns. */
  private SpecResponse newestSnapshot(SpecSource source) {
    SpecSnapshot snapshot =
        snapshots
            .findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(source.getId())
            .orElseThrow(() ->
                new AppException(ErrorCode.SPEC_NOT_FOUND, "no snapshot of this spec source yet"));
    String content = snapshot.getRawContent();
    String format = content.strip().startsWith("{") ? "json" : "yaml";
    return new SpecResponse(content, snapshot.getContentHash(), format);
  }

  /** The project a source belongs to. The resolver has already found the source under it. */
  private Project projectOf(SpecSource source) {
    return projects.findById(source.getProjectId()).orElseThrow();
  }

  private static FileContent readSpec(VcsClient vcs, Project project, String path) {
    try {
      return vcs.getFile(project.getRepoFullName(), path, project.getDefaultBranch());
    } catch (VcsNotFoundException e) {
      throw new AppException(ErrorCode.SPEC_NOT_FOUND, "spec file not found: " + path, Map.of(), e);
    }
  }

  private static String formatOf(String specPath) {
    return specPath.toLowerCase(Locale.ROOT).endsWith(".json") ? "json" : "yaml";
  }

  private static String commitMessage(@Nullable String message) {
    return message == null || message.isBlank() ? DEFAULT_MESSAGE : message;
  }
}
