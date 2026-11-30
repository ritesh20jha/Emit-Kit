# TOK-02 · Bearer token auth + rate limit

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Authenticate `Authorization: Bearer ek_...` requests as a service principal scoped to the token's org, map token scopes to v1 permissions, and rate-limit each token to 60 requests per minute.

**Lane:** API · **Depends on:** [TOK-01](TOK-01-api-tokens-backend.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/tok-02`

**Spec:** v2 §4.1 (Auth, Rate limit) · **Flag:** `API_TOKENS` (token requests are rejected with 404 when the flag is off, same as the rest of the feature; see Task 2)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/api-app/src/main/java/dev/emitkit/api/auth/BearerTokenFilter.java`, `TokenAuthentication.java`, `TokenAuthenticator.java`, `TokenRateLimiter.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/access/TokenPermissions.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/config/SecurityConfig.java` (appChain: filter, CSRF skip)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/access/OrgAccessService.java` (token branch, `currentUserIdOrNull()`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/access/Membership.java` (javadoc: `userId` and `role` are null for token principals)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunController.java` (`startRun` accepts token principals)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/ApiTokenRepository.java` (add `touchLastUsed`)
- Modify: `gradle/libs.versions.toml` and `backend/api-app/build.gradle.kts` (bucket4j-core and bucket4j-lettuce)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/auth/TOK02BearerAuthIT.java`, `backend/api-app/src/test/java/dev/emitkit/api/access/TokenPermissionsTest.java`

## Interfaces

- **Consumes** (from [TOK-01](TOK-01-api-tokens-backend.md)):
  - Table `api_tokens` and `dev.emitkit.domain.ApiToken` (getters `getId()`, `getOrgId()`, `getTokenHash()`, `getPrefix()`, `getScopes()`, `getExpiresAt()`, `getRevokedAt()`, `getLastUsedAt()`).
  - `dev.emitkit.domain.ApiTokenRepository` with `findByPrefix(String)`.
  - `dev.emitkit.api.tokens.TokenScope` (`RUNS_TRIGGER`, `RUNS_READ`, `SPECS_READ`, `SPECS_WRITE`, `VERSIONS_READ`; `fromWire`, `wireName()`).
  - `dev.emitkit.api.tokens.TokenGenerator.hash(String)` (lowercase hex SHA-256).
  - `FeatureFlag.API_TOKENS`, `@RequiresFlag`.
  - From [AUD-01](AUD-01-audit-core.md): the audit actor resolver. Add a branch: `TokenAuthentication` → `actor_type TOKEN`, `actor_id = token id`.
- **Produces:**
  - `dev.emitkit.api.auth.TokenAuthentication extends AbstractAuthenticationToken`. Principal is `TokenPrincipal(String tokenId, String orgId, Set<TokenScope> scopes)`, a record in the same file. Authorities: `ROLE_TOKEN`. `isAuthenticated()` is true.
  - `OrgAccessService.require(orgId, p)` now accepts a `TokenAuthentication`. For a token, the rules are:
    - `orgId` differs from the token's org: `AppException(NOT_FOUND, "organization not found")`.
    - The scope-derived permission set lacks `p`: `AppException(FORBIDDEN, "token scope does not allow " + p)`.
    - Otherwise returns `new Membership(orgId, null, null)`. `userId` and `role` are null for token principals.
  - `OrgAccessService.currentUserIdOrNull()`: the user id for a session, `null` for a token. `currentUserId()` keeps its current behaviour (throws for anything else).
  - `TokenPermissions.of(Set<TokenScope>)` returns `Set<Permission>`. The mapping is exact:

| Scope | Permissions |
|---|---|
| `runs:trigger` | `RUN_TRIGGER` |
| `runs:read` | `RUN_VIEW`, `PROJECT_VIEW` |
| `specs:read` | `SPEC_VIEW` |
| `specs:write` | `SPEC_EDIT` |
| `versions:read` | `RUN_VIEW` |

  - Token auth error responses (Problem Details, same bodies as `SecurityConfig`): malformed, unknown prefix, wrong secret, revoked or expired all give **401** `UNAUTHENTICATED`. Over the limit gives **429** `RATE_LIMITED` with `Retry-After: <seconds>` (integer, rounded up).
  - Token requests skip CSRF and create no HTTP session. `Set-Cookie: SESSION` is never sent on a token request.
  - `last_used_at` is written at most once per minute per token: `UPDATE api_tokens SET last_used_at = :now WHERE id = :id AND (last_used_at IS NULL OR last_used_at < :now - interval '1 minute')`.
  - Rate limit: bucket4j with the Redis (Lettuce) proxy manager. Key `ratelimit:token:{tokenId}`. Capacity 60, greedy refill 60 tokens per 1 minute. Checked after authentication, before the request reaches the controller.
  - Filter rule: any `Authorization` header that starts with `Bearer ek_` is a token request. Any other `Bearer` value passes through untouched.
  - Path allowlist for token requests: `/api/v1/projects/**`, `/api/v1/runs/**`, `/api/v1/versions/**`, `/api/v1/publish-jobs/**`. Other paths give 403 `FORBIDDEN`.

## Tasks

### Task 1: Principal, scope mapping, OrgAccessService token branch

- [ ] **Step 1: Write the failing test**

```java
// TokenPermissionsTest (unit)
@Test void runsTrigger_grantsRunTriggerOnly() {
  assertThat(TokenPermissions.of(Set.of(TokenScope.RUNS_TRIGGER))).containsExactly(Permission.RUN_TRIGGER);
}
@Test void runsRead_grantsRunViewAndProjectView() {
  assertThat(TokenPermissions.of(Set.of(TokenScope.RUNS_READ)))
      .containsExactlyInAnyOrder(Permission.RUN_VIEW, Permission.PROJECT_VIEW);
}
@Test void specsRead_grantsSpecViewOnly() { }
@Test void specsWrite_grantsSpecEditOnly() { }
@Test void versionsRead_grantsRunView() { }
@Test void tokenNeverGrantsOrgOrMemberPermissions() {
  // all five scopes together: ORG_VIEW, MEMBER_ROLE_EDIT, CONFIG_EDIT, PROJECT_CREATE, RUN_CANCEL, RUN_RERUN, RUN_APPROVE absent
}
// OrgAccessServiceTokenTest (in TOK02BearerAuthIT, Task 1 section)
@Test void tokenForOwnOrg_requireGrantedPermission_returnsMembershipWithNullUser() { }
@Test void tokenForOtherOrg_returns404() { }   // pinned name
@Test void missingScope_returns403() { }       // pinned name
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TokenPermissionsTest' --tests '*TOK02BearerAuthIT'`

- [ ] **Step 3: Implement**

  - `TokenPermissions`: a static `EnumMap<TokenScope, Set<Permission>>` per the table. `of` unions the sets of the given scopes. The result is unmodifiable.
  - `TokenAuthentication extends AbstractAuthenticationToken`: holds a `TokenPrincipal`; `getCredentials()` returns `""` (never the plaintext); `getName()` returns the token id.
  - `OrgAccessService.require`: read the authentication from `SecurityContextHolder`. If it is a `TokenAuthentication`, apply the token rules from Produces. Otherwise keep the existing session logic unchanged.
  - Add `currentUserIdOrNull()` next to `currentUserId()`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TokenPermissionsTest' --tests '*TOK02BearerAuthIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): token principal and scope-to-permission mapping"`

### Task 2: Bearer filter, SecurityConfig wiring, CSRF skip, no session

- [ ] **Step 1: Write the failing test**

```java
// TOK02BearerAuthIT (MockMvc or full IT with a seeded token; the token plaintext is generated in the test)
@Test void validToken_authenticatesAsTokenPrincipal() {
  // GET /api/v1/projects/{id}/runs with Bearer → 200 (scope runs:read)
}
@Test void bearerTokenRequest_skipsCsrf() {
  // POST /api/v1/projects/{id}/runs with Bearer and no X-XSRF-TOKEN → not 403
}
@Test void tokenRequest_createsNoSession() {
  // response has no Set-Cookie header containing SESSION
}
@Test void wrongSecret_returns401() {
  // same prefix as a real token, last char changed → 401 code UNAUTHENTICATED
}
@Test void malformedToken_returns401() { }      // "ek_short" → 401
@Test void unknownPrefix_returns401() { }
@Test void revokedToken_returns401() { }
@Test void expiredToken_returns401() { }
@Test void nonEkBearer_isIgnored_andSessionRulesApply() {
  // "Bearer foo" with no session → 401 from the normal chain, no token lookup
}
@Test void tokenFlagOff_returns404() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT'`

- [ ] **Step 3: Implement**

  - `TokenAuthenticator` (`@Component`): `Optional<TokenPrincipal> authenticate(String plaintext)`. Parse with `^ek_([0-9A-Za-z]{8})_([0-9A-Za-z]{32})$`. No match → empty. Load `findByPrefix(prefix)`. For each candidate: compare `MessageDigest.isEqual(hex(hash(plaintext)), candidate.tokenHash bytes)` (constant-time). Reject when `revokedAt != null` or `expiresAt` is before now. Return the first match, or empty. Do not log the plaintext. Log only the token id on rejection, at DEBUG.
  - `BearerTokenFilter extends OncePerRequestFilter`:
    - `static boolean isTokenRequest(HttpServletRequest)`: the header starts with `Bearer ek_`.
    - When it is a token request: authenticate. On failure, write 401 Problem Details and stop the chain. On success, set `TokenAuthentication` on `SecurityContextHolder`, run `TokenRateLimiter`, and continue. Do not call `saveContext`.
    - Path allowlist for token requests. Only paths under `/api/v1/projects/`, `/api/v1/runs/`, `/api/v1/versions/` and `/api/v1/publish-jobs/` are open to tokens. Any other path returns **403** `FORBIDDEN` from the filter, before the chain. This keeps `/api/v1/me`, `/api/v1/orgs/**` and `/api/v1/tokens/**` (token management) away from token principals, and those endpoints would otherwise get a null session user.
  - `SecurityConfig.appChain`:
    - add `.addFilterBefore(bearerTokenFilter, AnonymousAuthenticationFilter.class)`
    - change `csrfCustomizer` to also call `.ignoringRequestMatchers(BearerTokenFilter::isTokenRequest)`
    - the webhook and actuator chains are unchanged
  - The `API_TOKENS` flag check is already on the controllers. A token request to a flag-off route therefore returns 404 from the controller, as with session requests.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): bearer token security filter and CSRF skip"`

### Task 3: last_used_at and per-token rate limit

- [ ] **Step 1: Write the failing test**

```java
@Test void lastUsedAt_updatedAtMostOncePerMinute() {
  // two requests 10 s apart → last_used_at set once; a request 61 s later updates it
}
@Test void sixtyFirstRequestInAMinute_returns429WithRetryAfter() {
  // 60 GETs → 200 each; the 61st → 429, code RATE_LIMITED, header Retry-After is an integer between 1 and 60
}
@Test void rateLimit_isPerToken() {
  // token A exhausted; token B in the same org still gets 200
}
@Test void rateLimitedRequest_doesNotWriteLastUsedAt() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT'`

- [ ] **Step 3: Implement**

  - Add to `gradle/libs.versions.toml`: `bucket4j-core` and `bucket4j-lettuce`, both pinned to the same exact 8.x release. Add both to `backend/api-app/build.gradle.kts` as `implementation`. Lettuce comes from the existing Redis setup.
  - `TokenRateLimiter`: builds the proxy manager over the Boot `StringRedisTemplate` connection factory (Lettuce). `Optional<Duration> tryConsume(String tokenId)`. Returns the wait time when the bucket is empty; `ConsumptionProbe.getNanosToWaitForRefill()` gives it, and the header is `ceil(nanos / 1e9)`.
  - `ApiTokenRepository.touchLastUsed(String id, Instant now)`: `@Modifying @Query` with the SQL in Produces. Call it from `TokenAuthenticator` after a successful match. It is one statement, so no extra transaction is needed.
  - In `BearerTokenFilter`, after authentication, call `tryConsume`. On an empty bucket, write 429 Problem Details with the `Retry-After` header and stop the chain. Call `touchLastUsed` only after the rate check passes.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): token last_used_at and 60 req/min rate limit"`

### Task 4: Run trigger accepts token principals, audit actor TOKEN

- [ ] **Step 1: Write the failing test**

```java
@Test void tokenWithRunsTrigger_startsRunWithNullTriggeredBy() {
  // POST /api/v1/projects/{id}/runs with Bearer (runs:trigger) → 201; run.triggered_by_user_id IS NULL
}
@Test void tokenWithoutRunsTrigger_startingRun_returns403() { }
@Test void auditActorIsToken_forRunTrigger() {
  // audit_events row action 'run.trigger': actor_type TOKEN, actor_id = token id
}
@Test void tokenCannotReachUserOnlyEndpoints() {
  // GET /api/v1/me with Bearer → 403 (path outside the token allowlist); never 500
}
@Test void tokenCannotManageTokens() {
  // POST /api/v1/orgs/{orgId}/tokens and DELETE /api/v1/tokens/{tid} with Bearer → 403
}
@Test void specWriteWithSpecsWriteToken_doesNotNpe() {
  // PUT /api/v1/projects/{id}/spec with Bearer (specs:write) → 2xx or 4xx from the spec logic, never 500
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT'`

- [ ] **Step 3: Implement**

  - `RunController.startRun`: replace `@CurrentUser EmitKitUser user` with no user parameter. Call `runs.create(id, RunTrigger.MANUAL, request.dryRun(), OrgAccessService.currentUserIdOrNull(), null)`. A session user still gets their id; a token gets null (`runs.triggered_by_user_id` is already nullable, see V3).
  - `ProjectSpecController` (spec write, reachable through `specs:write`) and `LintController` (reachable through `specs:read`) take `@CurrentUser EmitKitUser`. Change them to take no user and use `OrgAccessService.currentUserIdOrNull()` where they need an actor. A token must never hit a null `EmitKitUser`.
  - `RunController.rerunRun` and `decideApproval` need no change: no token scope grants `RUN_RERUN` or `RUN_APPROVE`, so `require` throws 403 first. `MeController` and `OrgController` are outside the token allowlist (Task 2), so they are unreachable with a token. Before merging, grep `currentUserId()` and `EmitKitUser` again and confirm each reachable one is covered.
  - Confirm that AUD-01's actor resolver handles `TokenAuthentication` (Interfaces, Consumes).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT' --tests '*RunControllerIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): run trigger with API tokens, audited as TOKEN"`

---

## Done when

- [ ] All tasks above are committed on `ticket/tok-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `API_TOKENS` and on when the flag is on.
- [ ] `tokenForOtherOrg_returns404` and `missingScope_returns403` pass.
- [ ] PR description lists what this ticket **Produces** (`TokenAuthentication`, `TokenPrincipal`, `OrgAccessService.currentUserIdOrNull()`, the 401/429 behaviour) so E2E-02 can start.
