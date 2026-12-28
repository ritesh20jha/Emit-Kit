package dev.emitkit.api.projects;

import dev.emitkit.api.access.Permission;
import dev.emitkit.api.access.ProjectAccess;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * A project's settings. The PR preview setting is behind {@code PR_PREVIEWS}, which answers 404
 * before the body is read. Changing a setting needs {@code CONFIG_EDIT}.
 */
@RestController
@Tag(name = "Project settings", description = "Settings of a project that its members change.")
public class ProjectSettingsController {

  private final ProjectService projects;
  private final ProjectAccess projectAccess;
  private final ProjectDetailMapper details;

  public ProjectSettingsController(
      ProjectService projects, ProjectAccess projectAccess, ProjectDetailMapper details) {
    this.projects = projects;
    this.projectAccess = projectAccess;
    this.details = details;
  }

  @PatchMapping("/api/v1/projects/{id}/settings")
  @RequiresFlag(FeatureFlag.PR_PREVIEWS)
  @Operation(summary = "Change a project's settings")
  public ProjectDetail updateSettings(
      @PathVariable("id") String id, @Valid @RequestBody ProjectSettingsRequest request) {
    projectAccess.require(id, Permission.CONFIG_EDIT);
    return details.toDetail(projects.setPrPreviews(id, request.prPreviews()));
  }
}
