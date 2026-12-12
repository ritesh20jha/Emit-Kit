package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.id.Ids;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Schema and mapping tests for V15 org_invites (INV-01). Runs without a test transaction: a
 * constraint violation would abort a shared transaction and break cleanup, so each test commits and
 * cleans up its own rows, invites first.
 */
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class INV01SchemaIT extends PostgresIT {

  private static final Instant T1 = Instant.parse("2026-12-01T10:00:00.123456Z");
  private static final Instant T2 = Instant.parse("2026-12-02T10:00:00.123456Z");
  private static final Instant T3 = Instant.parse("2026-12-03T10:00:00.123456Z");
  private static final Instant LATER = Instant.parse("2026-12-10T10:00:00.123456Z");

  @Autowired private OrgInviteRepository invites;
  @Autowired private OrganizationRepository orgs;
  @Autowired private UserRepository users;
  @Autowired private JdbcTemplate jdbc;

  private String orgId;
  private String userId;

  @BeforeEach
  void seed() {
    deleteInvites();
    userId =
        users
            .saveAndFlush(
                new User(
                    null,
                    ThreadLocalRandom.current().nextLong(1L, 1L << 40),
                    "inv-" + Ids.newUlid(),
                    "Inviter",
                    "inviter@example.com",
                    "https://example.com/a.png"))
            .getId();
    orgId =
        orgs.saveAndFlush(
                new Organization(
                    null, "github", Ids.newUlid(), "inv-" + Ids.newUlid(), "Acme", false, null))
            .getId();
  }

  @AfterEach
  void cleanup() {
    deleteInvites();
    jdbc.update("DELETE FROM organizations WHERE id = ?", orgId);
    jdbc.update("DELETE FROM users WHERE id = ?", userId);
  }

  @Test
  void tokenHash_isUnique() {
    invites.saveAndFlush(invite("a@example.com", "same-hash", "enc", T1));

    assertThatThrownBy(() -> invites.saveAndFlush(invite("b@example.com", "same-hash", "enc", T2)))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void roleCheck_rejectsUnknownRole() {
    assertThatThrownBy(() ->
            jdbc.update(
                "INSERT INTO org_invites (id, org_id, email, role, token_hash, invited_by,"
                    + " created_at, expires_at) VALUES (?, ?, 'x@example.com', 'OWNER', ?,"
                    + " ?, now(), now())",
                Ids.newUlid(),
                orgId,
                "hash-owner",
                userId))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void findByTokenHash_returnsRow() {
    OrgInvite saved = invites.saveAndFlush(invite("a@example.com", "hash-find", "enc", T1));

    assertThat(invites.findByTokenHash("hash-find"))
        .hasValueSatisfying(found -> {
          assertThat(found.getId()).isEqualTo(saved.getId());
          assertThat(found.getOrgId()).isEqualTo(orgId);
          assertThat(found.getEmail()).isEqualTo("a@example.com");
          assertThat(found.getRole()).isEqualTo(Role.EDITOR);
          assertThat(found.getInvitedBy()).isEqualTo(userId);
          assertThat(found.getCreatedAt()).isEqualTo(T1);
          assertThat(found.getExpiresAt()).isEqualTo(LATER);
          assertThat(found.isAccepted()).isFalse();
        });
    assertThat(invites.findByTokenHash("no-such-hash")).isEmpty();
  }

  @Test
  void pendingList_excludesAccepted_andOrdersNewestFirst() {
    OrgInvite oldest = invites.saveAndFlush(invite("a@example.com", "hash-1", "enc", T1));
    OrgInvite accepted = invites.saveAndFlush(invite("b@example.com", "hash-2", "enc", T2));
    OrgInvite newest = invites.saveAndFlush(invite("c@example.com", "hash-3", "enc", T3));
    accepted.accept(userId, T2);
    invites.saveAndFlush(accepted);

    assertThat(invites.findByOrgIdAndAcceptedAtIsNullOrderByCreatedAtDesc(orgId))
        .extracting(OrgInvite::getId)
        .containsExactly(newest.getId(), oldest.getId());
  }

  @Test
  void pendingForEmail_returnsOnlyPendingForThatOrgAndEmail() {
    OrgInvite pending = invites.saveAndFlush(invite("a@example.com", "hash-p", "enc", T1));
    OrgInvite accepted = invites.saveAndFlush(invite("a@example.com", "hash-a", "enc", T2));
    accepted.accept(userId, T2);
    invites.saveAndFlush(accepted);
    String otherOrgId =
        orgs.saveAndFlush(
                new Organization(
                    null, "github", Ids.newUlid(), "inv-" + Ids.newUlid(), "Other", false, null))
            .getId();
    try {
      // Same email, pending, but in another org: the finder must not return it.
      invites.saveAndFlush(
          new OrgInvite(
              Ids.newUlid(),
              otherOrgId,
              "a@example.com",
              Role.EDITOR,
              "hash-other-org",
              "enc",
              userId,
              T3,
              LATER));

      assertThat(invites.findByOrgIdAndEmailAndAcceptedAtIsNull(orgId, "a@example.com"))
          .extracting(OrgInvite::getId)
          .containsExactly(pending.getId());
    } finally {
      deleteInvites();
      jdbc.update("DELETE FROM organizations WHERE id = ?", otherOrgId);
    }
  }

  @Test
  void existsPending_isFalseOnceAccepted() {
    OrgInvite saved = invites.saveAndFlush(invite("a@example.com", "hash-e", "enc", T1));
    assertThat(invites.existsByOrgIdAndEmailAndAcceptedAtIsNull(orgId, "a@example.com")).isTrue();

    saved.accept(userId, T2);
    invites.saveAndFlush(saved);

    assertThat(invites.existsByOrgIdAndEmailAndAcceptedAtIsNull(orgId, "a@example.com")).isFalse();
  }

  @Test
  void tokenEnc_nullable_afterAccept() {
    OrgInvite saved = invites.saveAndFlush(invite("a@example.com", "hash-n", "enc", T1));
    assertThat(saved.getTokenEnc()).isEqualTo("enc");

    saved.accept(userId, T2);
    invites.saveAndFlush(saved);

    assertThat(invites.findById(saved.getId()))
        .hasValueSatisfying(reloaded -> {
          assertThat(reloaded.getTokenEnc()).isNull();
          assertThat(reloaded.getAcceptedAt()).isEqualTo(T2);
          assertThat(reloaded.getAcceptedBy()).isEqualTo(userId);
        });
    assertThat(
            jdbc.queryForObject(
                "SELECT token_enc FROM org_invites WHERE id = ?", String.class, saved.getId()))
        .isNull();
  }

  private OrgInvite invite(String email, String tokenHash, String tokenEnc, Instant createdAt) {
    return new OrgInvite(
        Ids.newUlid(), orgId, email, Role.EDITOR, tokenHash, tokenEnc, userId, createdAt, LATER);
  }

  private void deleteInvites() {
    jdbc.update("DELETE FROM org_invites");
  }
}
