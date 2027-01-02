package dev.emitkit.api.flags;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Finds the organization that owns a route's resource from its path variables. */
@Component
class FlagOrgResolver {

  /** The 404 detail for an {@code {orgId}} route whose flag is off for that org. */
  static final String ORG_NOT_FOUND = "organization not found";

  /**
   * The SQL that returns a resource's owning org id, and the 404 detail its own controller or
   * service throws for a missing or foreign row. The interceptor answers with that same detail, so
   * a caller cannot tell "row missing" from "row behind a flag".
   */
  record OrgQuery(String sql, String notFound) {}

  /**
   * Path variable -> how to find its org. Tickets add their own variables here. A ticket that adds
   * a variable adds one {@code Map.entry} whose {@code notFound} is EXACTLY the detail its own
   * controller or service throws for a missing or foreign row, so the two bodies cannot be told
   * apart.
   */
  static final Map<String, OrgQuery> ORG_QUERIES =
      Map.ofEntries(
          Map.entry(
              "id", new OrgQuery("SELECT org_id FROM projects WHERE id = ?", "project not found")),
          Map.entry(
              "projectId",
              new OrgQuery("SELECT org_id FROM projects WHERE id = ?", "project not found")),
          Map.entry(
              "runId",
              new OrgQuery(
                  "SELECT p.org_id FROM generation_runs r JOIN projects p ON p.id = r.project_id"
                      + " WHERE r.id = ?",
                  "run not found")),
          Map.entry(
              "vid",
              new OrgQuery(
                  "SELECT p.org_id FROM sdk_versions v JOIN projects p ON p.id = v.project_id"
                      + " WHERE v.id = ?",
                  "version not found")),
          Map.entry(
              "sid",
              new OrgQuery(
                  "SELECT p.org_id FROM spec_sources s JOIN projects p ON p.id = s.project_id"
                      + " WHERE s.id = ?",
                  "spec source not found")),
          Map.entry(
              "tid", new OrgQuery("SELECT org_id FROM api_tokens WHERE id = ?", "token not found")),
          Map.entry(
              "jid",
              new OrgQuery(
                  "SELECT p.org_id FROM publish_jobs j JOIN project_publish_targets t ON t.id ="
                      + " j.target_id JOIN projects p ON p.id = t.project_id WHERE j.id = ?",
                  "publish job not found")));

  /**
   * What the interceptor needs for a route: the owning org, empty when the row does not exist, and
   * the 404 detail to answer with when the row is missing or the flag is off.
   */
  record Resolution(Optional<String> org, String notFound) {}

  private final JdbcClient jdbc;

  FlagOrgResolver(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Whether {@code variable} can name an organization: {@code orgId} or a key of ORG_QUERIES. */
  static boolean knows(String variable) {
    return "orgId".equals(variable) || ORG_QUERIES.containsKey(variable);
  }

  /**
   * The route's owning organization and its not-found detail. An {@code orgId} variable is the
   * answer with no query. Otherwise the route must have exactly one variable that ORG_QUERIES
   * knows. The result is empty when the route has no such variable (the startup check rejects those
   * routes, so this is only a fail-closed backstop).
   */
  Optional<Resolution> resolve(Map<String, String> pathVariables) {
    String orgId = pathVariables.get("orgId");
    if (orgId != null) {
      return Optional.of(new Resolution(Optional.of(orgId), ORG_NOT_FOUND));
    }
    List<String> known = pathVariables.keySet().stream().filter(ORG_QUERIES::containsKey).toList();
    if (known.size() != 1) {
      return Optional.empty();
    }
    String variable = known.get(0);
    OrgQuery query = ORG_QUERIES.get(variable);
    Optional<String> org =
        jdbc.sql(query.sql()).param(pathVariables.get(variable)).query(String.class).optional();
    return Optional.of(new Resolution(org, query.notFound()));
  }
}
