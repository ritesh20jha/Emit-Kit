package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.id.Ids;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Backfill of the default spec source for existing v1 rows (SRC-01). Migrates a fresh database to
 * V8, inserts a populated v1 data set, migrates to the latest version and checks what V11 made of
 * it. The database is its own, so the shared container's {@code test} database is left alone.
 */
class SRC01BackfillIT {

  private static final String DB = "src01_backfill";

  private static final String PROJECT_SQL =
      "INSERT INTO projects (id, org_id, repo_full_name, spec_path, default_branch, output_mode,"
          + " created_by, created_at, updated_at)"
          + " VALUES (?, ?, ?, ?, 'main', 'APPEND', ?, now(), now())";
  private static final String CONFIG_SQL =
      "INSERT INTO project_configs (id, project_id, version, version_strategy, created_by,"
          + " created_at) VALUES (?, ?, 1, 'EMITKIT_MANAGED', ?, now())";
  private static final String RUN_SQL =
      "INSERT INTO generation_runs (id, project_id, config_id, trigger, dry_run, status, created_at)"
          + " VALUES (?, ?, ?, 'MANUAL', ?, 'SUCCESS', now())";
  private static final String SNAPSHOT_SQL =
      "INSERT INTO spec_snapshots (id, project_id, content_hash, raw_content, api_model,"
          + " info_version, created_at) VALUES (?, ?, 'h1', 'openapi: 3.0.0', '{}'::json, '1.0.0',"
          + " now())";
  private static final String VERSION_SQL =
      "INSERT INTO sdk_versions (id, project_id, version, run_id, change_type, changelog,"
          + " created_at) VALUES (?, ?, '1.0.0', ?, 'MINOR', '', now())";

  @Test
  void backfill_createsDefaultSourceAndLinksHistory() throws SQLException {
    createDatabase();
    migrate(MigrationVersion.fromVersion("8"));

    JdbcTemplate jdbc = new JdbcTemplate(dataSource());
    String userId = Ids.newUlid();
    String orgId = Ids.newUlid();
    jdbc.update(
        "INSERT INTO users (id, github_id, login, avatar_url, created_at, updated_at)"
            + " VALUES (?, 1, 'octocat', 'https://a.test/a.png', now(), now())",
        userId);
    jdbc.update(
        "INSERT INTO organizations (id, vcs_org_id, slug, name, is_personal, created_at)"
            + " VALUES (?, '900', 'acme', 'Acme', false, now())",
        orgId);
    String p1 = Ids.newUlid();
    String p2 = Ids.newUlid();
    String p3 = Ids.newUlid();
    jdbc.update(PROJECT_SQL, p1, orgId, "acme/api", "openapi.yaml", userId);
    jdbc.update(PROJECT_SQL, p2, orgId, "acme/legacy", "specs/api.json", userId);
    jdbc.update("UPDATE projects SET deleted_at = now() WHERE id = ?", p2);
    jdbc.update(PROJECT_SQL, p3, orgId, "acme/empty", "openapi.yaml", userId);

    String config1 = Ids.newUlid();
    String config2 = Ids.newUlid();
    jdbc.update(CONFIG_SQL, config1, p1, userId);
    jdbc.update(CONFIG_SQL, config2, p2, userId);

    String run1 = Ids.newUlid();
    String run2 = Ids.newUlid();
    String run3 = Ids.newUlid();
    jdbc.update(RUN_SQL, run1, p1, config1, false);
    jdbc.update(RUN_SQL, run2, p1, config1, true);
    jdbc.update(RUN_SQL, run3, p2, config2, false);

    jdbc.update(SNAPSHOT_SQL, Ids.newUlid(), p1);
    jdbc.update(SNAPSHOT_SQL, Ids.newUlid(), p2);

    jdbc.update(VERSION_SQL, Ids.newUlid(), p1, run1);
    jdbc.update(VERSION_SQL, Ids.newUlid(), p2, run3);

    migrate(MigrationVersion.LATEST);

    // One default source per project, including the soft-deleted one and the project with no
    // history.
    assertThat(count(jdbc, "SELECT count(*) FROM spec_sources")).isEqualTo(3);
    assertThat(
            count(
                jdbc,
                "SELECT count(*) FROM spec_sources"
                    + " WHERE slug = 'default' AND kind = 'REPO_FILE' AND name = 'Default'"))
        .isEqualTo(3);
    assertThat(
            count(
                jdbc,
                "SELECT count(*) FROM projects p"
                    + " WHERE (SELECT count(*) FROM spec_sources s WHERE s.project_id = p.id) = 1"))
        .isEqualTo(3);
    assertThat(
            count(
                jdbc,
                "SELECT count(*) FROM spec_sources WHERE id = '0' || upper(substr(md5(project_id"
                    + " || ':default'), 1, 25))"))
        .isEqualTo(3);
    assertThat(
            count(
                jdbc,
                "SELECT count(*) FROM spec_sources WHERE id ~ '^[0-7][0-9A-HJKMNP-TV-Z]{25}$'"))
        .isEqualTo(3);
    assertThat(specPathOf(jdbc, p1)).isEqualTo("openapi.yaml");
    assertThat(specPathOf(jdbc, p2)).isEqualTo("specs/api.json");

    // Every v1 row is linked, and to its own project's default source.
    assertThat(count(jdbc, "SELECT count(*) FROM generation_runs WHERE spec_source_id IS NULL"))
        .isZero();
    assertThat(count(jdbc, "SELECT count(*) FROM spec_snapshots WHERE spec_source_id IS NULL"))
        .isZero();
    assertThat(count(jdbc, "SELECT count(*) FROM sdk_versions WHERE spec_source_id IS NULL"))
        .isZero();
    assertThat(linkedToOwnDefault(jdbc, "generation_runs")).isEqualTo(3);
    assertThat(linkedToOwnDefault(jdbc, "spec_snapshots")).isEqualTo(2);
    assertThat(linkedToOwnDefault(jdbc, "sdk_versions")).isEqualTo(2);

    // v1 columns survive, and the new NOT NULL columns are as V11 declares them.
    assertThat(nullable(jdbc, "projects", "spec_path")).isEqualTo("YES");
    assertThat(nullable(jdbc, "generation_runs", "spec_source_id")).isEqualTo("NO");
    assertThat(nullable(jdbc, "spec_snapshots", "spec_source_id")).isEqualTo("NO");
    assertThat(nullable(jdbc, "sdk_versions", "spec_source_id")).isEqualTo("NO");

    // The per-project unique constraints are gone; the per-source ones replace them.
    assertThat(constraintCount(jdbc, "spec_snapshots_project_id_content_hash_key")).isZero();
    assertThat(constraintCount(jdbc, "sdk_versions_project_id_version_key")).isZero();
    assertThat(constraintCount(jdbc, "spec_snapshots_source_content_hash_key")).isOne();
    assertThat(constraintCount(jdbc, "sdk_versions_source_version_key")).isOne();

    // The replacement constraints are enforced: the same hash and version on the default source
    // (filled by the trigger) is rejected by name.
    assertThatThrownBy(() -> jdbc.update(SNAPSHOT_SQL, Ids.newUlid(), p1))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("spec_snapshots_source_content_hash_key");
    assertThatThrownBy(() -> jdbc.update(VERSION_SQL, Ids.newUlid(), p1, run1))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("sdk_versions_source_version_key");

    // A project created after the migration still gets its default source from the trigger.
    String p4 = Ids.newUlid();
    jdbc.update(PROJECT_SQL, p4, orgId, "acme/new", "openapi.yaml", userId);
    assertThat(
            count(
                jdbc,
                "SELECT count(*) FROM spec_sources WHERE project_id = ? AND slug = 'default'"
                    + " AND spec_path = 'openapi.yaml'",
                p4))
        .isOne();
  }

