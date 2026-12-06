package dev.emitkit.api.projects;

import dev.emitkit.api.access.Permission;
import dev.emitkit.api.access.ProjectAccess;
import dev.emitkit.api.projects.SpecSourceView.LastFetch;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.flags.FeatureFlag;
import dev.emitkit.common.secret.SecretCipher;
import dev.emitkit.common.secret.SecretContext;
import dev.emitkit.domain.FeatureFlags;
import dev.emitkit.domain.GenerationRunRepository;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.RunStatus;
import dev.emitkit.domain.SdkVersionRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import dev.emitkit.domain.storage.ArtifactStorage;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Lists, creates, edits and removes a project's spec sources. Callers reach it through {@link
 * SpecSourceController}, which checks {@code MULTI_SPEC} for the writes. The {@code SPEC_URL} flag
 * depends on the body, so this service checks it.
 */
@Service
public class SpecSourceService {

  private static final Logger LOG = LoggerFactory.getLogger(SpecSourceService.class);

  private static final String PROJECT_NOT_FOUND = "project not found";
  private static final String SOURCE_NOT_FOUND = "spec source not found";

  /** The UNIQUE (project_id, slug) constraint of spec_sources, from V11. */
  private static final String SLUG_KEY = "spec_sources_project_slug_key";

  private static final String HEADER_TABLE = "spec_sources";
  private static final String HEADER_COLUMN = "url_auth_header_enc";
  private static final Pattern SLUG = Pattern.compile("[a-z0-9][a-z0-9-]{0,39}");
  private static final Pattern PACKAGE_SUFFIX = Pattern.compile("[a-z0-9-]{1,30}");

  /**
   * One HTTP header line: a token name, a colon, then a value of printable ASCII and tabs that has
   * at least one visible character.
   */
  private static final Pattern HEADER_LINE =
      Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+:[ \\t]*[\\x21-\\x7e][\\x20-\\x7e\\t]*");

  private static final Set<String> SPEC_EXTENSIONS = Set.of(".yaml", ".yml", ".json");

  private static final int MAX_HEADER_LENGTH = 1024;
  private static final int MAX_URL_LENGTH = 2048;
  private static final int MAX_SPEC_PATH_LENGTH = 255;

  /** The statuses of a run that has not finished. A delete waits for none of them. */
  private static final List<RunStatus> IN_PROGRESS =
      List.of(RunStatus.QUEUED, RunStatus.RUNNING, RunStatus.AWAITING_APPROVAL);

  private static final String RUNS_OF_SOURCE =
      "SELECT id FROM generation_runs WHERE spec_source_id = :sid";

  private static final String ARTIFACT_KEYS_OF_SOURCE =
      "SELECT storage_key FROM run_artifacts WHERE run_id IN (" + RUNS_OF_SOURCE + ")";

  /**
   * The statements that remove a source, in the order its foreign keys need. Runs go after the rows
   * that point at them, and a run that another run's parent points at is detached first.
   */
  private static final List<String> DELETE_ORDER =
      List.of(
          "DELETE FROM sdk_versions WHERE spec_source_id = :sid",
          "DELETE FROM run_artifacts WHERE run_id IN (" + RUNS_OF_SOURCE + ")",
          "DELETE FROM lint_results WHERE run_id IN (" + RUNS_OF_SOURCE + ")",
          "DELETE FROM run_approvals WHERE run_id IN (" + RUNS_OF_SOURCE + ")",
          "DELETE FROM generation_run_logs WHERE run_id IN (" + RUNS_OF_SOURCE + ")",
          "DELETE FROM generation_run_steps WHERE run_id IN (" + RUNS_OF_SOURCE + ")",
          "UPDATE generation_runs SET parent_run_id = NULL WHERE parent_run_id IN ("
              + RUNS_OF_SOURCE
              + ")",
          "DELETE FROM generation_runs WHERE spec_source_id = :sid",
          "DELETE FROM spec_snapshots WHERE spec_source_id = :sid",
          "DELETE FROM spec_sources WHERE id = :sid");

  /** Headers the fetcher sets or that would let a request reach another host or session. */
  private static final Set<String> FORBIDDEN_HEADERS =
      Set.of(
          "host",
          "content-length",
          "transfer-encoding",
          "connection",
          "cookie",
          "proxy-authorization");

