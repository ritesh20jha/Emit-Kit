package dev.emitkit.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.common.id.Ids;
import jakarta.persistence.EntityManager;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/** Schema and mapping tests for V13 api_tokens (TOK-01). */
class TOK01ApiTokenSchemaIT extends PostgresIT {

  private static final Instant CREATED = Instant.parse("2026-12-10T09:00:00Z");

  @Autowired private UserRepository users;
  @Autowired private OrganizationRepository orgs;
  @Autowired private ApiTokenRepository tokens;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private EntityManager entityManager;

  private User user;
  private Organization org;

  @BeforeEach
  void seed() {
    user = users.saveAndFlush(new User(null, 1L, "octocat", "Octo", "o@example.com", "https://a"));
    org = orgs.saveAndFlush(new Organization(null, "github", "900", "acme", "acme", false, null));
  }

  @Test
  void prefixIsNotUnique_butTokenHashIs() {
    tokens.saveAndFlush(token("hash-a", "k3Hd9Qx2"));

    // Same prefix, different hash: accepted. TOK-02 looks up candidates by prefix and compares
    // hashes.
    tokens.saveAndFlush(token("hash-b", "k3Hd9Qx2"));

    // Same hash: rejected by the UNIQUE constraint on token_hash.
    assertThatThrownBy(() -> tokens.saveAndFlush(token("hash-a", "zZ9aB8cD")))
        .isInstanceOf(DataIntegrityViolationException.class);
  }

  @Test
  void scopesMustBeNonEmptyArray() {
    String id = Ids.newUlid();

    assertThatThrownBy(() ->
            jdbc.update(
                "INSERT INTO api_tokens (id, org_id, name, token_hash, prefix, scopes,"
                    + " created_by, created_at) VALUES (?, ?, 'ci', ?, 'k3Hd9Qx2', '[]'::jsonb,"
                    + " ?, ?)",
                id,
                org.getId(),
                "hash-empty",
                user.getId(),
                Timestamp.from(CREATED)))
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("api_tokens_scopes_check");
  }

  @Test
  void scopesRoundTripAsList() {
    ApiToken saved =
        tokens.saveAndFlush(
            new ApiToken(
                null,
                org.getId(),
                "ci",
                "hash-roundtrip",
                "k3Hd9Qx2",
                List.of("runs:trigger", "specs:read"),
                user.getId(),
                CREATED,
                null));

    // Clear the persistence context so findById reads the row back from the database.
    entityManager.flush();
    entityManager.clear();
    assertThat(tokens.findById(saved.getId()))
        .hasValueSatisfying(
            found -> assertThat(found.getScopes()).containsExactly("runs:trigger", "specs:read"));
  }

  @Test
  void findByPrefix_returnsCandidates() {
    ApiToken first = tokens.saveAndFlush(token("hash-p1", "k3Hd9Qx2"));
    ApiToken second = tokens.saveAndFlush(token("hash-p2", "k3Hd9Qx2"));
    tokens.saveAndFlush(token("hash-p3", "other123"));

    assertThat(tokens.findByPrefix("k3Hd9Qx2"))
        .extracting(ApiToken::getId)
        .containsExactlyInAnyOrder(first.getId(), second.getId());
    assertThat(tokens.findByPrefix("nomatch0")).isEmpty();
  }

  @Test
  void revoke_setsRevokedAtOnce() {
    ApiToken saved = tokens.saveAndFlush(token("hash-rev", "k3Hd9Qx2"));
    Instant first = Instant.parse("2026-12-11T10:00:00Z");

    saved.revoke(first);
    saved.revoke(Instant.parse("2026-12-12T10:00:00Z"));
    // Clear the persistence context so findById reads the row back from the database.
    entityManager.flush();
    entityManager.clear();

    assertThat(tokens.findById(saved.getId()))
        .hasValueSatisfying(found -> assertThat(found.getRevokedAt()).isEqualTo(first));
  }

  @Test
  void activeByOrg_excludesRevoked_newestFirst() {
    ApiToken older = tokens.saveAndFlush(tokenAt("hash-o1", "aaaaaaaa", CREATED));
    ApiToken newer = tokens.saveAndFlush(tokenAt("hash-o2", "bbbbbbbb", CREATED.plusSeconds(60)));
    ApiToken revoked =
        tokens.saveAndFlush(tokenAt("hash-o3", "cccccccc", CREATED.plusSeconds(120)));
    revoked.revoke(CREATED.plusSeconds(180));
    tokens.flush();

    assertThat(tokens.findByOrgIdAndRevokedAtIsNullOrderByCreatedAtDesc(org.getId()))
        .extracting(ApiToken::getId)
        .containsExactly(newer.getId(), older.getId());
  }

  private ApiToken token(String hash, String prefix) {
    return tokenAt(hash, prefix, CREATED);
  }

  private ApiToken tokenAt(String hash, String prefix, Instant createdAt) {
    return new ApiToken(
        null,
        org.getId(),
        "ci",
        hash,
        prefix,
        List.of("runs:trigger"),
        user.getId(),
        createdAt,
        null);
  }
}
