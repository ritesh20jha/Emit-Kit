package dev.emitkit.api.publishing;

import dev.emitkit.api.access.Permission;
import dev.emitkit.api.access.ProjectAccess;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.Project;
import dev.emitkit.domain.ProjectPublishTarget;
import dev.emitkit.domain.ProjectPublishTargetRepository;
import dev.emitkit.domain.ProjectRepository;
import dev.emitkit.domain.PublishCredential;
import dev.emitkit.domain.PublishCredentialRepository;
import dev.emitkit.domain.PublishGenerator;
import dev.emitkit.domain.PublishJobRecordRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.domain.SpecSourceRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads and replaces the publish targets of a project. A replace is validated in full before the
 * first write, so a bad entry leaves every row as it was.
 */
@Service
public class PublishTargetService {

  private static final String SOURCE_NOT_FOUND = "spec source not found";
  private static final String DUPLICATE = "duplicate target for a spec source and generator";
  private static final String CONFLICT_DETAIL =
      "a publish target conflicts with a concurrent change to a credential or spec source;"
          + " reload and try again";

  /** The response order: by spec source, then by generator in declaration order. */
  private static final Comparator<ProjectPublishTarget> ORDER =
      Comparator.comparing(ProjectPublishTarget::getSpecSourceId)
          .thenComparingInt(t -> t.getGenerator().ordinal());

  /** The key a target is matched on: one target per spec source and generator. */
  private record Key(String specSourceId, PublishGenerator generator) {}

  private final ProjectAccess projectAccess;
  private final ProjectRepository projects;
  private final ProjectPublishTargetRepository targets;
  private final PublishJobRecordRepository jobs;
  private final PublishCredentialRepository credentials;
  private final SpecSourceRepository sources;

  public PublishTargetService(
      ProjectAccess projectAccess,
      ProjectRepository projects,
      ProjectPublishTargetRepository targets,
      PublishJobRecordRepository jobs,
      PublishCredentialRepository credentials,
      SpecSourceRepository sources) {
    this.projectAccess = projectAccess;
    this.projects = projects;
    this.targets = targets;
    this.jobs = jobs;
    this.credentials = credentials;
    this.sources = sources;
  }

  /**
   * The project's publish targets, in response order.
   *
   * @throws AppException NOT_FOUND for a missing project or a non-member; FORBIDDEN without {@code
   *     PROJECT_VIEW}
   */
  public PublishTargetList list(String projectId) {
    projectAccess.require(projectId, Permission.PROJECT_VIEW);
    return toList(targets.findByProjectId(projectId));
  }

