package dev.emitkit.api.analytics;

import dev.emitkit.api.access.OrgAccessService;
import dev.emitkit.api.access.Permission;
import dev.emitkit.api.flags.RequiresFlag;
import dev.emitkit.common.flags.FeatureFlag;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Daily generation-run figures of an organization or one of its projects. */
@RestController
@RequiresFlag(FeatureFlag.ANALYTICS)
@Tag(name = "Analytics", description = "Daily generation-run counts, success rates and durations.")
public class AnalyticsController {

  private final AnalyticsService analytics;
  private final OrgAccessService orgAccess;

  public AnalyticsController(AnalyticsService analytics, OrgAccessService orgAccess) {
    this.analytics = analytics;
    this.orgAccess = orgAccess;
  }

  @GetMapping("/api/v1/orgs/{orgId}/analytics")
  @Operation(
      summary =
          "Daily run figures for an organization, or for one of its projects, over a UTC date range")
  public AnalyticsResponse getAnalytics(
      @PathVariable("orgId") String orgId,
      @RequestParam(name = "projectId", required = false) @Nullable String projectId,
      @RequestParam(name = "from", required = true) LocalDate from,
      @RequestParam(name = "to", required = true) LocalDate to) {
    orgAccess.require(orgId, Permission.ANALYTICS_VIEW);
    return analytics.report(orgId, blankToNull(projectId), from, to);
  }

  private static @Nullable String blankToNull(@Nullable String value) {
    return value == null || value.isBlank() ? null : value;
  }
}
