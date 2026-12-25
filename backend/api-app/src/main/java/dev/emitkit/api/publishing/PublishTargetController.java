package dev.emitkit.api.publishing;

import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The publish targets of a project: which generator of which spec source publishes, with which
 * credential. Behind {@code DIRECT_PUBLISH}. Reading needs {@code PROJECT_VIEW}; replacing needs
 * {@code CONFIG_EDIT}.
 */
@RestController
@RequestMapping("/api/v1/projects/{id}/publish-targets")
@RequiresFlag(FeatureFlag.DIRECT_PUBLISH)
@Tag(name = "Publishing", description = "Registry credentials used to publish generated SDKs.")
public class PublishTargetController {

  private final PublishTargetService targets;

  public PublishTargetController(PublishTargetService targets) {
    this.targets = targets;
  }

  @GetMapping
  @Operation(summary = "List the publish targets of a project")
  public PublishTargetList listPublishTargets(@PathVariable("id") String id) {
    return targets.list(id);
  }

  @PutMapping
  @Operation(
      summary =
          "Replace the publish targets of a project; a target left out is deleted, or disabled"
              + " when it has publish jobs")
  public PublishTargetList replacePublishTargets(
      @PathVariable("id") String id, @RequestBody PublishTargetRequest request) {
    return targets.replace(id, request);
  }
}
