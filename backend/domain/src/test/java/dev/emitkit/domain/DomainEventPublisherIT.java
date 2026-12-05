package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.events.DomainEvent;
import dev.emitkit.common.events.DomainEventCodec;
import dev.emitkit.common.events.RunFinished;
import dev.emitkit.common.id.Ids;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Outbox writes for DomainEventPublisher (NTF-01). The class runs without a test transaction so
 * each test controls its own commit or rollback.
 */
@Import(DomainEventPublisher.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DomainEventPublisherIT extends PostgresIT {

  @Autowired private DomainEventPublisher publisher;
  @Autowired private OrganizationRepository orgs;
  @Autowired private OutboxEventRepository outbox;
  @Autowired private PlatformTransactionManager txManager;
  @Autowired private JdbcTemplate jdbc;

  private TransactionTemplate tx;
  private Organization org;

  @BeforeEach
  void seed() {
    tx = new TransactionTemplate(txManager);
    org =
        orgs.saveAndFlush(new Organization(null, null, Ids.newUlid(), "acme", "Acme", false, null));
  }

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM outbox_events WHERE org_id = ?", org.getId());
    jdbc.update("DELETE FROM organizations WHERE id = ?", org.getId());
  }

  @Test
  void publish_withoutTransaction_throwsIllegalTransactionState() {
    DomainEvent event = runFinished();

    assertThatThrownBy(() -> publisher.publish(event))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThat(outboxCount(event.id())).isZero();
  }

  @Test
  void publish_inTransaction_writesOneUnpublishedRow() {
    DomainEvent event = runFinished();

    tx.executeWithoutResult(status -> publisher.publish(event));

    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT type, org_id, created_at, published_at, attempts, payload FROM outbox_events"
                + " WHERE id = ?",
            event.id());
    assertThat(row.get("type")).isEqualTo("RunFinished");
    assertThat(row.get("org_id")).isEqualTo(org.getId());
    assertThat(((Timestamp) row.get("created_at")).toInstant()).isEqualTo(event.occurredAt());
    assertThat(row.get("published_at")).isNull();
    assertThat(row.get("attempts")).isEqualTo(0);
    assertThat(
            jdbc.queryForObject(
                "SELECT payload = CAST(? AS jsonb) FROM outbox_events WHERE id = ?",
                Boolean.class,
                DomainEventCodec.toJson(event),
                event.id()))
        .isTrue();
  }

  @Test
  void rollback_removesOutboxRow() {
    DomainEvent event = runFinished();

    tx.executeWithoutResult(status -> {
      publisher.publish(event);
      assertThat(outbox.existsById(event.id())).isTrue();
      status.setRollbackOnly();
    });

    assertThat(outboxCount(event.id())).isZero();
  }

  @Test
  void duplicateEventId_failsInsert() {
    DomainEvent event = runFinished();
    tx.executeWithoutResult(status -> publisher.publish(event));

    assertThatThrownBy(() -> tx.executeWithoutResult(status -> publisher.publish(event)))
        .isInstanceOf(DataIntegrityViolationException.class);
    assertThat(outboxCount(event.id())).isOne();
  }

  private DomainEvent runFinished() {
    return new RunFinished(
        Ids.newUlid(),
        org.getId(),
        Instant.parse("2026-11-29T10:15:30.123Z"),
        Ids.newUlid(),
        Ids.newUlid(),
        "acme/petstore-sdk",
        null,
        "SUCCESS",
        "MANUAL",
        "1.2.0",
        1500L,
        null);
  }

  private int outboxCount(String id) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM outbox_events WHERE id = ?", Integer.class, id);
  }
}
