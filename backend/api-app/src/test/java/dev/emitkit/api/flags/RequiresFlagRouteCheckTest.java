package dev.emitkit.api.flags;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.common.flags.FeatureFlag;
import java.util.Set;
import org.junit.jupiter.api.Test;

class RequiresFlagRouteCheckTest {

  @RequiresFlag(FeatureFlag.ANALYTICS)
  static class Org {}

  @RequiresFlag(value = FeatureFlag.ANALYTICS, global = true)
  static class Global {}

  private static RequiresFlag flag(boolean global) {
    return (global ? Global.class : Org.class).getAnnotation(RequiresFlag.class);
  }

  @Test
  void orgIdRoute_ok() {
    assertThat(RequiresFlagRouteCheck.problems(flag(false), Set.of("/api/v1/orgs/{orgId}/x/{cid}")))
        .isEmpty();
  }

  @Test
  void singleKnownVariable_ok() {
    assertThat(
            RequiresFlagRouteCheck.problems(
                flag(false), Set.of("/api/v1/spec-sources/{sid}/schedule")))
        .isEmpty();
  }

  @Test
  void unknownVariable_reported() {
    assertThat(RequiresFlagRouteCheck.problems(flag(false), Set.of("/api/v1/widgets/{wid}")))
        .singleElement()
        .asString()
        .contains("/api/v1/widgets/{wid}");
  }

  @Test
  void noVariable_reported() {
    assertThat(RequiresFlagRouteCheck.problems(flag(false), Set.of("/api/v1/schedules/preview")))
        .hasSize(1);
  }

  @Test
  void twoKnownVariablesWithoutOrgId_reported() {
    assertThat(
            RequiresFlagRouteCheck.problems(
                flag(false), Set.of("/api/v1/projects/{id}/runs/{runId}")))
        .hasSize(1);
  }

  @Test
  void outsideApiV1_reported() {
    assertThat(RequiresFlagRouteCheck.problems(flag(true), Set.of("/webhooks/github")))
        .singleElement()
        .asString()
        .contains("/webhooks/github");
  }

  @Test
  void globalRoute_neverReported() {
    assertThat(RequiresFlagRouteCheck.problems(flag(true), Set.of("/api/v1/admin/dlq/{queue}")))
        .isEmpty();
  }
}
