package dev.emitkit.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.api.GitHubTestCredentials;
import dev.emitkit.api.PostgresTestConfig;
import dev.emitkit.api.RedisTestConfig;
import dev.emitkit.common.id.Ids;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * AUD-01: the nightly job purges audit rows older than 365 days, through {@code
 * audit_events_purge()}, and only on the replica that holds its ShedLock. The table is append-only,
 * so each test inserts its own rows with unique ids and asserts on those rows only.
 */
@SpringBootTest(
    properties = {
      "emitkit.vault.cipher=local",
      GitHubTestCredentials.CLIENT_ID,
      GitHubTestCredentials.CLIENT_SECRET
    })
@Import({RedisTestConfig.class, PostgresTestConfig.class})
class AuditRetentionJobIT {

  private static final String LOCK_NAME = "audit-retention";

  @Autowired private AuditRetentionJob retention;
  @Autowired private JdbcClient jdbc;

  @AfterEach
  void releaseLock() {
    jdbc.sql("delete from shedlock where name = :name").param("name", LOCK_NAME).update();
  }

  @Test
  void retention_deletesRowsOlderThanOneYear() {
    String id = Ids.newUlid();
    insertEvent(id, Instant.now().minus(Duration.ofDays(400)));

    retention.run();

    assertThat(countOf(id)).isZero();
  }

  @Test
  void retention_keepsRowsNewerThanCutoff() {
    String id = Ids.newUlid();
    insertEvent(id, Instant.now().minus(Duration.ofDays(364)));

    retention.run();

    assertThat(countOf(id)).isOne();
  }

  @Test
  void retention_skipsWhenLockHeldElsewhere() {
    String id = Ids.newUlid();
    insertEvent(id, Instant.now().minus(Duration.ofDays(400)));
    jdbc.sql(
            "insert into shedlock (name, lock_until, locked_at, locked_by)"
                + " values (:name, now() + interval '10 minutes', now(), 'other-replica')"
                + " on conflict (name) do update set lock_until = excluded.lock_until,"
                + " locked_at = excluded.locked_at, locked_by = excluded.locked_by")
        .param("name", LOCK_NAME)
        .update();

    retention.run();

    assertThat(countOf(id)).isOne();
  }

  private void insertEvent(String id, Instant createdAt) {
    jdbc.sql(
            "insert into audit_events (id, actor_type, action, created_at)"
                + " values (:id, 'SYSTEM', 'retention.test', :created)")
        .param("id", id)
        .param("created", Timestamp.from(createdAt))
        .update();
  }

  private long countOf(String id) {
    return jdbc.sql("select count(*) from audit_events where id = :id")
        .param("id", id)
        .query(Long.class)
        .single();
  }
}
