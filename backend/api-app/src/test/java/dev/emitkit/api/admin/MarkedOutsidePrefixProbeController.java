package dev.emitkit.api.admin;

import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Test-only route outside {@code /api/v1/admin/} that carries {@link PlatformAdmin} on the method.
 * The annotation alone must keep a non-admin out. Scanned into every api-app test context, so it
 * is @Hidden.
 */
@RestController
@Hidden
class MarkedOutsidePrefixProbeController {

  @GetMapping("/api/v1/test-only/admin-marked")
  @PlatformAdmin
  String marked() {
    return "ok";
  }
}
