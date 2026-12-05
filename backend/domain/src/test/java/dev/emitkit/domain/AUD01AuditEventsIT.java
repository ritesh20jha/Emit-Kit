package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import dev.emitkit.common.id.Ids;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

/** Schema, append-only guard and mapping tests for V12 audit_events (AUD-01). */
class AUD01AuditEventsIT extends PostgresIT {

  private static final String APPEND_ONLY = "42501";

  @Autowired private AuditEventRepository events;
  @Autowired private JdbcTemplate jdbc;

  @PersistenceContext private EntityManager em;

  @Test
  void insertWithNullOrg_storesPlatformRow() {
    AuditEvent platform = events.saveAndFlush(event(null, Instant.now()));
    em.clear();

    assertThat(events.findById(platform.getId()))
        .hasValueSatisfying(e -> assertThat(e.getOrgId()).isNull());
  }

  @Test
  void insertWithOrgIdOfNoOrganization_isAllowed() {
    // No foreign key on org_id: an audit row outlives its organization.
    String noSuchOrg = Ids.newUlid();

    events.saveAndFlush(event(noSuchOrg, Instant.now()));

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_events WHERE org_id = ?", Integer.class, noSuchOrg))
        .isOne();
  }

  @Test
  void actorTypeOutsideEnum_rejectedByCheck() {
    Throwable thrown =
        catchThrowable(() ->
            jdbc.update(
                "INSERT INTO audit_events (id, actor_type, action, created_at)"
                    + " VALUES (?, 'ADMIN', 'LOGIN', now())",
                Ids.newUlid()));

    assertThat(sqlState(thrown)).isEqualTo("23514");
  }

  @Test
  void update_refusedEvenForTableOwner() {
    AuditEvent saved = saveEvent("LOGIN");

    assertRefused(
        () -> jdbc.update("UPDATE audit_events SET action = 'x' WHERE id = ?", saved.getId()));

    assertThat(actionOf(saved.getId())).isEqualTo("LOGIN");
  }

  @Test
  void delete_refusedEvenForTableOwner() {
    AuditEvent saved = saveEvent("LOGIN");

    assertRefused(() -> jdbc.update("DELETE FROM audit_events WHERE id = ?", saved.getId()));

    assertThat(actionOf(saved.getId())).isEqualTo("LOGIN");
  }

  @Test
  void truncate_refusedEvenForTableOwner() {
    AuditEvent saved = saveEvent("LOGIN");

    assertRefused(() -> jdbc.execute("TRUNCATE audit_events"));

    assertThat(actionOf(saved.getId())).isEqualTo("LOGIN");
  }

  @Test
  void purge_deletesRowsOlderThan365DaysOnly() {
    Instant now = Instant.now();
    AuditEvent tooOld = saveEvent(now.minus(366, ChronoUnit.DAYS));
    AuditEvent recent = saveEvent(now.minus(364, ChronoUnit.DAYS));

    Long purged = jdbc.queryForObject("SELECT audit_events_purge()", Long.class);

    assertThat(purged).isOne();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_events WHERE id = ?", Integer.class, tooOld.getId()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_events WHERE id = ?", Integer.class, recent.getId()))
        .isOne();
  }

  @Test
  void purge_flagResetAfterCall_deleteRefusedAgain() {
    saveEvent(Instant.now().minus(366, ChronoUnit.DAYS));
    AuditEvent recent = saveEvent(Instant.now().minus(364, ChronoUnit.DAYS));
    jdbc.queryForObject("SELECT audit_events_purge()", Long.class);

    // Same transaction as the purge: the flag is off again, so a DELETE that matches the surviving
    // row is refused. (The purged row is gone, so a DELETE would otherwise match nothing.)
    assertRefused(() -> jdbc.update("DELETE FROM audit_events WHERE id = ?", recent.getId()));
    assertThat(actionOf(recent.getId())).isEqualTo("LOGIN");
  }

  @Test
  void entityRoundTrip_metadataJsonAndMicrosecondCreatedAt() {
    Instant withNanos = Instant.parse("2026-12-01T10:15:30.123456789Z");
    Map<String, Object> metadata = Map.of("method", "POST", "status", 201);
    AuditEvent saved =
        events.saveAndFlush(
            new AuditEvent(
                null,
                Ids.newUlid(),
                AuditActorType.TOKEN,
                "tok_1",
                "project.create",
                "project",
                "01TARGET",
                metadata,
                "203.0.113.7",
                "curl/8.5",
                withNanos));
    em.clear();

    AuditEvent reloaded = events.findById(saved.getId()).orElseThrow();

    assertThat(reloaded.getActorType()).isEqualTo(AuditActorType.TOKEN);
    assertThat(reloaded.getMetadata()).isEqualTo(metadata);
    assertThat(reloaded.getCreatedAt()).isEqualTo(Instant.parse("2026-12-01T10:15:30.123456Z"));
    assertThat(reloaded.getIp()).isEqualTo("203.0.113.7");
    assertThat(reloaded.getUserAgent()).isEqualTo("curl/8.5");
  }

  private AuditEvent saveEvent(String action) {
    return saveEvent(null, action, Instant.now());
  }

  private AuditEvent saveEvent(Instant createdAt) {
    return saveEvent(null, "LOGIN", createdAt);
  }

  private AuditEvent saveEvent(String orgId, String action, Instant createdAt) {
    AuditEvent saved = events.saveAndFlush(event(orgId, action, createdAt));
    em.flush();
    return saved;
  }

  private AuditEvent event(String orgId, Instant createdAt) {
    return event(orgId, "LOGIN", createdAt);
  }

  private static AuditEvent event(String orgId, String action, Instant createdAt) {
    return new AuditEvent(
        null,
        orgId,
        AuditActorType.USER,
        "usr_1",
        action,
        null,
        null,
        Map.of(),
        null,
        null,
        createdAt);
  }

  private String actionOf(String id) {
    return jdbc.queryForObject("SELECT action FROM audit_events WHERE id = ?", String.class, id);
  }

  /**
   * Runs a statement the trigger must refuse and checks its SQLSTATE. A refused statement aborts
   * the PostgreSQL transaction, so it runs after a savepoint that is rolled back, which keeps the
   * test transaction usable for the row check that follows.
   */
  private void assertRefused(Runnable statement) {
    jdbc.execute("SAVEPOINT refused");
    try {
      assertThat(sqlState(catchThrowable(statement::run))).isEqualTo(APPEND_ONLY);
    } finally {
      jdbc.execute("ROLLBACK TO SAVEPOINT refused");
    }
  }

  /** The SQLSTATE of the PostgreSQL error under a Spring data access exception, or null. */
  private static String sqlState(Throwable t) {
    for (Throwable cause = t; cause != null; cause = cause.getCause()) {
      if (cause instanceof SQLException sql && sql.getSQLState() != null) {
        return sql.getSQLState();
      }
    }
    return null;
  }
}