  /**
   * Replaces the project's publish targets with the request's, in one transaction.
   *
   * @throws AppException NOT_FOUND for a missing project, a non-member, or a spec source that is
   *     not the project's; FORBIDDEN without {@code CONFIG_EDIT}; VALIDATION_FAILED naming the
   *     field for a bad entry, a credential of another org or of another registry, or a duplicate
   *     target; CONFLICT when a credential or spec source is removed by a concurrent request
   */
  @Transactional
  public PublishTargetList replace(String projectId, PublishTargetRequest request) {
    Project project = projectAccess.require(projectId, Permission.CONFIG_EDIT);
    // The project lock only serialises replaces with each other.
    projects
        .findByIdForUpdate(projectId)
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "project not found"));

    List<PublishTargetEntry> entries = entries(request);
    checkSources(projectId, entries);
    checkCredentials(project.getOrgId(), entries);

    // A job insert takes a key-share lock on its target, and this lock waits for it. So the
    // job-existence check below cannot miss a job that is being inserted.
    List<ProjectPublishTarget> current = targets.findByProjectIdForUpdate(projectId);
    Set<Key> requested = new HashSet<>();
    for (PublishTargetEntry entry : entries) {
      requested.add(new Key(entry.specSourceId(), entry.generator()));
    }

    List<ProjectPublishTarget> kept = new ArrayList<>();
    List<ProjectPublishTarget> removed = new ArrayList<>();
    for (ProjectPublishTarget row : current) {
      if (requested.contains(new Key(row.getSpecSourceId(), row.getGenerator()))) {
        continue;
      }
      if (jobs.existsByTargetId(row.getId())) {
        // The jobs keep their target, so the history stays; the target stops publishing.
        row.setEnabled(false);
        kept.add(row);
      } else {
        removed.add(row);
      }
    }

    Map<Key, ProjectPublishTarget> byKey = new HashMap<>();
    for (ProjectPublishTarget row : current) {
      byKey.put(new Key(row.getSpecSourceId(), row.getGenerator()), row);
    }
    List<ProjectPublishTarget> result = new ArrayList<>(kept);
    for (PublishTargetEntry entry : entries) {
      ProjectPublishTarget row = byKey.get(new Key(entry.specSourceId(), entry.generator()));
      if (row == null) {
        row =
            new ProjectPublishTarget(
                null,
                projectId,
                entry.specSourceId(),
                entry.generator(),
                entry.credentialId(),
                entry.mode());
      } else {
        row.setCredentialId(entry.credentialId());
        row.setMode(entry.mode());
      }
      row.setEnabled(entry.enabled());
      result.add(row);
    }

    try {
      targets.deleteAll(removed);
      targets.flush();
      targets.saveAllAndFlush(result);
    } catch (DataIntegrityViolationException e) {
      // A credential or spec source deleted by a concurrent request fails the foreign key.
      throw new AppException(ErrorCode.CONFLICT, CONFLICT_DETAIL, Map.of(), e);
    }
    return toList(result);
  }

  /**
   * The body's entries, checked for shape and duplicates. Each failure names its field, so the
   * caller can find it.
   */
  private static List<PublishTargetEntry> entries(PublishTargetRequest request) {
    if (request == null || request.targets() == null) {
      throw invalid("targets is required");
    }
    List<PublishTargetEntry> entries = request.targets();
    Set<Key> seen = new HashSet<>();
    for (int i = 0; i < entries.size(); i++) {
      PublishTargetEntry entry = entries.get(i);
      String at = "targets[" + i + "]";
      if (entry == null) {
        throw invalid(at + " is required");
      }
      requireText(entry.specSourceId(), at + ".specSourceId");
      requireText(entry.credentialId(), at + ".credentialId");
      if (entry.generator() == null) {
        throw invalid(at + ".generator is required");
      }
      if (entry.mode() == null) {
        throw invalid(at + ".mode is required");
      }
      if (entry.enabled() == null) {
        throw invalid(at + ".enabled is required");
      }
      if (!seen.add(new Key(entry.specSourceId(), entry.generator()))) {
        throw invalid(DUPLICATE);
      }
    }
    return entries;
  }

  /**
   * Locks the requested sources, then checks that each belongs to the project. A source that is
   * missing, or belongs to another project, gets the same 404. The lock comes before any target
   * lock: a source delete holds its source row and then needs its targets, so a replace that held
   * targets while waiting for a source would deadlock with it.
   */
  private void checkSources(String projectId, List<PublishTargetEntry> entries) {
    if (entries.isEmpty()) {
      return;
    }
    List<String> ids =
        entries.stream().map(PublishTargetEntry::specSourceId).distinct().sorted().toList();
    Map<String, SpecSource> locked =
        sources.findByIdInForKeyShare(ids).stream()
            .collect(Collectors.toMap(SpecSource::getId, source -> source));
    for (PublishTargetEntry entry : entries) {
      SpecSource source = locked.get(entry.specSourceId());
      if (source == null || !projectId.equals(source.getProjectId())) {
        throw new AppException(ErrorCode.NOT_FOUND, SOURCE_NOT_FOUND);
      }
    }
  }

  /**
   * Each credential must belong to the org, and its registry must be the generator's. An unknown
   * credential and another org's credential get the same message.
   */
  private void checkCredentials(String orgId, List<PublishTargetEntry> entries) {
    for (int i = 0; i < entries.size(); i++) {
      PublishTargetEntry entry = entries.get(i);
      String at = "targets[" + i + "]";
      PublishCredential credential =
          credentials
              .findByIdAndOrgId(entry.credentialId(), orgId)
              .orElseThrow(() ->
                  invalid(
                      at
                          + ".credentialId does not name a publish credential of this"
                          + " organization"));
      PublishGenerator generator = entry.generator();
      if (credential.getRegistry() != generator.registry()) {
        throw invalid(
            at
                + ".credentialId registry "
                + credential.getRegistry()
                + " does not match generator "
                + generator
                + " ("
                + generator.registry()
                + ")");
      }
    }
  }

  private static void requireText(String value, String field) {
    if (value == null || value.isBlank()) {
      throw invalid(field + " is required");
    }
  }

  private static PublishTargetList toList(List<ProjectPublishTarget> rows) {
    return new PublishTargetList(
        rows.stream().sorted(ORDER).map(PublishTargetService::toResponse).toList());
  }

  private static PublishTargetResponse toResponse(ProjectPublishTarget row) {
    return new PublishTargetResponse(
        row.getId(),
        row.getSpecSourceId(),
        row.getGenerator(),
        row.getGenerator().registry(),
        row.getCredentialId(),
        row.getMode(),
        row.isEnabled());
  }

  private static AppException invalid(String detail) {
    return new AppException(ErrorCode.VALIDATION_FAILED, detail);
  }
}