  private final ProjectAccess projectAccess;
  private final SpecSourceRepository sources;
  private final GenerationRunRepository runs;
  private final SdkVersionRepository sdkVersions;
  private final SecretCipher cipher;
  private final FeatureFlags flags;
  private final Environment environment;
  private final JdbcClient jdbc;
  private final ArtifactStorage storage;

  public SpecSourceService(
      ProjectAccess projectAccess,
      SpecSourceRepository sources,
      GenerationRunRepository runs,
      SdkVersionRepository sdkVersions,
      SecretCipher cipher,
      FeatureFlags flags,
      Environment environment,
      JdbcClient jdbc,
      ArtifactStorage storage) {
    this.projectAccess = projectAccess;
    this.sources = sources;
    this.runs = runs;
    this.sdkVersions = sdkVersions;
    this.cipher = cipher;
    this.flags = flags;
    this.environment = environment;
    this.jdbc = jdbc;
    this.storage = storage;
  }

  /**
   * The project's sources, the default first. With {@code MULTI_SPEC} off for the project's org,
   * only the default source is listed, even when other sources exist.
   *
   * @throws AppException NOT_FOUND when the project is missing or the caller is not a member
   */
  public List<SpecSourceView> list(String projectId) {
    Project project = projectAccess.require(projectId, Permission.PROJECT_VIEW);
    List<SpecSource> found =
        flags.isEnabled(FeatureFlag.MULTI_SPEC, project.getOrgId())
            ? sources.findByProjectIdOrderByCreatedAtAscIdAsc(projectId)
            : sources.findDefault(projectId).stream().toList();
    // The default's createdAt is not guaranteed to be the oldest, so put it first explicitly.
    return found.stream()
        .sorted(Comparator.comparing((SpecSource source) -> !source.isDefault()))
        .map(source -> SpecSourceView.of(source, lastFetch(source.getId())))
        .toList();
  }

  /**
   * Creates a source. A {@code URL} source needs {@code SPEC_URL} for the project's org. The
   * encrypted auth header is bound to the new source's id.
   *
   * @throws AppException NOT_FOUND when the project is missing, the caller is not a member, or a
   *     URL source is created while {@code SPEC_URL} is off; FORBIDDEN without {@code CONFIG_EDIT};
   *     VALIDATION_FAILED for a bad field; CONFLICT when the slug is taken
   */
  public SpecSourceView create(String projectId, CreateSpecSourceRequest body) {
    CreateSpecSourceRequest request = emptyAsAbsent(body);
    Project project = projectAccess.require(projectId, Permission.CONFIG_EDIT);
    if (request.kind() == SpecSourceKind.URL
        && !flags.isEnabled(FeatureFlag.SPEC_URL, project.getOrgId())) {
      throw new AppException(ErrorCode.NOT_FOUND, PROJECT_NOT_FOUND);
    }
    validate(request);
    if (sources.findByProjectIdAndSlug(projectId, request.slug()).isPresent()) {
      throw slugTaken();
    }

    SpecSource source =
        new SpecSource(
            null,
            projectId,
            request.name(),
            request.slug(),
            request.kind(),
            request.specPath(),
            request.url());
    if (request.urlAuthHeader() != null) {
      source.setUrlAuthHeaderEnc(
          cipher.encrypt(request.urlAuthHeader(), headerContext(source.getId())));
    }
    source.setPackageSuffix(request.packageSuffix());
    try {
      sources.saveAndFlush(source);
    } catch (DataIntegrityViolationException e) {
      // Only the slug key means the slug was taken by a concurrent create. Any other violation,
      // such as a project deleted mid-request, is not the caller's conflict.
      if (!isSlugKeyViolation(e)) {
        throw e;
      }
      throw slugTaken();
    }
    return SpecSourceView.of(source, null);
  }

  /** An empty packageSuffix or urlAuthHeader means absent on create, as it means clear on PATCH. */
  private static CreateSpecSourceRequest emptyAsAbsent(CreateSpecSourceRequest body) {
    return new CreateSpecSourceRequest(
        body.name(),
        body.slug(),
        body.kind(),
        body.specPath(),
        body.url(),
        "".equals(body.urlAuthHeader()) ? null : body.urlAuthHeader(),
        "".equals(body.packageSuffix()) ? null : body.packageSuffix());
  }

