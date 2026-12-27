package dev.emitkit.api.access;

import static dev.emitkit.api.access.Permission.PROJECT_VIEW;
import static dev.emitkit.api.access.Permission.RUN_TRIGGER;
import static dev.emitkit.api.access.Permission.RUN_VIEW;
import static dev.emitkit.api.access.Permission.SPEC_EDIT;
import static dev.emitkit.api.access.Permission.SPEC_VIEW;

import dev.emitkit.api.tokens.TokenScope;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The permissions an API token's scopes grant (spec v2 section 4.1). Every scope grants {@code
 * PROJECT_VIEW}, so a token can address its project. No scope grants org, member, config, project
 * create or delete, or run cancel, rerun or approve.
 */
public final class TokenPermissions {

  private static final Map<TokenScope, Set<Permission>> TABLE = new EnumMap<>(TokenScope.class);

  static {
    TABLE.put(TokenScope.RUNS_TRIGGER, Set.of(RUN_TRIGGER, PROJECT_VIEW));
    TABLE.put(TokenScope.RUNS_READ, Set.of(RUN_VIEW, PROJECT_VIEW));
    TABLE.put(TokenScope.SPECS_READ, Set.of(SPEC_VIEW, PROJECT_VIEW));
    TABLE.put(TokenScope.SPECS_WRITE, Set.of(SPEC_EDIT, SPEC_VIEW, PROJECT_VIEW));
    TABLE.put(TokenScope.VERSIONS_READ, Set.of(RUN_VIEW, PROJECT_VIEW));
  }

  private TokenPermissions() {}

  /** Returns the unmodifiable union of the permissions that {@code scopes} grant. */
  public static Set<Permission> of(Set<TokenScope> scopes) {
    EnumSet<Permission> granted = EnumSet.noneOf(Permission.class);
    for (TokenScope scope : scopes) {
      granted.addAll(TABLE.get(scope));
    }
    return Collections.unmodifiableSet(granted);
  }
}
