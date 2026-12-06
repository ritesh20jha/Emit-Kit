package dev.emitkit.api.projects;

import dev.emitkit.api.access.Permission;
import dev.emitkit.api.access.ProjectAccess;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceRepository;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Finds the spec source a request names, after checking the caller's permission on the project. A
 * request that names no source gets the project's default source, so v1 callers are unchanged.
 */
@Component
public class SpecSourceResolver {

  private static final String NOT_FOUND = "spec source not found";

  private final ProjectAccess projectAccess;
  private final SpecSourceRepository sources;

  public SpecSourceResolver(ProjectAccess projectAccess, SpecSourceRepository sources) {
    this.projectAccess = projectAccess;
    this.sources = sources;
  }

  /**
   * Returns the source of a project that a request acts on.
   *
   * @param projectId the project the request is for
   * @param specSourceId the source's ULID, or {@code null} or blank for the default source
   * @param permission the permission the caller needs on the project
   * @return the named source, or the default source when none is named
   * @throws AppException NOT_FOUND when the project is missing or the caller is not a member of its
   *     org, or when the source is unknown or belongs to another project (both give the same
   *     response); FORBIDDEN when the member's role lacks {@code permission}
   */
  public SpecSource resolve(
      String projectId, @Nullable String specSourceId, Permission permission) {
    projectAccess.require(projectId, permission);
    if (specSourceId == null || specSourceId.isBlank()) {
      return sources.findDefault(projectId).orElseThrow(SpecSourceResolver::notFound);
    }
    return sources
        .findById(specSourceId)
        .filter(source -> source.getProjectId().equals(projectId))
        .orElseThrow(SpecSourceResolver::notFound);
  }

  private static AppException notFound() {
    return new AppException(ErrorCode.NOT_FOUND, NOT_FOUND);
  }
}