  /**
   * Edits a source. Only the fields present in the body change; a null field is kept. An empty
   * {@code urlAuthHeader} or {@code packageSuffix} clears that field. {@code slug} and {@code kind}
   * are fixed at creation, so a body that sends either is rejected.
   *
   * @throws AppException NOT_FOUND ("spec source not found") for a missing or foreign source, or a
   *     URL source edited while {@code SPEC_URL} is off; FORBIDDEN without {@code CONFIG_EDIT};
   *     VALIDATION_FAILED for a bad field
   */
  @Transactional
  public SpecSourceView update(String sourceId, UpdateSpecSourceRequest request) {
    Owned owned = requireOwned(sourceId, Permission.CONFIG_EDIT);
    SpecSource source = owned.source();
    if (request.slug() != null || request.kind() != null) {
      throw invalid("slug and kind cannot be changed");
    }
    if (source.getKind() == SpecSourceKind.URL
        && !flags.isEnabled(FeatureFlag.SPEC_URL, owned.project().getOrgId())) {
      throw sourceNotFound();
    }
    if (request.name() != null) {
      if (request.name().isBlank()) {
        throw invalid("name must not be blank");
      }
      source.setName(request.name());
    }
    if (source.getKind() == SpecSourceKind.REPO_FILE) {
      if (request.url() != null || request.urlAuthHeader() != null) {
        throw invalid("url and urlAuthHeader are only for a URL source");
      }
      if (request.specPath() != null) {
        requireSpecPath(request.specPath());
        if (source.isDefault() && !request.specPath().equals(source.getSpecPath())) {
          // v1 readers (FetchSpecStep, SpecService, PushHandler, ProjectDetail) still read
          // projects.spec_path, and V11 has no trigger from spec_sources to projects. Write
          // through in this transaction. SRC-10 removes this when the readers move to sources.
          jdbc.sql("UPDATE projects SET spec_path = :path WHERE id = :pid")
              .param("path", request.specPath())
              .param("pid", source.getProjectId())
              .update();
        }
        source.setSpecPath(request.specPath());
      }
    } else {
      if (request.specPath() != null) {
        throw invalid("specPath is only for a REPO_FILE source");
      }
      if (request.url() != null) {
        requireUrl(request.url());
        source.setUrl(request.url());
      }
      if (request.urlAuthHeader() != null) {
        if (request.urlAuthHeader().isEmpty()) {
          source.setUrlAuthHeaderEnc(null);
        } else {
          requireHeaderLine(request.urlAuthHeader());
          source.setUrlAuthHeaderEnc(
              cipher.encrypt(request.urlAuthHeader(), headerContext(source.getId())));
        }
      }
    }
    if (request.packageSuffix() != null) {
      String suffix = request.packageSuffix().isEmpty() ? null : request.packageSuffix();
      requirePackageSuffix(suffix);
      source.setPackageSuffix(suffix);
    }
    return SpecSourceView.of(source, lastFetch(source.getId()));
  }

  /**
   * Removes a source. The default source cannot be removed. Without {@code confirm}, a source with
   * runs or versions is a 409 that counts them. With it, the source's rows are removed in one
   * transaction, in foreign-key order. A source with a run in progress is refused first.
   *
   * @throws AppException CONFLICT for the default source, for a run in progress, or for an
   *     unconfirmed removal of a source with runs or versions; NOT_FOUND ("spec source not found")
   *     for a missing or foreign source; FORBIDDEN without {@code CONFIG_EDIT}
   */
  @Transactional
  public void delete(String sourceId, boolean confirm) {
    SpecSource source = requireOwned(sourceId, Permission.CONFIG_EDIT).source();
    if (source.isDefault()) {
      throw new AppException(ErrorCode.CONFLICT, "the default spec source cannot be removed");
    }
    lockSource(sourceId);
    if (runs.existsBySpecSourceIdAndStatusIn(sourceId, IN_PROGRESS)) {
      throw new AppException(ErrorCode.CONFLICT, "the source has runs in progress");
    }
    SpecSourceUsage usage = usageOf(sourceId);
    if (!confirm && (usage.runs() > 0 || usage.versions() > 0)) {
      throw new AppException(
          ErrorCode.CONFLICT,
          "the source has runs or versions; confirm the removal",
          Map.of("runs", usage.runs(), "versions", usage.versions()),
          null);
    }
    // A late worker log flush could insert a child row between the child deletes and the run
    // delete, so the runs are locked first; the source row lock stops new runs.
    jdbc.sql(RUNS_OF_SOURCE + " FOR UPDATE").param("sid", sourceId).query(String.class).list();
    List<String> artifactKeys =
        jdbc.sql(ARTIFACT_KEYS_OF_SOURCE).param("sid", sourceId).query(String.class).list();
    for (String sql : DELETE_ORDER) {
      jdbc.sql(sql).param("sid", sourceId).update();
    }
    deleteObjectsAfterCommit(artifactKeys);
  }

