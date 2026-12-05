# TOK-01 · API tokens: schema, service, admin endpoints

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the `api_tokens` table, issue `ek_` tokens whose plaintext is shown once, and expose admin endpoints to list, create and revoke them.

**Lane:** API · **Depends on:** [FLAG-01](FLAG-01-feature-flags.md), [AUD-01](AUD-01-audit-core.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/tok-01`

**Spec:** v2 §4.1, §9 · **Flag:** `API_TOKENS`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V13__api_tokens.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/ApiToken.java`, `ApiTokenRepository.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/tokens/TokenScope.java`, `TokenGenerator.java`, `TokenService.java`, `TokensController.java`, `CreateTokenRequest.java`, `TokenResponse.java`, `CreateTokenResponse.java`
- Test: `backend/domain/src/test/java/dev/emitkit/domain/TOK01ApiTokenSchemaIT.java` (extends `PostgresIT`), `backend/api-app/src/test/java/dev/emitkit/api/tokens/TokenGeneratorTest.java`, `backend/api-app/src/test/java/dev/emitkit/api/tokens/TOK01TokensIT.java` (same annotations, `RedisTestConfig`/`PostgresTestConfig` imports and nested `MockMvcBuilderCustomizer` as `orgs/MembersControllerIT`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/flags/FlagOrgResolver.java` (one `Map.entry("tid", new OrgQuery("SELECT org_id FROM api_tokens WHERE id = ?", "token not found"))` line in `ORG_QUERIES`, so the flag check on `DELETE /api/v1/tokens/{tid}` finds the token's org; the token service throws the same `"token not found"` detail, line 199). Task 4 regenerates `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts`.

## Interfaces

- **Consumes:**
  - `@Audited(action, targetType, target, org, metadata)` from [AUD-01](AUD-01-audit-core.md): `org` is a required SpEL, the aspect runs after return inside the method's transaction. Actions `token.create`, `token.revoke`.
  - `FeatureFlag.API_TOKENS` (`dev.emitkit.common.flags`) and `@RequiresFlag` (`dev.emitkit.api.flags`) from [FLAG-01](FLAG-01-feature-flags.md). On `/api/v1/orgs/{orgId}/tokens` the org is the path `{orgId}`; on `/api/v1/tokens/{tid}` it comes from the `tid` entry this ticket adds to `FlagOrgResolver.ORG_QUERIES`.
  - `OrgAccessService.require(orgId, Permission.MEMBER_ROLE_EDIT)` returning `Membership` (existing, `dev.emitkit.api.access`).
  - `BaseEntity` (existing; ULID id, `@PrePersist` fills the id).
  - `AppException(ErrorCode, String)` (existing).
- **Produces:**
  - Table `api_tokens` (exact columns below). `TOK-02` reads it by `prefix`.
  - `dev.emitkit.domain.ApiToken` (extends `BaseEntity`), getters `getOrgId()`, `getName()`, `getTokenHash()`, `getPrefix()`, `getScopes()` (`List<String>`), `getCreatedBy()`, `getCreatedAt()`, `getLastUsedAt()`, `getExpiresAt()`, `getRevokedAt()`, and `revoke(Instant now)`.
  - `dev.emitkit.domain.ApiTokenRepository extends JpaRepository<ApiToken, String>`: `List<ApiToken> findByPrefix(String prefix)`, `List<ApiToken> findByOrgIdAndRevokedAtIsNullOrderByCreatedAtDesc(String orgId)`.
  - `dev.emitkit.api.tokens.TokenScope` enum: `RUNS_TRIGGER("runs:trigger")`, `RUNS_READ("runs:read")`, `SPECS_READ("specs:read")`, `SPECS_WRITE("specs:write")`, `VERSIONS_READ("versions:read")`. Wire value via `@JsonValue wireName()`. `static TokenScope fromWire(String)` throws `AppException(VALIDATION_FAILED, "unknown scope: <value>")`.
  - `dev.emitkit.api.tokens.TokenGenerator`: `static GeneratedToken generate()` where `record GeneratedToken(String plaintext, String prefix, String hash)`; `static String hash(String plaintext)` returns lowercase hex SHA-256 (64 chars).
  - Token format: `ek_` + `prefix` (8 chars) + `_` + secret (32 chars). Alphabet `0-9A-Za-z`, drawn from `SecureRandom`. Example: `ek_k3Hd9Qx2_7mP0aZ4wLbN1cV8sT6yR2eUj5`.
  - Endpoints (all behind `API_TOKENS`, all MEMBER_ROLE_EDIT, i.e. admins):

| Method & path | Request | Success | Errors |
|---|---|---|---|
| `GET /api/v1/orgs/{orgId}/tokens` | none | 200 `TokenResponse[]` (active tokens only, newest first) | 404 unknown org or non-member; 403 non-admin |
| `POST /api/v1/orgs/{orgId}/tokens` | `CreateTokenRequest` | 201 `CreateTokenResponse` | 400 `VALIDATION_FAILED` (bad name, empty or unknown scope, past `expiresAt`) |
| `DELETE /api/v1/tokens/{tid}` | none | 204 | 404 unknown token or non-member of its org |

  - `CreateTokenRequest` JSON: `{"name": "string 1-80 chars", "scopes": ["runs:trigger", ...] (at least one), "expiresAt": "ISO-8601 instant, optional, must be in the future"}`.
  - `TokenResponse` JSON: `{"id": "26-char ULID", "name": "...", "prefix": "k3Hd9Qx2", "scopes": ["runs:read"], "createdBy": "userId", "createdAt": "ISO instant", "lastUsedAt": null | "ISO instant", "expiresAt": null | "ISO instant"}`. Never contains the hash or the plaintext.
  - `CreateTokenResponse` JSON (201 only): `{"token": "ek_...", "id": "...", "name": "...", "prefix": "...", "scopes": [...], "createdAt": "...", "expiresAt": null | "..."}`. `token` is the only place the plaintext appears.
  - Audit: `token.create` with `target_type = "api_token"`, `target_id = token id`, metadata `{"name", "scopes"}`. `token.revoke` with the same target and empty metadata. Never the token or its hash.

## Tasks

### Task 1: Migration V13 + entity + repository

- [ ] **Step 1: Write the failing test**

```java
// TOK01ApiTokenSchemaIT extends PostgresIT
@Test void prefixIsNotUnique_butTokenHashIs() {
  // two rows with the same prefix are accepted; a second row with the same token_hash is rejected (DataIntegrityViolationException)
}
@Test void scopesMustBeNonEmptyArray() {
  // insert with scopes '[]' → constraint violation api_tokens_scopes_check
}
@Test void scopesRoundTripAsList() {
  // save ApiToken with scopes List.of("runs:trigger","specs:read"); findById returns the same list in order
}
@Test void findByPrefix_returnsCandidates() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*TOK01ApiTokenSchemaIT'`

- [ ] **Step 3: Implement**

  - `V13__api_tokens.sql`:
    ```sql
    CREATE TABLE api_tokens (
        id           varchar(26)  PRIMARY KEY,
        org_id       varchar(26)  NOT NULL REFERENCES organizations (id),
        name         varchar(80)  NOT NULL,
        token_hash   varchar(64)  NOT NULL UNIQUE,
        prefix       varchar(8)   NOT NULL,
        scopes       jsonb        NOT NULL,
        created_by   varchar(26)  NOT NULL REFERENCES users (id),
        created_at   timestamptz  NOT NULL,
        last_used_at timestamptz,
        expires_at   timestamptz,
        revoked_at   timestamptz,
        CONSTRAINT api_tokens_scopes_check
            CHECK (jsonb_typeof(scopes) = 'array' AND jsonb_array_length(scopes) > 0),
        CONSTRAINT api_tokens_prefix_check CHECK (char_length(prefix) = 8)
    );
    CREATE INDEX api_tokens_prefix_idx ON api_tokens (prefix);
    CREATE INDEX api_tokens_org_id_idx ON api_tokens (org_id);
    ```
    The spec says `CHAR(8)`; the column is `varchar(8)` plus a length check because Hibernate's schema validation (`ddl-auto=validate`, see `PostgresIT`) rejects `bpchar` for a `String` field. `prefix` is not unique on purpose: `TOK-02` looks up candidates by prefix and compares hashes.
  - `ApiToken extends BaseEntity` (`dev.emitkit.domain`), table `api_tokens`. Fields map to the columns above. `scopes` is `List<String>` with `@JdbcTypeCode(SqlTypes.JSON)`. `created_at` uses `@CreationTimestamp`, or is set in the constructor. Constructor: `ApiToken(String id, String orgId, String name, String tokenHash, String prefix, List<String> scopes, String createdBy, Instant createdAt, Instant expiresAt)`. `revoke(Instant now)` sets `revokedAt` only when it is still null.
  - `ApiTokenRepository` with the two finder methods in Produces.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests '*TOK01ApiTokenSchemaIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): V13__api_tokens schema and entity"`

### Task 2: Token generator and scopes

- [ ] **Step 1: Write the failing test**

```java
// TokenGeneratorTest (unit, no Spring)
@Test void generatedToken_matchesFormat() {
  TokenGenerator.GeneratedToken t = TokenGenerator.generate();
  assertThat(t.plaintext()).matches("ek_[0-9A-Za-z]{8}_[0-9A-Za-z]{32}");
  assertThat(t.plaintext()).startsWith("ek_" + t.prefix() + "_");
  assertThat(t.prefix()).hasSize(8);
}
@Test void hash_isSha256LowercaseHex() {
  assertThat(TokenGenerator.hash("abc"))
      .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
}
@Test void hash_matchesStoredHash() {
  TokenGenerator.GeneratedToken t = TokenGenerator.generate();
  assertThat(TokenGenerator.hash(t.plaintext())).isEqualTo(t.hash()).hasSize(64);
}
@Test void twoGenerated_areDifferent() { }
@Test void scopeWireNames_matchSpec() {
  assertThat(TokenScope.fromWire("runs:trigger")).isEqualTo(TokenScope.RUNS_TRIGGER);
  assertThat(TokenScope.values()).extracting(TokenScope::wireName)
      .containsExactly("runs:trigger", "runs:read", "specs:read", "specs:write", "versions:read");
}
@Test void unknownScope_isValidationFailed() {
  assertThatThrownBy(() -> TokenScope.fromWire("admin:*"))
      .isInstanceOf(AppException.class)
      .satisfies(e -> assertThat(((AppException) e).code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TokenGeneratorTest'`

- [ ] **Step 3: Implement**

  - `TokenGenerator`: a `SecureRandom` field. `generate()` draws 8 prefix chars and 32 secret chars from the 62-char alphabet (`0-9A-Za-z`), builds `ek_{prefix}_{secret}`, and returns `GeneratedToken(plaintext, prefix, hash(plaintext))`. Use rejection sampling (`random.nextInt(62)` is uniform, so no modulo bias).
  - `hash`: `MessageDigest.getInstance("SHA-256")`, hex encoded in lowercase.
  - `TokenScope`: enum with the wire names above and `@JsonValue`. `fromWire` is a case-sensitive exact match.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TokenGeneratorTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): token generator and scope enum"`

### Task 3: Service, controller, admin endpoints

- [ ] **Step 1: Write the failing test**

```java
// TOK01TokensIT (@SpringBootTest + MockMvc as MembersControllerIT; users ADMIN, EDITOR and a member of another org; flags through FLAG-01's test support: @Import(FlagTestSupport.class) and @Autowired FlagSwitch flags;
//   @BeforeEach flags.resetAll() then flags.set(FeatureFlag.API_TOKENS, true); no hand-written FeatureFlags or @Primary bean)
@Test void create_returns201_withPlaintextOnce() {
  // POST {"name":"ci","scopes":["runs:trigger"]} → 201, body.token matches ek_[0-9A-Za-z]{8}_[0-9A-Za-z]{32}
}
@Test void plaintextShownOnlyOnCreate() {
  // after create: GET list body has no "token" field; DB row has token_hash == TokenGenerator.hash(body.token)
  // and no column equals body.token; audit_events rows of the org do not contain body.token
}
@Test void list_excludesRevoked_andNeverReturnsHash() {
  // create 2, revoke 1 → GET returns 1 item; JSON has no "token" and no "tokenHash" key
}
@Test void revoke_returns204_setsRevokedAt() { }
@Test void revokeTwice_returns204() { }
@Test void unknownScope_returns400() { }
@Test void blankName_returns400() { }
@Test void expiresAtInPast_returns400() { }
@Test void expiresAtInFuture_isKeptInResponse() { }
@Test void editorRole_returns403() { }
@Test void tokenForOtherOrg_revoke_returns404() { }
@Test void auditRecordsCreateAndRevoke_withoutSecret() {
  // audit_events: action 'token.create' target_id = response id, metadata has keys name and scopes only
  // action 'token.revoke' target_id = tid
}
@Test void flagOff_returns404() { }          // flags.set(API_TOKENS, false): GET list and DELETE /tokens/{tid} both 404
@Test void flagAllowlistedForOtherOrg_returns404() { }   // flags.set(API_TOKENS, false); flags.allowOrgs(API_TOKENS, orgB): orgA's list is 404
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK01TokensIT'`

- [ ] **Step 3: Implement**

  - `CreateTokenRequest(@NotBlank @Size(max = 80) String name, @NotEmpty List<String> scopes, @Future Instant expiresAt)`.
  - `TokenService`:
    - `@Transactional @Audited(action = "token.create", targetType = "api_token", target = "#result.id()", org = "#orgId", metadata = "{'name': #result.name(), 'scopes': #result.scopes()}") CreateTokenResponse create(String orgId, String createdBy, CreateTokenRequest request)`. Maps each scope with `TokenScope.fromWire`, de-duplicates the scopes, generates the token with `TokenGenerator.generate()`, saves `ApiToken`, and returns the response with the plaintext.
    - `@Transactional @Audited(action = "token.revoke", targetType = "api_token", target = "#tokenId", org = "#orgId") void revoke(String orgId, String tokenId)`. Loads the token, requires `token.getOrgId().equals(orgId)` (else 404 `NOT_FOUND` "token not found"), and calls `revoke(Instant.now())`. An already-revoked row is a no-op and still returns normally.
    - `List<TokenResponse> list(String orgId)`: calls `findByOrgIdAndRevokedAtIsNullOrderByCreatedAtDesc`.
  - `TokensController` annotated `@RequiresFlag(FeatureFlag.API_TOKENS)`:
    - `GET /api/v1/orgs/{orgId}/tokens`: `orgAccess.require(orgId, MEMBER_ROLE_EDIT)` then `list`.
    - `POST /api/v1/orgs/{orgId}/tokens`: `@ResponseStatus(CREATED)`. `Membership m = orgAccess.require(orgId, MEMBER_ROLE_EDIT)`, then `create(orgId, m.userId(), body)`.
    - `DELETE /api/v1/tokens/{tid}`: `@ResponseStatus(NO_CONTENT)`. Load the token by id (missing: 404), call `orgAccess.require(token.getOrgId(), MEMBER_ROLE_EDIT)` (non-member: 404 from `OrgAccessService`), then `tokens.revoke(token.getOrgId(), tid)`.
  - Do not put the plaintext in logs, exceptions, or `toString()`. `CreateTokenResponse` overrides `toString()` to omit `token`.
  - Add `Map.entry("tid", new OrgQuery("SELECT org_id FROM api_tokens WHERE id = ?", "token not found"))` to `FlagOrgResolver.ORG_QUERIES`. The token service throws the same `"token not found"` detail (line 199).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK01TokensIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): API token admin endpoints behind API_TOKENS"`

