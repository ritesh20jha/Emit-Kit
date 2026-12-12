package dev.emitkit.api.admin.health;

import dev.emitkit.api.admin.PlatformAdmin;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The platform health page. Platform admins only, while the ops health flag is on. */
@RestController
@RequestMapping("/api/v1/admin/health")
@PlatformAdmin
@RequiresFlag(value = FeatureFlag.OPS_HEALTH, global = true)
@Tag(name = "Admin", description = "Platform operator views. Platform admins only.")
public class HealthController {

  private final HealthService health;

  public HealthController(HealthService health) {
    this.health = health;
  }

  @GetMapping
  @Operation(
      summary =
          "RabbitMQ queue depths, live workers, sandbox slots and the most constrained GitHub quotas")
  public HealthResponse health() {
    return health.health();
  }
}
