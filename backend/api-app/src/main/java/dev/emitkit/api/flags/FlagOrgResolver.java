package dev.emitkit.api.flags;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Finds the organization that owns a route's resource from its path variables. */
@Component
class FlagOrgResolver {

  /** Path variable -> SQL that returns the owning org id. Tickets add their own variables here. */
  static final Map<String, String> ORG_QUERIES =
      Map.ofEntries(
          Map.entry("id", "SELECT org_id FROM projects WHERE id = ?"),
          Map.entry("projectId", "SELECT org_id FROM projects WHERE id = ?"),
          Map.entry(
              "runId",
              "SELECT p.org_id FROM generation_runs r JOIN projects p ON p.id = r.project_id"
                  + " WHERE r.id = ?"),
          Map.entry(
              "vid",
              "SELECT p.org_id FROM sdk_versions v JOIN projects p ON p.id = v.project_id"
                  + " WHERE v.id = ?"),
          Map.entry(
              "sid",
              "SELECT p.org_id FROM spec_sources s JOIN projects p ON p.id = s.project_id"
                  + " WHERE s.id = ?"));

  private final JdbcClient jdbc;

  FlagOrgResolver(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Whether {@code variable} can name an organization: {@code orgId} or a key of ORG_QUERIES. */
  static boolean knows(String variable) {
    return "orgId".equals(variable) || ORG_QUERIES.containsKey(variable);
  }

  /**
   * The organization that owns the route's resource. An {@code orgId} variable is the answer with
   * no query. Otherwise the route must have exactly one variable that ORG_QUERIES knows. The result
   * is empty when that row does not exist, or when the route has no such variable (the startup
   * check rejects those routes, so this is only a fail-closed backstop).
   */
  Optional<String> orgOf(Map<String, String> pathVariables) {
    String orgId = pathVariables.get("orgId");
    if (orgId != null) {
      return Optional.of(orgId);
    }
    List<String> known = pathVariables.keySet().stream().filter(ORG_QUERIES::containsKey).toList();
    if (known.size() != 1) {
      return Optional.empty();
    }
    String variable = known.get(0);
    return jdbc.sql(ORG_QUERIES.get(variable))
        .param(pathVariables.get(variable))
        .query(String.class)
        .optional();
  }
}
