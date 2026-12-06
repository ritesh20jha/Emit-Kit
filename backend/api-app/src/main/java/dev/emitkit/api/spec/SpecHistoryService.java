package dev.emitkit.api.spec;

import dev.emitkit.api.access.Permission;
import dev.emitkit.api.projects.SnapshotSummary;
import dev.emitkit.api.projects.SpecSourceResolver;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.SpecSnapshotRepository;
import dev.emitkit.domain.SpecSource;
import dev.emitkit.spec.diff.SpecDiff;
import dev.emitkit.spec.diff.SpecDiffer;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ApiModelJson;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Lists a spec source's saved spec versions and diffs two of them. Both need {@link
 * Permission#SPEC_VIEW} on the project.
 */
@Service
public class SpecHistoryService {

  private final SpecSourceResolver sourceResolver;
  private final SpecSnapshotRepository snapshots;
  private final SpecDiffer differ = new SpecDiffer();

  public SpecHistoryService(SpecSourceResolver sourceResolver, SpecSnapshotRepository snapshots) {
    this.sourceResolver = sourceResolver;
    this.snapshots = snapshots;
  }

  /**
   * The 100 newest snapshots of a spec source, newest first.
   *
   * @param specSource the source's ULID, or {@code null} for the default source
   */
  public List<SnapshotSummary> listSnapshots(String projectId, @Nullable String specSource) {
    SpecSource source = sourceResolver.resolve(projectId, specSource, Permission.SPEC_VIEW);
    return snapshots.findTop100BySpecSourceIdOrderByCreatedAtDescIdDesc(source.getId()).stream()
        .map(s ->
            new SnapshotSummary(
                s.getId(), s.getContentHash(), s.getInfoVersion(), s.getCreatedAt()))
        .toList();
  }

  /**
   * Diffs snapshot {@code fromId} (before) against {@code toId} (after), both of one spec source. A
   * snapshot that is missing, belongs to another project, or belongs to another source is
   * NOT_FOUND.
   *
   * @param specSource the source's ULID, or {@code null} for the default source
   */
  public SpecDiff diff(String projectId, @Nullable String specSource, String fromId, String toId) {
    SpecSource source = sourceResolver.resolve(projectId, specSource, Permission.SPEC_VIEW);
    ApiModel before = model(projectId, source, fromId);
    return differ.diff(before, model(projectId, source, toId));
  }

  private ApiModel model(String projectId, SpecSource source, String snapshotId) {
    return snapshots
        .findById(snapshotId)
        .filter(s -> s.getProjectId().equals(projectId))
        .filter(s -> source.getId().equals(s.getSpecSourceId()))
        .map(s -> ApiModelJson.fromJson(s.getApiModel()))
        .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "snapshot not found"));
  }
}
