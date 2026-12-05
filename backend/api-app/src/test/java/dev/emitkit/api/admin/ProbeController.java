package dev.emitkit.api.admin;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only route guarded by {@link PlatformAdmin}. Scanned into every api-app test context, so it
 * is @Hidden to keep it out of the OpenAPI document.
 */
@RestController
@Hidden
@PlatformAdmin
class ProbeController {

  @GetMapping("/api/v1/admin/probe")
  String probe() {
    return "ok";
  }
}
