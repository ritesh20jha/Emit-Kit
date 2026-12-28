package dev.emitkit.api.access;

import static dev.emitkit.api.access.Permission.CONFIG_EDIT;
import static dev.emitkit.api.access.Permission.MEMBER_ROLE_EDIT;
import static dev.emitkit.api.access.Permission.ORG_VIEW;
import static dev.emitkit.api.access.Permission.PROJECT_CREATE;
import static dev.emitkit.api.access.Permission.PROJECT_DELETE;
import static dev.emitkit.api.access.Permission.PROJECT_VIEW;
import static dev.emitkit.api.access.Permission.RUN_APPROVE;
import static dev.emitkit.api.access.Permission.RUN_CANCEL;
import static dev.emitkit.api.access.Permission.RUN_RERUN;
import static dev.emitkit.api.access.Permission.RUN_TRIGGER;
import static dev.emitkit.api.access.Permission.RUN_VIEW;
import static dev.emitkit.api.access.Permission.SPEC_EDIT;
import static dev.emitkit.api.access.Permission.SPEC_VIEW;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.api.tokens.TokenScope;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TokenPermissionsTest {

  @Test
  void runsTrigger_grantsRunTriggerAndProjectView() {
    assertThat(TokenPermissions.of(Set.of(TokenScope.RUNS_TRIGGER)))
        .containsExactlyInAnyOrder(RUN_TRIGGER, PROJECT_VIEW);
  }

  @Test
  void runsRead_grantsRunViewAndProjectView() {
    assertThat(TokenPermissions.of(Set.of(TokenScope.RUNS_READ)))
        .containsExactlyInAnyOrder(RUN_VIEW, PROJECT_VIEW);
  }

  @Test
  void specsRead_grantsSpecViewAndProjectView() {
    assertThat(TokenPermissions.of(Set.of(TokenScope.SPECS_READ)))
        .containsExactlyInAnyOrder(SPEC_VIEW, PROJECT_VIEW);
  }

  @Test
  void specsWrite_grantsSpecEditSpecViewAndProjectView() {
    assertThat(TokenPermissions.of(Set.of(TokenScope.SPECS_WRITE)))
        .containsExactlyInAnyOrder(SPEC_EDIT, SPEC_VIEW, PROJECT_VIEW);
  }

  @Test
  void versionsRead_grantsRunViewAndProjectView() {
    assertThat(TokenPermissions.of(Set.of(TokenScope.VERSIONS_READ)))
        .containsExactlyInAnyOrder(RUN_VIEW, PROJECT_VIEW);
  }

  @Test
  void everyScope_grantsProjectView() {
    for (TokenScope scope : TokenScope.values()) {
      assertThat(TokenPermissions.of(Set.of(scope))).as("scope %s", scope).contains(PROJECT_VIEW);
    }
  }

  @Test
  void tokenNeverGrantsOrgOrMemberPermissions() {
    Set<Permission> granted = TokenPermissions.of(EnumSet.allOf(TokenScope.class));

    assertThat(granted)
        .doesNotContainAnyElementsOf(
            List.of(
                ORG_VIEW,
                MEMBER_ROLE_EDIT,
                CONFIG_EDIT,
                PROJECT_CREATE,
                PROJECT_DELETE,
                RUN_CANCEL,
                RUN_RERUN,
                RUN_APPROVE));
  }

  @Test
  void noScopes_grantsNothing() {
    assertThat(TokenPermissions.of(Set.of())).isEmpty();
  }

  @Test
  void result_isUnmodifiable() {
    Set<Permission> granted = TokenPermissions.of(Set.of(TokenScope.RUNS_READ));

    assertThatThrownBy(() -> granted.add(RUN_TRIGGER))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
