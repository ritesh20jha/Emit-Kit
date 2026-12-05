package dev.emitkit.api.flags;

import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * Routes that exercise {@link RequiresFlag}. Scanned into every api-app test context, so each route
 * here must pass the startup check. @Hidden keeps them out of the OpenAPI document.
 */
@RestController
@Hidden
@RequiresFlag(FeatureFlag.ANALYTICS)
class FlagTestController {

  @GetMapping("/api/v1/test/flags/orgs/{orgId}")
  String org(@PathVariable String orgId) {
    return "ok";
  }

  @GetMapping("/api/v1/test/flags/projects/{id}")
  String project(@PathVariable String id) {
    return "ok";
  }

  @GetMapping("/api/v1/test/flags/runs/{runId}")
  String run(@PathVariable String runId) {
    return "ok";
  }

  /** The method annotation replaces the class annotation. */
  @RequiresFlag(value = FeatureFlag.OPS_HEALTH, global = true)
  @GetMapping("/api/v1/test/flags/global")
  String global() {
    return "ok";
  }
}