  /**
   * Removes the artifacts of the deleted runs from object storage once the delete has committed, so
   * a rolled-back delete removes nothing. A failed key is logged and skipped: the rows are gone, so
   * nothing else would find the object.
   */
  private void deleteObjectsAfterCommit(List<String> keys) {
    if (keys.isEmpty()) {
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            for (String key : keys) {
              try {
                storage.delete(key);
              } catch (RuntimeException e) {
                LOG.warn("Could not delete artifact {} of a removed spec source", key, e);
              }
            }
          }
        });
  }

  /**
   * How many runs and released versions a source has.
   *
   * @throws AppException NOT_FOUND ("spec source not found") for a missing or foreign source
   */
  public SpecSourceUsage usage(String sourceId) {
    requireOwned(sourceId, Permission.PROJECT_VIEW);
    return usageOf(sourceId);
  }

  /** A source and its project, once the caller's permission on the project is checked. */
  private record Owned(SpecSource source, Project project) {}

  /**
   * Loads a source and checks the caller's permission on its project. A missing source, a source of
   * a project the caller is not a member of, and a missing project all answer NOT_FOUND "spec
   * source not found", so a foreign id does not leak. FORBIDDEN passes through.
   */
  private Owned requireOwned(String sourceId, Permission permission) {
    SpecSource source = sources.findById(sourceId).orElseThrow(SpecSourceService::sourceNotFound);
    try {
      return new Owned(source, projectAccess.require(source.getProjectId(), permission));
    } catch (AppException e) {
      if (e.code() == ErrorCode.NOT_FOUND) {
        throw sourceNotFound();
      }
      throw e;
    }
  }

  /** Locks the source row until the transaction ends, so no run can be added during a delete. */
  private void lockSource(String sourceId) {
    jdbc.sql("SELECT id FROM spec_sources WHERE id = :sid FOR UPDATE")
        .param("sid", sourceId)
        .query(String.class)
        .optional()
        .orElseThrow(SpecSourceService::sourceNotFound);
  }

  private SpecSourceUsage usageOf(String sourceId) {
    return new SpecSourceUsage(
        Math.toIntExact(runs.countBySpecSourceId(sourceId)),
        Math.toIntExact(sdkVersions.countBySpecSourceId(sourceId)));
  }

  private void validate(CreateSpecSourceRequest request) {
    if (!SLUG.matcher(request.slug()).matches()) {
      throw invalid("slug must match [a-z0-9][a-z0-9-]{0,39}");
    }
    if (SpecSource.DEFAULT_SLUG.equals(request.slug())) {
      throw invalid("slug 'default' is reserved");
    }
    requirePackageSuffix(request.packageSuffix());
    switch (request.kind()) {
      case REPO_FILE -> validateRepoFile(request);
      case URL -> validateUrl(request);
    }
  }

  private static void validateRepoFile(CreateSpecSourceRequest request) {
    requireSpecPath(request.specPath());
    if (request.url() != null || request.urlAuthHeader() != null) {
      throw invalid("url and urlAuthHeader are only for a URL source");
    }
  }

  private void validateUrl(CreateSpecSourceRequest request) {
    if (request.specPath() != null) {
      throw invalid("specPath is only for a REPO_FILE source");
    }
    requireUrl(request.url());
    if (request.urlAuthHeader() != null) {
      requireHeaderLine(request.urlAuthHeader());
    }
  }

  /**
   * A relative repository path to a .yaml, .yml or .json file: non-blank, at most 255 characters,
   * with no empty, '.' or '..' segment. A leading slash gives an empty first segment, so the
   * segment check covers it too. The extension rule is that of {@code
   * ProjectService.requireNewSpecPath}, which is private, plus .json.
   */
  private static void requireSpecPath(@Nullable String path) {
    boolean clean =
        path != null
            && !path.isBlank()
            && path.length() <= MAX_SPEC_PATH_LENGTH
            && SPEC_EXTENSIONS.stream().anyMatch(path.toLowerCase(Locale.ROOT)::endsWith)
            && Arrays.stream(path.split("/", -1))
                .noneMatch(
                    segment -> segment.isEmpty() || segment.equals(".") || segment.equals(".."));
    if (!clean) {
      throw invalid(
          "specPath must be a relative .yaml, .yml or .json file path of at most 255 characters"
              + " with no empty, '.' or '..' segments");
    }
  }

  /** An https URL (http under dev) of at most 2048 characters, with a host and no user info. */
  private void requireUrl(@Nullable String url) {
    // The host is not resolved here. The worker checks addresses when it fetches (SRC-06).
    if (url == null || url.isBlank() || url.length() > MAX_URL_LENGTH || !isAllowedUrl(url)) {
      throw invalid(
          "url must be an absolute https URL with a host and no user name or password, at most"
              + " 2048 characters");
    }
  }

  /** The package suffix, or null. */
  private static void requirePackageSuffix(@Nullable String suffix) {
    if (suffix != null && !PACKAGE_SUFFIX.matcher(suffix).matches()) {
      throw invalid("packageSuffix must match [a-z0-9-]{1,30}");
    }
  }

  /** Scheme https, or http under the dev profile; an absolute URI with a host and no user info. */
  private boolean isAllowedUrl(String url) {
    URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException e) {
      return false;
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    boolean schemeAllowed = scheme.equals("https") || (scheme.equals("http") && isDev());
    String authority = uri.getRawAuthority();
    return schemeAllowed
        && uri.getHost() != null
        && (authority == null || !authority.contains("@"));
  }

  private boolean isDev() {
    return environment.acceptsProfiles(Profiles.of("dev"));
  }

  /**
   * The auth header is one full HTTP header line. The message never repeats the value, so a
   * rejected secret does not reach a response or a log.
   */
  private static void requireHeaderLine(String header) {
    if (header.length() > MAX_HEADER_LENGTH
        || !HEADER_LINE.matcher(header).matches()
        || FORBIDDEN_HEADERS.contains(headerName(header))) {
      throw invalid(
          "urlAuthHeader must be one 'Name: value' header line with a valid name, at most 1024"
              + " characters, and not a header the fetcher sets");
    }
  }

  /** The lowercased name before the first colon. Only called on a value that matched the line. */
  private static String headerName(String header) {
    return header.substring(0, header.indexOf(':')).toLowerCase(Locale.ROOT);
  }

  private @Nullable LastFetch lastFetch(String sourceId) {
    return runs.findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(sourceId)
        .map(run -> new LastFetch(run.getStatus(), run.getCreatedAt(), run.getId()))
        .orElse(null);
  }

  private static SecretContext headerContext(String sourceId) {
    return new SecretContext(HEADER_TABLE, HEADER_COLUMN, sourceId);
  }

  private static AppException invalid(String detail) {
    return new AppException(ErrorCode.VALIDATION_FAILED, detail);
  }

  private static boolean isSlugKeyViolation(DataIntegrityViolationException e) {
    String message = e.getMostSpecificCause().getMessage();
    return message != null && message.contains(SLUG_KEY);
  }

  private static AppException slugTaken() {
    return new AppException(ErrorCode.CONFLICT, "slug is already used by a source of this project");
  }

  /**
   * The one 404 for a spec source route, so a missing, foreign or flagged-off source look alike.
   */
  private static AppException sourceNotFound() {
    return new AppException(ErrorCode.NOT_FOUND, SOURCE_NOT_FOUND);
  }
}
