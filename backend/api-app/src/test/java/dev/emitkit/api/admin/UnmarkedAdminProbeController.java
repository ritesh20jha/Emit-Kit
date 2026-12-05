package dev.emitkit.api.admin;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only route under {@code /api/v1/admin/} with no {@link PlatformAdmin}. The path prefix alone
 * must keep a non-admin out. Scanned into every api-app test context, so it is @Hidden.
 */
@RestController
@Hidden
class UnmarkedAdminProbeController {

  @GetMapping("/api/v1/admin/unmarked")
  String unmarked() {
    return "ok";
  }
}
