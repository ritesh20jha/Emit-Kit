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
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceKind;
import dev.emitkit.domain.SpecSourceRepository;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

/**
 * Lists and creates a project's spec sources. Callers reach it through {@link
 * SpecSourceController}, which checks {@code MULTI_SPEC} for a create. The {@code SPEC_URL} flag
 * depends on the body, so this service checks it.
 */
@Service
public class SpecSourceService {

  private static final String PROJECT_NOT_FOUND = "project not found";

  /** The UNIQUE (project_id, slug) constraint of spec_sources, from V11. */
  private static final String SLUG_KEY = "spec_sources_project_slug_key";

  private static final String HEADER_TABLE = "spec_sources";
  private static final String HEADER_COLUMN = "url_auth_header_enc";
  private static final Pattern SLUG = Pattern.compile("[a-z0-9][a-z0-9-]{0,39}");
  private static final Pattern PACKAGE_SUFFIX = Pattern.compile("[a-z0-9-]{1,30}");

  /** One HTTP header line: a token name, a colon, then a value with no CR, LF or control chars. */
  private static final Pattern HEADER_LINE =
      Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+:[ \\t]*[^\\r\\n\\x00-\\x1f]+");

  private static final int MAX_HEADER_LENGTH = 1024;
  private static final int MAX_URL_LENGTH = 2048;
  private static final int MAX_SPEC_PATH_LENGTH = 255;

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
  private final SecretCipher cipher;
  private final FeatureFlags flags;
  private final Environment environment;

  public SpecSourceService(
      ProjectAccess projectAccess,
      SpecSourceRepository sources,
      GenerationRunRepository runs,
      SecretCipher cipher,
      FeatureFlags flags,
      Environment environment) {
    this.projectAccess = projectAccess;
    this.sources = sources;
    this.runs = runs;
    this.cipher = cipher;
    this.flags = flags;
    this.environment = environment;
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
    return found.stream()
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
  public SpecSourceView create(String projectId, CreateSpecSourceRequest request) {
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

  private void validate(CreateSpecSourceRequest request) {
    if (!SLUG.matcher(request.slug()).matches()) {
      throw invalid("slug must match [a-z0-9][a-z0-9-]{0,39}");
    }
    if (SpecSource.DEFAULT_SLUG.equals(request.slug())) {
      throw invalid("slug 'default' is reserved");
    }
    if (request.packageSuffix() != null
        && !PACKAGE_SUFFIX.matcher(request.packageSuffix()).matches()) {
      throw invalid("packageSuffix must match [a-z0-9-]{1,30}");
    }
    switch (request.kind()) {
      case REPO_FILE -> validateRepoFile(request);
      case URL -> validateUrl(request);
    }
  }

  private static void validateRepoFile(CreateSpecSourceRequest request) {
    String path = request.specPath();
    if (path == null || path.isBlank()) {
      throw invalid("specPath is required for a REPO_FILE source");
    }
    // A leading slash gives an empty first segment, so the segment check covers it too.
    boolean clean =
        Arrays.stream(path.split("/", -1))
            .noneMatch(segment -> segment.isEmpty() || segment.equals(".."));
    if (path.length() > MAX_SPEC_PATH_LENGTH || !clean) {
      throw invalid("specPath must be a relative path with no empty or '..' segments");
    }
    if (request.url() != null || request.urlAuthHeader() != null) {
      throw invalid("url and urlAuthHeader are only for a URL source");
    }
  }

  private void validateUrl(CreateSpecSourceRequest request) {
    if (request.specPath() != null) {
      throw invalid("specPath is only for a REPO_FILE source");
    }
    String url = request.url();
    if (url == null || url.isBlank() || url.length() > MAX_URL_LENGTH) {
      throw invalid("url is required for a URL source, at most 2048 characters");
    }
    // The host is not resolved here. The worker checks addresses when it fetches (SRC-06).
    if (!isAllowedUrl(url)) {
      throw invalid("url must be an absolute https URL with a host and no user name or password");
    }
    if (request.urlAuthHeader() != null) {
      requireHeaderLine(request.urlAuthHeader());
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
}
