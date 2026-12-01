# TOK-02 · Bearer token auth + rate limit

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Authenticate `Authorization: Bearer ek_...` requests as a service principal scoped to the token's org, map token scopes to v1 permissions, and rate-limit each token to 60 requests per minute.

**Lane:** API · **Depends on:** [TOK-01](TOK-01-api-tokens-backend.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/tok-02`

**Spec:** v2 §4.1 (Auth, Rate limit) · **Flag:** `API_TOKENS` (the filter itself answers 404 to a token request when the flag is off for the token's org; see Task 2)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/api-app/src/main/java/dev/emitkit/api/auth/BearerTokenFilter.java` (not a Spring bean), `TokenAuthentication.java`, `TokenAuthenticator.java`, `TokenRateLimiter.java`, `Bucket4jConfig.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/access/TokenPermissions.java`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/config/SecurityConfig.java` (appChain: filter, CSRF skip; the filter is built inside `appChain` from injected beans)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/access/OrgAccessService.java` (token branch, `currentUserIdOrNull()`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/access/Membership.java` (javadoc: `userId` and `role` are null for token principals)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/runs/RunController.java` (`startRun` accepts token principals)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/projects/ProjectSpecController.java` (`saveSpec` accepts token principals)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/ApiTokenRepository.java` (add `touchLastUsed`)
- Modify: `backend/gradle/libs.versions.toml` and `backend/api-app/build.gradle.kts` (bucket4j core and lettuce)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/auth/TOK02BearerAuthIT.java` (same annotations and `RedisTestConfig`/`PostgresTestConfig` imports as `orgs/MembersControllerIT`, plus its nested `MockMvcBuilderCustomizer`), `backend/api-app/src/test/java/dev/emitkit/api/access/TokenPermissionsTest.java`, `backend/api-app/src/test/java/dev/emitkit/api/auth/TokenRateLimiterTest.java`, `backend/api-app/src/test/java/dev/emitkit/api/auth/AuditProbeController.java` (test tree, `@Hidden`)

## Interfaces

- **Consumes** (from [TOK-01](TOK-01-api-tokens-backend.md)):
  - Table `api_tokens` and `dev.emitkit.domain.ApiToken` (getters `getId()`, `getOrgId()`, `getTokenHash()`, `getPrefix()`, `getScopes()`, `getExpiresAt()`, `getRevokedAt()`, `getLastUsedAt()`).
  - `dev.emitkit.domain.ApiTokenRepository` with `findByPrefix(String)`.
  - `dev.emitkit.api.tokens.TokenScope` (`RUNS_TRIGGER`, `RUNS_READ`, `SPECS_READ`, `SPECS_WRITE`, `VERSIONS_READ`; `fromWire`, `wireName()`).
  - `dev.emitkit.api.tokens.TokenGenerator.hash(String)` (lowercase hex SHA-256).
  - `FeatureFlag.API_TOKENS`, `@RequiresFlag`.
  - From [AUD-01](AUD-01-audit-core.md): `AuditActorContext.open(AuditActorType.TOKEN, tokenId)` returns an `AutoCloseable`. The filter opens it around the rest of the chain, so every `@Audited` call made during a token request records `actor_type TOKEN`, `actor_id = token id`. AUD-01's resolver is not edited. (`TOK-01` depends on AUD-01, so it is merged before this ticket.)
  - From [FLAG-01](FLAG-01-feature-flags.md): `FeatureFlags.isEnabled(FeatureFlag.API_TOKENS, orgId)`.
  - Existing (real signatures): `ProjectAccess.require(projectId, Permission)` calls `OrgAccessService.require(project.getOrgId(), p)` and turns its `NOT_FOUND` into "project not found", so a token for another org gets 404 on project and run routes without more code. `RunService.create(projectId, RunTrigger, dryRun, @Nullable userId, @Nullable parentRunId)` and `SpecService.save(projectId, request, userId)` both pass `userId` through to a nullable column (`generation_runs.triggered_by_user_id`). The VCS client is built from `project.getCreatedBy()`, never from the caller, so a token needs no GitHub login.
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
| `runs:trigger` | `RUN_TRIGGER`, `PROJECT_VIEW` |
| `runs:read` | `RUN_VIEW`, `PROJECT_VIEW` |
| `specs:read` | `SPEC_VIEW`, `PROJECT_VIEW` |
| `specs:write` | `SPEC_EDIT`, `SPEC_VIEW`, `PROJECT_VIEW` |
| `versions:read` | `RUN_VIEW`, `PROJECT_VIEW` |

  Every scope also grants `PROJECT_VIEW` (a token must be able to address its project; `GET /api/v1/projects/{id}` needs it). `specs:write` also grants `SPEC_VIEW` (saving needs the current sha). No scope grants `ORG_VIEW`, `PROJECT_CREATE`, `PROJECT_DELETE`, `CONFIG_EDIT`, `RUN_CANCEL`, `RUN_RERUN`, `RUN_APPROVE` or `MEMBER_ROLE_EDIT`.

  - Token auth error responses (Problem Details, same JSON shape as `SecurityConfig`'s `UNAUTHENTICATED_BODY`: `type`, `title`, `status`, `detail`, `code`): malformed, unknown prefix, wrong secret, revoked or expired all give **401** `UNAUTHENTICATED` (one identical body for every cause; the response never says which). `API_TOKENS` off for the token's org gives **404** `NOT_FOUND` "Not found.". Path outside the allowlist gives **403** `FORBIDDEN`. Over the limit gives **429** `RATE_LIMITED` with `Retry-After: <seconds>` (integer, rounded up).
  - Order inside the filter: parse and authenticate (401) → flag (404) → rate limit (429) → path allowlist (403) → `touchLastUsed` → open the audit actor → `chain.doFilter`. A request that fails any step never reaches the controller and never falls back to session auth.
  - Token requests skip CSRF and create no HTTP session. `Set-Cookie: SESSION` is never sent on a token request.
  - `last_used_at` is written at most once per minute per token: `ApiTokenRepository.touchLastUsed(String id, Instant now, Instant threshold)` is `@Transactional @Modifying @Query("update ApiToken t set t.lastUsedAt = :now where t.id = :id and (t.lastUsedAt is null or t.lastUsedAt < :threshold)")`, called with `threshold = now - 1 minute`.
  - Rate limit: bucket4j with the Redis (Lettuce) proxy manager. Key `ratelimit:token:{tokenId}` (the token id, never the plaintext, prefix or IP). Capacity 60, greedy refill 60 tokens per 1 minute. When Redis fails the limiter fails open and logs a WARNING (same as `LintRateLimiter`).
  - Filter rule: an `Authorization` header whose first 10 characters equal `Bearer ek_` (scheme compared case-insensitively) is a token request. Any other `Bearer` value passes through untouched. A request that also carries a session cookie is still authenticated as the token (the token context replaces the session context for that request).
  - Path allowlist for token requests: `/api/v1/projects/**`, `/api/v1/runs/**`, `/api/v1/versions/**`, `/api/v1/publish-jobs/**`. Other paths give 403 `FORBIDDEN`. (`/api/v1/versions/**` and `/api/v1/publish-jobs/**` are routes PUB-09 adds; they are listed now so PUB-09 needs no change here.)
  - SSE: `/api/v1/runs/{runId}/logs/stream` completes through an ASYNC dispatch, and the session-less token context does not survive it. The filter therefore also runs on ASYNC dispatches (`shouldNotFilterAsyncDispatch()` returns `false`) and re-authenticates there without consuming a rate-limit token and without `touchLastUsed`.

## Tasks

### Task 1: Principal, scope mapping, OrgAccessService token branch

- [ ] **Step 1: Write the failing test**

```java
// TokenPermissionsTest (unit)
@Test void runsTrigger_grantsRunTriggerAndProjectView() {
  assertThat(TokenPermissions.of(Set.of(TokenScope.RUNS_TRIGGER)))
      .containsExactlyInAnyOrder(Permission.RUN_TRIGGER, Permission.PROJECT_VIEW);
}
@Test void runsRead_grantsRunViewAndProjectView() {
  assertThat(TokenPermissions.of(Set.of(TokenScope.RUNS_READ)))
      .containsExactlyInAnyOrder(Permission.RUN_VIEW, Permission.PROJECT_VIEW);
}
@Test void specsRead_grantsSpecViewAndProjectView() { }
@Test void specsWrite_grantsSpecEditSpecViewAndProjectView() { }
@Test void versionsRead_grantsRunViewAndProjectView() { }
@Test void everyScope_grantsProjectView() { }   // loops over TokenScope.values()
@Test void tokenNeverGrantsOrgOrMemberPermissions() {
  // all five scopes together: ORG_VIEW, MEMBER_ROLE_EDIT, CONFIG_EDIT, PROJECT_CREATE, PROJECT_DELETE, RUN_CANCEL, RUN_RERUN, RUN_APPROVE absent
}
// In TOK02BearerAuthIT, service level: seed two orgs; put a TokenAuthentication on SecurityContextHolder and call OrgAccessService directly
@Test void tokenForOwnOrg_requireGrantedPermission_returnsMembershipWithNullUser() { }
@Test void tokenForOtherOrg_returns404() {      // pinned name
  // token of orgA (runs:read): orgAccess.require(orgB, RUN_VIEW) -> AppException NOT_FOUND "organization not found"
}
@Test void missingScope_returns403() {          // pinned name
  // token of orgA with only runs:read: orgAccess.require(orgA, RUN_TRIGGER) -> AppException FORBIDDEN
}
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
// TOK02BearerAuthIT (MockMvc with a seeded token; the plaintext comes from TokenGenerator.generate() in the test and the row is saved through ApiTokenRepository).
// Flags: @Import(FlagTestSupport.class) and @Autowired FlagSwitch flags (FLAG-01); @BeforeEach flags.resetAll() then flags.set(FeatureFlag.API_TOKENS, true). FlagSwitch advances its mutable clock past the 30 s cache on every call, so a flip is seen at once. Declare no FeatureFlags bean of your own.
@Test void tokenForOtherOrg_projectAndRunRoutes_return404() {
  // orgA token (runs:read): GET /api/v1/projects/{projectInOrgB}/runs and GET /api/v1/runs/{runInOrgB} -> 404, body identical to a project / run id that does not exist
}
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
@Test void unknownStoredScope_isIgnored_notA500() { }   // row scopes ["runs:read","legacy:x"] -> authenticates with runs:read only
@Test void tokenFlagOff_returns404() { }   // flags.set(API_TOKENS, false): 404 NOT_FOUND from the filter, no controller call
@Test void tokenFlagOnForOtherOrgOnly_returns404() { }   // flags.set(API_TOKENS, false); flags.allowOrgs(API_TOKENS, orgB); token of orgA
@Test void invalidBearer_doesNotFallBackToSession() {
  // valid session cookie + "Bearer ek_" with a wrong secret -> 401 (the session is not used)
}
@Test void validBearer_withSessionCookie_actsAsTokenNotUser() {
  // session of an ADMIN of orgB + a token of orgA (runs:read): GET /api/v1/projects/{projectInOrgB}/runs -> 404
}
@Test void sessionRequest_withoutBearer_stillNeedsCsrf() {
  // POST /api/v1/projects/{id}/runs with a session and no X-XSRF-TOKEN -> 403 (CSRF skip is only for Bearer ek_)
}
@Test void tokenOutsideAllowlist_returns403() {
  // GET /api/v1/orgs/{orgId}/projects, /api/v1/me, /api/v1/lint (POST) -> 403 FORBIDDEN
}
@Test void errorBodies_doNotRevealWhichCheckFailed() {
  // wrongSecret, unknownPrefix, revoked and expired produce byte-identical bodies
}
@Test void filterRunsOncePerRequest() {
  // one valid request consumes exactly one rate-limit token (guards against a second registration of the filter as a servlet filter)
}
@Test void sseLogStream_withToken_completes() {
  // runs:read token, finished run: GET /api/v1/runs/{runId}/logs/stream -> 200 text/event-stream with the [DONE] event; the async dispatch is not rejected
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT'`

- [ ] **Step 3: Implement**

  - `TokenAuthenticator` (`@Component`): `Optional<TokenPrincipal> authenticate(String plaintext)`. Parse with `^ek_([0-9A-Za-z]{8})_([0-9A-Za-z]{32})$`. No match → empty. Load `findByPrefix(prefix)`. Compute `TokenGenerator.hash(plaintext)` once; for each candidate compare `MessageDigest.isEqual(computed.getBytes(US_ASCII), candidate.getTokenHash().getBytes(US_ASCII))` (constant-time; never `String.equals`). Reject a match when `revokedAt != null` or `expiresAt` is not after now. Return the first valid match as a `TokenPrincipal`, mapping `getScopes()` through `TokenScope.fromWire` and skipping (WARN with the token id) any stored value that is not a known scope, so a scope removed in a later release cannot turn into a 500; or empty. Do not log the plaintext or any part of it. Log only the token id on rejection, at DEBUG.
  - `BearerTokenFilter extends OncePerRequestFilter`:
    - `static boolean isTokenRequest(HttpServletRequest)`: the header starts with `Bearer ek_`.
    - When it is a token request: authenticate. On failure, write 401 Problem Details and stop the chain. On success run the steps in the order given in Interfaces. Set `TokenAuthentication` on a fresh `SecurityContext` (`SecurityContextHolder.setContext(...)`, replacing any session context) and never call `saveContext`, so no session is created. Wrap `chain.doFilter` in `try (var actor = AuditActorContext.open(AuditActorType.TOKEN, tokenId))` and `SecurityContextHolder.clearContext()` in `finally`.
    - Constructed in `SecurityConfig.appChain` as `new BearerTokenFilter(authenticator, rateLimiter, featureFlags)` from beans injected into the method. Do not declare it as a `@Bean` or `@Component`: Boot would also register it as a servlet filter and it would run twice.
    - Path allowlist for token requests. Only paths under `/api/v1/projects/`, `/api/v1/runs/`, `/api/v1/versions/` and `/api/v1/publish-jobs/` are open to tokens. Any other path returns **403** `FORBIDDEN` from the filter, before the chain. This keeps `/api/v1/me`, `/api/v1/orgs/**` and `/api/v1/tokens/**` (token management) away from token principals, and those endpoints would otherwise get a null session user.
  - `SecurityConfig.appChain`:
    - add `.addFilterBefore(bearerTokenFilter, AnonymousAuthenticationFilter.class)`. That is after `CsrfFilter`, `SecurityContextHolderFilter` and the OAuth2 filters, and before `ExceptionTranslationFilter` and `AuthorizationFilter`, so the token context is set before `anyRequest().authenticated()` is evaluated.
    - change `csrfCustomizer` to also call `.ignoringRequestMatchers(BearerTokenFilter::isTokenRequest)` (a `RequestMatcher` lambda). CSRF is skipped only for requests carrying `Bearer ek_`; such a request is either rejected by the filter or runs as the token.
    - the webhook and actuator chains are unchanged; CORS allowed headers stay `Content-Type, X-XSRF-TOKEN` (no `Authorization`), so a browser page on another origin cannot send a token request.
  - The flag check is in the filter: `featureFlags.isEnabled(FeatureFlag.API_TOKENS, principal.orgId())`. The v1 controllers on the allowlisted paths carry no `API_TOKENS` flag, so this is the only gate.
  - `BearerTokenFilter.shouldNotFilterAsyncDispatch()` returns `false` (see Interfaces, SSE).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): bearer token security filter and CSRF skip"`

### Task 3: last_used_at and per-token rate limit

- [ ] **Step 1: Write the failing test**

```java
@Test void lastUsedAt_updatedAtMostOncePerMinute() {
  // first request sets last_used_at; a second request right after leaves it unchanged; after the test sets last_used_at to now - 61 s in the DB, the next request updates it
}
@Test void sixtyFirstRequestInAMinute_returns429WithRetryAfter() {
  // 60 GETs → 200 each; the 61st → 429, code RATE_LIMITED, header Retry-After is an integer between 1 and 60
}
@Test void rateLimit_isPerToken() {
  // token A exhausted; token B in the same org still gets 200
}
@Test void rateLimitedRequest_doesNotWriteLastUsedAt() { }
// TokenRateLimiterTest (unit, Mockito ProxyManager)
@Test void backendFailure_failsOpen() { }   // the proxy manager throws -> tryConsume returns Optional.empty(), WARNING logged, no exception
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT'`

- [ ] **Step 3: Implement**

  - Add to `backend/gradle/libs.versions.toml`: `io.github.bucket4j:bucket4j_jdk17-core` and `io.github.bucket4j:bucket4j_jdk17-lettuce` (the artifact ids since 8.10; verify they resolve), both pinned to the same exact 8.x release at least two weeks old. Add both to `backend/api-app/build.gradle.kts` as `implementation`. `lettuce-core` is already in the catalog.
  - `Bucket4jConfig`: a `@Bean(destroyMethod = "shutdown") io.lettuce.core.RedisClient` built from Boot's `RedisConnectionDetails` (host, port, username, password; this also works with the test container's `@ServiceConnection`), and a `LettuceBasedProxyManager<byte[]>` over it with `ExpirationAfterWriteStrategy.basedOnTimeForRefillingBucketUpToMax(Duration.ofMinutes(2))`.
  - `TokenRateLimiter(ProxyManager<byte[]>)`: `Optional<Duration> tryConsume(String tokenId)`. Builds `BucketConfiguration` (one bandwidth: capacity 60, `refillGreedy(60, Duration.ofMinutes(1))`), key `ratelimit:token:{tokenId}` as UTF-8 bytes, `tryConsumeAndReturnRemaining(1)`. Returns the wait time when not consumed (`getNanosToWaitForRefill()`); the header is `max(1, ceil(nanos / 1e9))`. Catch any exception from the proxy manager, log a WARNING without the token, and return empty (fail open).
  - `ApiTokenRepository.touchLastUsed` as in Interfaces; `BearerTokenFilter` calls it after the rate and allowlist checks pass (not from `TokenAuthenticator`), skipped on ASYNC dispatch.
  - In `BearerTokenFilter`, after the flag check, call `tryConsume`. On a present wait time, write 429 Problem Details with the `Retry-After` header and stop the chain.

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
@Test void auditActorIsToken_forAuditedCallMadeWithToken() {
  // AuditProbeController (test tree): GET /api/v1/projects/{id}/audit-probe calls an @Audited(action = "test.probe", org = "#orgId") service method. With a token: audit_events row has actor_type TOKEN and actor_id = the token id. With a session user: USER. (AUD-02 puts run.trigger on the same mechanism.)
}
@Test void auditActorContext_isClosedAfterTokenRequest() {
  // after a token request, an @Audited call on the same test thread with no request context records SYSTEM, not TOKEN
}
@Test void tokenCannotReachUserOnlyEndpoints() {
  // GET /api/v1/me with Bearer → 403 (path outside the token allowlist); never 500
}
@Test void tokenCannotManageTokens() {
  // POST /api/v1/orgs/{orgId}/tokens and DELETE /api/v1/tokens/{tid} with Bearer → 403
}
@Test void specWriteWithSpecsWriteToken_doesNotNpe() {
  // PUT /api/v1/projects/{id}/spec with Bearer (specs:write), generate=false, VCS stubbed as in RUN05SaveAndGenerateIT → 200, never 500
}
@Test void specWriteWithGenerate_needsRunsTrigger() {
  // specs:write only, generate=true → 403; with runs:trigger too → 200 and runId set, triggered_by_user_id NULL
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT'`

- [ ] **Step 3: Implement**

  - `RunController.startRun`: replace `@CurrentUser EmitKitUser user` with no user parameter. Call `runs.create(id, RunTrigger.MANUAL, request.dryRun(), OrgAccessService.currentUserIdOrNull(), null)`. A session user still gets their id; a token gets null (`generation_runs.triggered_by_user_id` is already nullable, V3).
  - `ProjectSpecController.saveSpec`: same change, passing `OrgAccessService.currentUserIdOrNull()` to `specs.save(...)`. (`@CurrentUser` is `@AuthenticationPrincipal`, which injects `null` for a `TokenAuthentication`, so leaving it would NPE on `user.userId()`.)
  - `LintController` (`/api/v1/lint`) is outside the allowlist and is left unchanged; a token gets 403 from the filter.
  - `RunController.rerunRun` and `decideApproval` need no change: no token scope grants `RUN_RERUN` or `RUN_APPROVE`, and `runs.require(...)` throws 403 before `user.userId()` is read. `MeController`, `OrgController`, `ConfigService` (uses `currentUserId()` after `CONFIG_EDIT`) are unreachable with a token. Before merging, grep `currentUserId()` and `EmitKitUser` again and confirm each controller reachable under the allowlist is covered.
  - Add the test-tree `AuditProbeController` (`@Hidden @RestController`, route `/api/v1/projects/{id}/audit-probe`, which also satisfies the flag route check as `{id}` is a known variable) with a small `@Service` whose `@Transactional @Audited(action = "test.probe", org = "@auditScopes.orgOfProject(#projectId)")` method does nothing.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*TOK02BearerAuthIT' --tests '*RUN01RunsIT' --tests '*RUN05SaveAndGenerateIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): run trigger with API tokens, audited as TOKEN"`

---

## Done when

- [ ] All tasks above are committed on `ticket/tok-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `API_TOKENS` and on when the flag is on.
- [ ] `tokenForOtherOrg_returns404` and `missingScope_returns403` pass; `sessionRequest_withoutBearer_stillNeedsCsrf` and `invalidBearer_doesNotFallBackToSession` pass.
- [ ] PR description lists what this ticket **Produces** (`TokenAuthentication`, `TokenPrincipal`, `OrgAccessService.currentUserIdOrNull()`, the 401/429 behaviour) so E2E-02 can start.
