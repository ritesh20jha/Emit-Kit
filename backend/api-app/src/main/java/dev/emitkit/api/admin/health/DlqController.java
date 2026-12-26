package dev.emitkit.api.admin.health;

import dev.emitkit.api.admin.PlatformAdmin;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Dead-letter queue views for platform operators, while the ops health flag is on. */
@RestController
@RequestMapping("/api/v1/admin/dlq")
@PlatformAdmin
@RequiresFlag(value = FeatureFlag.OPS_HEALTH, global = true)
@Tag(name = "Admin", description = "Platform operator views. Platform admins only.")
public class DlqController {

  private final DlqService dlq;

  public DlqController(DlqService dlq) {
    this.dlq = dlq;
  }

  @GetMapping
  @Operation(summary = "Peek up to 50 messages of a dead-letter queue without changing it")
  public DlqListResponse listDeadLetters(@RequestParam("queue") String queue) {
    return dlq.list(queue);
  }
}