  @AfterAll
  static void dropDatabase() throws SQLException {
    try (Connection connection = adminConnection();
        Statement statement = connection.createStatement()) {
      statement.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
    }
  }

  private static void createDatabase() throws SQLException {
    try (Connection connection = adminConnection();
        Statement statement = connection.createStatement()) {
      statement.execute("DROP DATABASE IF EXISTS " + DB + " WITH (FORCE)");
      statement.execute("CREATE DATABASE " + DB);
    }
  }

  /** Migrates the backfill database to {@code target}; {@code LATEST} runs every migration. */
  private static void migrate(MigrationVersion target) {
    Flyway.configure()
        .dataSource(dbUrl(), PostgresIT.POSTGRES.getUsername(), PostgresIT.POSTGRES.getPassword())
        .target(target)
        .load()
        .migrate();
  }

  private static Connection adminConnection() throws SQLException {
    return DriverManager.getConnection(
        PostgresIT.POSTGRES.getJdbcUrl(),
        PostgresIT.POSTGRES.getUsername(),
        PostgresIT.POSTGRES.getPassword());
  }

  private static DriverManagerDataSource dataSource() {
    return new DriverManagerDataSource(
        dbUrl(), PostgresIT.POSTGRES.getUsername(), PostgresIT.POSTGRES.getPassword());
  }

  private static String dbUrl() {
    return "jdbc:postgresql://%s:%d/%s"
        .formatted(
            PostgresIT.POSTGRES.getHost(),
            PostgresIT.POSTGRES.getMappedPort(PostgreSQLContainer.POSTGRESQL_PORT),
            DB);
  }

  private static long count(JdbcTemplate jdbc, String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private static long linkedToOwnDefault(JdbcTemplate jdbc, String table) {
    return count(
        jdbc,
        "SELECT count(*) FROM "
            + table
            + " t JOIN spec_sources s ON s.id = t.spec_source_id"
            + " WHERE s.project_id = t.project_id AND s.slug = 'default'");
  }

  private static String specPathOf(JdbcTemplate jdbc, String projectId) {
    return jdbc.queryForObject(
        "SELECT spec_path FROM spec_sources WHERE project_id = ? AND slug = 'default'",
        String.class,
        projectId);
  }

  private static String nullable(JdbcTemplate jdbc, String table, String column) {
    return jdbc.queryForObject(
        "SELECT is_nullable FROM information_schema.columns"
            + " WHERE table_schema = current_schema() AND table_name = ? AND column_name = ?",
        String.class,
        table,
        column);
  }

  private static long constraintCount(JdbcTemplate jdbc, String name) {
    return count(jdbc, "SELECT count(*) FROM pg_constraint WHERE conname = ?", name);
  }
}