### Task 4: OpenAPI contract and TypeScript client

- [ ] **Step 1: Write the failing test**

  `OpenApiSnapshotTest` already fails once the new endpoints exist and `frontend/openapi.json` is stale. Add to `TOK01TokensIT`:

```java
@Test void openApi_documentsTokenEndpoints() {
  // GET /v3/api-docs contains paths /api/v1/orgs/{orgId}/tokens (get, post) and /api/v1/tokens/{tid} (delete),
  // and schemas CreateTokenRequest, TokenResponse, CreateTokenResponse
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*OpenApiSnapshotTest'`

- [ ] **Step 3: Implement**

  - Run `scripts/export-openapi.sh` (Docker must be running). It rewrites `frontend/openapi.json`.
  - Run `cd frontend && pnpm gen:api`. It rewrites `frontend/src/lib/api/generated/schema.d.ts`.
  - Commit both with the backend change. These files are excluded from the size count.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*OpenApiSnapshotTest' --tests '*TOK01TokensIT'`

- [ ] **Step 5: Commit**: `git commit -m "chore(api): export OpenAPI and regenerate client for API tokens"`

---

## Done when

- [ ] All tasks above are committed on `ticket/tok-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `API_TOKENS` and on when the flag is on.
- [ ] `plaintextShownOnlyOnCreate` passes.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start (`ApiToken`, `ApiTokenRepository`, `TokenScope`, `TokenGenerator.hash`, the endpoints above).
