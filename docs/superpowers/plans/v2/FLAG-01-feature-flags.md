# FLAG-01 · Feature flag service

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give every v2 feature a table-backed on/off switch, global or per org, that controllers, worker steps, schedulers, consumers and the SPA all read the same way.

**Lane:** PLAT · **Depends on:** — · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/flag-01`

**Spec:** ov §5 (feature flags), v2 §1 exit criterion 1 · **Flag:** none (this ticket is the flag service. Every seeded flag starts off.)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/common/src/main/java/dev/emitkit/common/flags/FeatureFlag.java`
- Create: `backend/domain/src/main/resources/db/migration/V9__feature_flags.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/FeatureFlags.java` (plain class, JDBC, no entity)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/flags/RequiresFlag.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/flags/FlagOrgResolver.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/flags/RequiresFlagInterceptor.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/flags/RequiresFlagRouteCheck.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/flags/FeatureFlagWebConfig.java` (registers the interceptor and the `FeatureFlags` bean)
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/config/WorkerFlagsConfig.java` (the `FeatureFlags` bean for the worker)
- Create: `docs/runbooks/feature-flags.md`
- Create: `frontend/src/lib/features/flags.ts`, `queries.ts`, `useFeature.ts`, `Feature.tsx`, `index.ts`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/me/MeResponse.java` (adds `features`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/me/MeController.java` (reads `orgId`, fills `features`)
- Modify: `backend/api-app/src/main/resources/application.yml` (`spring.flyway.out-of-order: true`)
- Modify: `frontend/src/lib/api/queryKeys.ts` (adds `qk.features`)
- Modify: `frontend/src/test/msw/handlers/me.ts` (`defaultMe.features: []`)
- Modify: every `MeResponse` literal in frontend tests (`frontend/src/test/render.test.tsx`, `frontend/src/features/members/members.test.tsx`, `frontend/src/lib/auth/permissions.test.tsx`, `frontend/src/test/msw/handlers/org.ts` if it builds one): add `features: []`
- Regenerate: `frontend/openapi.json`, `frontend/src/lib/api/generated/schema.d.ts` (via `scripts/export-openapi.sh`)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/FeatureFlagsIT.java` (extends `PostgresIT`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/flags/FLAG01FlagsIT.java` and `FlagTestController.java` (test tree)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/flags/RequiresFlagRouteCheckTest.java`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/flags/FlagTestSupport.java` (shared by every later ticket's IT that needs a flag on; see Interfaces)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/WRK12WiringIT.java` (extend: one assertion)
- Test: `frontend/src/lib/features/useFeature.test.tsx`

## Interfaces

- **Consumes:** `AppException`, `ErrorCode.NOT_FOUND`, `ProblemDetailsAdvice` (renders the 404); Spring's auto-configured `JdbcClient` (as `RetentionJob` uses it); `useMe` / `Me` / `meQuery` from `frontend/src/lib/auth/session.ts`; `api` and `toAppError` from `frontend/src/lib/api`.

- **Produces (backend):**
  - `dev.emitkit.common.flags.FeatureFlag` (enum, `common`). Values, in this order:
    `MULTI_SPEC, SPEC_URL, API_TOKENS, INVITES, AUDIT_LOG, NOTIFICATIONS, IN_APP_FEED, SCHEDULES, PR_PREVIEWS, SDK_GO, SDK_CSHARP, SDK_KOTLIN, OUTPUT_POSTMAN, OUTPUT_MOCK, OUTPUT_REACT_QUERY, OUTPUT_DOCS_SITE, SDK_TESTS, TEMPLATE_OVERRIDES, DIRECT_PUBLISH, ANALYTICS, OPS_HEALTH`. The enum name is the flag key. No other key exists.
  - Table `feature_flags` (see Task 1 SQL): `key varchar(64) PK` with a CHECK listing the 21 names, `enabled boolean NOT NULL DEFAULT false`, `org_allowlist jsonb NULL` (a JSON array of org ids; a CHECK rejects anything that is not an array), `updated_at timestamptz NOT NULL DEFAULT now()`. One row per enum value, all `enabled = false`, `org_allowlist = NULL`.
  - `dev.emitkit.domain.FeatureFlags`. A plain class, **not** `@Service`: neither app component-scans `dev.emitkit.domain`, so each app declares it as a `@Bean` (api-app in `FeatureFlagWebConfig`, worker in `WorkerFlagsConfig`), built as `new FeatureFlags(jdbcClient, Clock.systemUTC())`. Inject it by type.
    ```java
    public FeatureFlags(JdbcClient jdbc, Clock clock);
    public boolean isEnabled(FeatureFlag flag, @Nullable String orgId);
    public Set<FeatureFlag> enabledFor(@Nullable String orgId);   // EnumSet; null org = global switch only
    ```
    Rule: `isEnabled = enabled || (orgId != null && org_allowlist contains orgId)`. A missing row is off. A row whose key is not an enum value is skipped (an older app running against a newer migration must not fail). The table is read with one query into an immutable snapshot, kept for **30 s**; the first call after that reloads it. If a reload throws, the exception propagates and the next call tries again.
  - **The org rule (applies everywhere).** The org passed to `isEnabled` is the org that **owns the resource** being acted on, which is the same org the code already resolves for its access check: `orgId` itself, or `project.getOrgId()` for anything under a project (spec source, run, version, schedule, publish job…). Code that has no org (platform admin pages, a user's own cross-org feed) passes `null`, which checks only the global switch.
  - **Non-controller code** (worker steps, `@Scheduled` jobs, `@RabbitListener` consumers, services called from them) calls `FeatureFlags.isEnabled(flag, orgId)` directly with the org of the project the message or row belongs to (load the project when the message carries only a `projectId` or `runId`). `@RequiresFlag` does not work there, and putting it on a non-controller method has no effect.
  - `@RequiresFlag(FeatureFlag value, boolean global = false)` (`dev.emitkit.api.flags`, runtime retention, target `TYPE` and `METHOD`; a method annotation replaces a class annotation). Enforced by `RequiresFlagInterceptor` on Spring MVC handlers under `/api/v1/**`. Off or missing → `AppException(ErrorCode.NOT_FOUND, <the route's not-found detail>)`: `organization not found` for `{orgId}`, the matching `ORG_QUERIES` entry's `notFound` otherwise; `Not found.` for global routes. Rendered as 404 Problem Details with `"code":"NOT_FOUND"`, so a missing row and a flag behind a foreign row look the same. The org comes from the route's path variables through `FlagOrgResolver`:
    1. `global = true` → org is `null` (global switch only). For routes with no org: `/admin/**`, `/me/notifications/**`.
    2. Else, a `{orgId}` variable wins: its value is the org.
    3. Else, the route must have exactly one variable that `FlagOrgResolver` knows. FLAG-01 knows these:

       | Path variable | Resource | Org query |
       |---|---|---|
       | `{id}` | project (in v1 and v2, `{id}` is only ever a project id) | `SELECT org_id FROM projects WHERE id = ?` |
       | `{projectId}` | project | same |
       | `{runId}` | run | `generation_runs` join `projects` |
       | `{vid}` | SDK version | `sdk_versions` join `projects` |
       | `{sid}` | spec source | `spec_sources` join `projects` (table from SRC-01; no route uses `{sid}` before SRC-01 merges, so the query never runs earlier) |

       A ticket that adds a flagged route keyed by another variable adds one `Map.entry(...)` line to `FlagOrgResolver.ORG_QUERIES` (for example `tid` → `api_tokens` with detail `token not found`, `jid` → `publish_jobs` with `publish job not found`, each as one `Map.entry(variable, new OrgQuery(sql, notFound))`; `Map.ofEntries` has no size limit, unlike `Map.of`). A known variable whose row is missing gives the entry's `notFound` detail, the same as the flag being off. The ticket's own controller or service must throw that same detail for a missing or foreign row.
    4. `RequiresFlagRouteCheck` runs at startup and **fails the context** (`IllegalStateException` listing every bad route) when a `@RequiresFlag` route is outside `/api/v1/**` (the interceptor runs only there), whatever `global` says, or when a `global = false` route has neither `{orgId}` nor exactly one known variable. A forgotten resolver entry therefore fails that ticket's own ITs, never production.
  - `GET /api/v1/me?orgId={orgId}` (`orgId` optional). `MeResponse` gains one last field:
    `"features": ["ANALYTICS", ...]` (array of `FeatureFlag` names, sorted by enum ordinal, `[]` when none are on).
    - Without `orgId`, or when `orgId` is not one of the caller's memberships: `enabledFor(null)`. A non-member never learns an org's allowlist.
    - With a membership `orgId`: `enabledFor(orgId)`.
    - The OpenAPI component `FeatureFlag` is an enum of the 21 names (`ModelResolver.enumsAsRef` is already on in `OpenApiConfig`).

  - **Test support for later tickets** (`api-app` test tree, `dev.emitkit.api.flags.FlagTestSupport`, a `@TestConfiguration`). An IT that needs a flag on adds `@Import(FlagTestSupport.class)` and `@Autowired FlagSwitch flags;`. It declares a `MutableClock`, a `@Primary` bean `testFeatureFlags` (`new FeatureFlags(jdbc, clock)`; the name differs from `featureFlags` because bean overriding is off) and a `FlagSwitch` bean:
    ```java
    public void set(FeatureFlag flag, boolean enabled);          // UPDATE feature_flags SET enabled = ?, org_allowlist = NULL, updated_at = now() WHERE key = ?; then clock.advance(31 s)
    public void allowOrgs(FeatureFlag flag, String... orgIds);   // enabled = false, org_allowlist = the ids as a JSON array; then advance 31 s
    public void resetAll();                                       // every row enabled = false, org_allowlist = NULL; then advance 31 s. Call it in @BeforeEach.
    ```
    Flag rows are shared state in the test database, so call `resetAll()` first in each test class.
- **Produces (frontend)** in `frontend/src/lib/features/`:
  - `export type FeatureFlag = components["schemas"]["FeatureFlag"];` (`flags.ts`).
  - `export type FeatureStatus = "pending" | "on" | "off";`
  - `export function featuresQueryOptions(orgId: string)` (`queries.ts`, a TanStack `queryOptions({ queryKey: qk.features(orgId), queryFn })`; the queryFn calls `GET /me?orgId={orgId}` and returns `FeatureFlag[]`). **Route guards use this** in `beforeLoad`, because hooks cannot run there:
    ```ts
    beforeLoad: async ({ context, params }) => {
      const features = await context.queryClient.ensureQueryData(featuresQueryOptions(params.orgId));
      if (!features.includes("ANALYTICS")) throw notFound();
    },
    ```
    ANL-04 and any other org-scoped route guard must call this instead of defining their own query. For a global flag (`OPS_HEALTH`, `IN_APP_FEED`) a guard reads `meQuery` and checks `me.features`.
  - `export function useFeatureStatus(flag: FeatureFlag, orgId?: string): FeatureStatus` (`useFeature.ts`). `orgId` undefined → reads `useMe().data?.features`. `orgId` given → `useQuery(featuresQueryOptions(orgId))`. `"pending"` while loading, `"off"` on error.
  - `export function useFeature(flag: FeatureFlag, orgId?: string): boolean` → `useFeatureStatus(...) === "on"`. Use it to hide links and controls.
  - `export function Feature({ flag, orgId, fallback = null, children }: { flag: FeatureFlag; orgId?: string; fallback?: ReactNode; children: ReactNode }): ReactNode` (`Feature.tsx`). Children when on, `fallback` otherwise (also while pending).
  - **Page gates** (a whole route behind a flag) use `useFeatureStatus`: `"pending"` → the page's loading skeleton; `"off"` → the not-available behaviour the page's ticket names; `"on"` → the page. Never redirect on `useFeature(...) === false`, because that is also true while loading.
  - **Which org to pass:** on any page under `/orgs/$orgId` pass that `orgId`; under `/projects/$id` and `/runs/$runId` pass the project's `orgId` (`ProjectDetail.orgId`). Omit it only for flags that have no org (`OPS_HEALTH`, `IN_APP_FEED`).
  - `index.ts` re-exports `FeatureFlag`, `FeatureStatus`, `featuresQueryOptions`, `useFeatureStatus`, `useFeature`, `Feature`.
  - `qk.features(orgId: string) = ["me", "features", orgId]`. It sits under `qk.me` (`["me"]`), so invalidating `qk.me` refreshes it too.

## Tasks

### Task 1: Flag table, enum and FeatureFlags service

- [ ] **Step 1: Write the failing test**

`backend/domain/src/test/java/dev/emitkit/domain/FeatureFlagsIT.java` extends `PostgresIT` (real Flyway migrations). Build the service by hand: `new FeatureFlags(jdbcClient, clock)` with `@Autowired JdbcClient` (if the `@DataJpaTest` slice does not auto-configure it, use `JdbcClient.create(dataSource)`; every test runs in the slice's rolled-back transaction, which also undoes the `ALTER TABLE` below) and a mutable test clock (a small `Clock` subclass with `advance(Duration)`). Flip rows with `jdbcClient.sql("UPDATE feature_flags SET ...")`.

```java
@Test void seededFlags_oneRowPerEnumValue_allOff() { }    // SELECT key, enabled, org_allowlist: 21 rows, keys == FeatureFlag names, all false/null
@Test void globalOn_enabledForAnyOrgAndForNull() { }      // enabled=true on ANALYTICS: isEnabled(ANALYTICS,"01ORG_A") and (ANALYTICS,null) true
@Test void orgAllowlisted_enabledOnlyForThatOrg() { }     // allowlist ["01ORG_A"]: ("01ORG_A") true, ("01ORG_B") false, (null) false
@Test void enabledFor_nullOrg_returnsGlobalOnly() { }     // ANALYTICS on, AUDIT_LOG allowlisted: enabledFor(null) == {ANALYTICS}; enabledFor("01ORG_A") == {AUDIT_LOG, ANALYTICS}
@Test void noRow_isOff() { }                               // DELETE the SCHEDULES row: isEnabled(SCHEDULES, null) false
@Test void unknownKeyRow_isSkipped() { }                   // ALTER TABLE ... DROP CONSTRAINT feature_flags_key_check; INSERT key 'FUTURE_FLAG' enabled=true; enabledFor(null) loads without error
@Test void allowlistNotAnArray_rejectedByCheck() { }       // UPDATE ... SET org_allowlist = '{"a":1}' -> DataIntegrityViolationException
@Test void cacheRefreshesAfter30Seconds() { }              // read, flip row, t+29s still old value, t+30s new value
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.FeatureFlagsIT'`

- [ ] **Step 3: Implement**

1. `FeatureFlag.java`: `public enum FeatureFlag { ...21 values... }`, Javadoc: the name is the key in `feature_flags.key`; a new flag needs a new migration that widens the CHECK and inserts its row.
2. `V9__feature_flags.sql`:
   ```sql
   CREATE TABLE feature_flags (
       key           varchar(64) PRIMARY KEY CONSTRAINT feature_flags_key_check
                       CHECK (key IN ('MULTI_SPEC', 'SPEC_URL', ... , 'OPS_HEALTH')),
       enabled       boolean     NOT NULL DEFAULT false,
       org_allowlist jsonb       CONSTRAINT feature_flags_allowlist_check
                       CHECK (org_allowlist IS NULL OR jsonb_typeof(org_allowlist) = 'array'),
       updated_at    timestamptz NOT NULL DEFAULT now()
   );
   INSERT INTO feature_flags (key) VALUES ('MULTI_SPEC'), ('SPEC_URL'), ... , ('OPS_HEALTH');
   ```
   Both lists hold the 21 names in enum order.
3. `FeatureFlags` (domain, no Spring stereotype). One query loads the snapshot:
   ```sql
   SELECT f.key, f.enabled, a.org_id
   FROM feature_flags f
   LEFT JOIN LATERAL jsonb_array_elements_text(f.org_allowlist) AS a(org_id) ON true
   ```
   Build `record Snapshot(Set<FeatureFlag> global, Map<FeatureFlag, Set<String>> allowlists, Instant loadedAt)`; skip keys that `FeatureFlag.valueOf` rejects. Keep it in a `volatile` field; reload when `snapshot == null || !clock.instant().isBefore(loadedAt.plus(TTL))`, inside a `synchronized` method that re-checks first. `static final Duration TTL = Duration.ofSeconds(30)`.
4. `docs/runbooks/feature-flags.md`: turn a flag on (`UPDATE feature_flags SET enabled = true, updated_at = now() WHERE key = 'X';`), allow one org (`UPDATE feature_flags SET org_allowlist = '["<orgId>"]'::jsonb, updated_at = now() WHERE key = 'X';`), turn off, the 30 s delay, the org rule from Interfaces, and that a new flag needs a migration.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.FeatureFlagsIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): feature flag table and FeatureFlags service"`

### Task 2: @RequiresFlag guard, org resolution and the startup route check

- [ ] **Step 1: Write the failing test**

`backend/api-app/src/test/java/dev/emitkit/api/flags/FlagTestController.java` (test tree, `@Hidden @RestController`, like `dev.emitkit.api.TestController`, so it stays out of the OpenAPI document). It is scanned into every api-app test context, so every route on it must pass the startup check:

```java
@RestController @Hidden @RequiresFlag(FeatureFlag.ANALYTICS)
class FlagTestController {
  @GetMapping("/api/v1/test/flags/orgs/{orgId}") String org(@PathVariable String orgId) { return "ok"; }
  @GetMapping("/api/v1/test/flags/projects/{id}") String project(@PathVariable String id) { return "ok"; }
  @GetMapping("/api/v1/test/flags/runs/{runId}") String run(@PathVariable String runId) { return "ok"; }
  @RequiresFlag(value = FeatureFlag.OPS_HEALTH, global = true)
  @GetMapping("/api/v1/test/flags/global") String global() { return "ok"; }   // method wins over class
}
```

`FLAG01FlagsIT.java`: `@SpringBootTest` + `@AutoConfigureMockMvc`, with the same properties, `@Import({RedisTestConfig.class, PostgresTestConfig.class})` and nested `MockMvcBuilderCustomizer` (`springSecurity()`) as `MembersControllerIT`; sign in with the same `signedInAs(user)` helper (an `authentication(OAuth2AuthenticationToken)` post-processor). Seed orgs `A`, `B` and `C`, a project in `A`, and a run of that project; the caller is a member of `A` and `B` only. The class imports `FlagTestSupport` and flips flags with `FlagSwitch` (`set`, `allowOrgs`, `resetAll` in `@BeforeEach`); the 30 s cache never hides a flip, because each call advances the mutable clock 31 s. Write `FlagTestSupport` first (Step 3 of this task); the other tests in this class are written against it.

```java
@Test void flagOff_returns404NotFoundProblem() { }        // GET /api/v1/test/flags/orgs/{A}: 404, $.code "NOT_FOUND", $.detail "organization not found"
@Test void flagOn_passesThrough() { }                     // ANALYTICS enabled: 200
@Test void orgRoute_allowlistUsesPathOrgId() { }          // allowlist [A]: /orgs/{A} 200, /orgs/{B} 404
@Test void projectRoute_resolvesOrgFromProject() { }      // allowlist [A]: /projects/{projectInA} 200; allowlist [B]: 404
@Test void runRoute_resolvesOrgFromRunsProject() { }      // allowlist [A]: /runs/{runInA} 200
@Test void unknownResourceId_returns404() { }             // ANALYTICS enabled globally: /projects/01NOPE -> 404 (missing row), not 200
@Test void globalRoute_ignoresAllowlist() { }             // OPS_HEALTH allowlist [A], not enabled: /global 404; enabled: 200
@Test void me_withoutOrgId_returnsGlobalFlagsOnly() { }   // ANALYTICS on, AUDIT_LOG allowlisted [A]: GET /api/v1/me -> $.features == ["ANALYTICS"]
@Test void me_withMemberOrgId_includesAllowlisted() { }   // GET /api/v1/me?orgId={A} -> ["AUDIT_LOG","ANALYTICS"] (ordinal order)
@Test void me_withNonMemberOrgId_returnsGlobalOnly() { }  // org C (caller not a member) allowlisted for AUDIT_LOG: ?orgId={C} -> ["ANALYTICS"]
@Test void me_allFlagsOff_featuresIsEmptyArray() { }      // $.features == []
```

`RequiresFlagRouteCheckTest.java` (plain unit test of the static check; patterns as strings):

```java
@Test void orgIdRoute_ok() { }                 // problems(flag(false), Set.of("/api/v1/orgs/{orgId}/x/{cid}")) is empty
@Test void singleKnownVariable_ok() { }        // "/api/v1/spec-sources/{sid}/schedule" empty
@Test void unknownVariable_reported() { }      // "/api/v1/tokens/{tid}" -> one problem naming the pattern and "tid"
@Test void noVariable_reported() { }           // "/api/v1/schedules/preview" -> one problem
@Test void twoKnownVariablesWithoutOrgId_reported() { }  // "/api/v1/projects/{id}/runs/{runId}" -> one problem
@Test void globalRoute_neverReported() { }     // flag(true) + "/api/v1/admin/dlq/{queue}" -> empty
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.flags.*'`

- [ ] **Step 3: Implement**

1. `RequiresFlag`: `@Retention(RUNTIME) @Target({TYPE, METHOD}) @Documented public @interface RequiresFlag { FeatureFlag value(); boolean global() default false; }`.
2. `FlagOrgResolver` (`@Component`, takes `JdbcClient`):
   ```java
   /** The SQL that returns a resource's owning org id, and the 404 detail its own controller or service throws for a missing or foreign row. */
   record OrgQuery(String sql, String notFound) {}
   static final String ORG_NOT_FOUND = "organization not found";   // the detail for {orgId} routes
   /** Path variable -> how to find its org. A ticket that adds a variable adds one entry whose notFound is exactly what its own controller or service throws for a missing or foreign row, so the two bodies cannot be told apart. */
   static final Map<String, OrgQuery> ORG_QUERIES = Map.ofEntries(   // one entry per line: later tickets add a line
       Map.entry("id", new OrgQuery("SELECT org_id FROM projects WHERE id = ?", "project not found")),
       Map.entry("projectId", new OrgQuery("SELECT org_id FROM projects WHERE id = ?", "project not found")),
       Map.entry("runId", new OrgQuery("SELECT p.org_id FROM generation_runs r JOIN projects p ON p.id = r.project_id WHERE r.id = ?", "run not found")),
       Map.entry("vid", new OrgQuery("SELECT p.org_id FROM sdk_versions v JOIN projects p ON p.id = v.project_id WHERE v.id = ?", "version not found")),
       Map.entry("sid", new OrgQuery("SELECT p.org_id FROM spec_sources s JOIN projects p ON p.id = s.project_id WHERE s.id = ?", "spec source not found")));
   static boolean knows(String variable) { return "orgId".equals(variable) || ORG_QUERIES.containsKey(variable); }
   /** The route's owning org (empty when the row is missing) and the not-found detail for the route. */
   record Resolution(Optional<String> org, String notFound) {}
   Optional<Resolution> resolve(Map<String, String> pathVariables)   // empty when the route has no known variable (fail closed)
   ```
   `resolve`: `orgId` present → `Resolution(Optional.of(value), ORG_NOT_FOUND)` (no query). Else the single known variable → `Resolution(jdbc.sql(sql).param(value).query(String.class).optional(), notFound)`.
3. `RequiresFlagInterceptor implements HandlerInterceptor` (`@Component`, takes `FeatureFlags`, `FlagOrgResolver`). `preHandle`: skip unless `handler instanceof HandlerMethod`; annotation = `AnnotatedElementUtils.findMergedAnnotation(method)` else on `getBeanType()`; none → `true`. `global` → `!flags.isEnabled(value, null)` → throw `new AppException(ErrorCode.NOT_FOUND, "Not found.")`. Else read `HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE` (`Map<String, String>`), `route = resolver.resolve(vars)` (empty → `"Not found."`). When the org is empty (row missing) or `!flags.isEnabled(value, org)`, throw `new AppException(ErrorCode.NOT_FOUND, route.notFound())`. Exceptions from `preHandle` reach `ProblemDetailsAdvice`, so the body is Problem Details.
4. `RequiresFlagRouteCheck` (`@Component implements SmartInitializingSingleton`, takes `ApplicationContext`). In `afterSingletonsInstantiated`, for every `RequestMappingHandlerMapping` bean and every handler method with an effective `@RequiresFlag`, collect `info.getPatternValues()`; call `static List<String> problems(RequiresFlag flag, Set<String> patterns)`; throw `IllegalStateException` with all problems joined when any exist. `problems`: any pattern that does not start with `/api/v1/` is a problem whatever `global` says: `"@RequiresFlag route <pattern> is outside /api/v1/** where the flag interceptor runs"`. For `global = false`, a pattern is fine when its variables (regex `\{\*?(\w+)[^}]*\}`) contain `orgId`, or contain exactly one name `FlagOrgResolver.knows`. Message: `"@RequiresFlag route <pattern> has no org: add {orgId}, add its variable to FlagOrgResolver.ORG_QUERIES, or set global = true"`.
5. `FeatureFlagWebConfig implements WebMvcConfigurer` (`@Configuration(proxyBeanMethods = false)`): `@Bean FeatureFlags featureFlags(JdbcClient jdbc)`; `addInterceptors`: `registry.addInterceptor(interceptor).addPathPatterns("/api/v1/**")`. Take the interceptor through an `ObjectProvider` (or a `@Lazy` parameter) so the bean it needs is not built inside the MVC config cycle.
6. `FlagTestSupport` (test tree), as in Interfaces.
7. `WorkerFlagsConfig` (`@Configuration(proxyBeanMethods = false)`, worker `config` package): `@Bean FeatureFlags featureFlags(JdbcClient jdbc) { return new FeatureFlags(jdbc, Clock.systemUTC()); }`. In `WRK12WiringIT` add `@Test void featureFlags_wiredAndAllOff()`: `context.getBean(FeatureFlags.class).enabledFor(null)` is empty.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.flags.*' :worker-app:test --tests 'dev.emitkit.worker.WRK12WiringIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): @RequiresFlag guard with org resolution and startup route check"`

### Task 3: Flags on /me, Flyway out-of-order, OpenAPI

The `me_*` tests in `FLAG01FlagsIT` cover this task; they fail until it lands.

- [ ] **Step 1: Write the failing test**: the four `me_*` tests above, plus the `OpenApiSnapshotTest` mismatch once `features` exists.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.flags.FLAG01FlagsIT'`

- [ ] **Step 3: Implement**

1. `MeResponse`: add the last component `@Schema(requiredMode = REQUIRED) List<FeatureFlag> features`.
2. `MeController`: inject `FeatureFlags`. `me(@CurrentUser EmitKitUser principal, @RequestParam(name = "orgId", required = false) @Nullable String orgId)`. `scope = orgId` when some membership has that org id, else `null`. Pass `flags.enabledFor(scope).stream().sorted().toList()`.
3. `api-app/src/main/resources/application.yml`: under `spring:` add `flyway: out-of-order: true`, commented: reserved v2 migration versions may merge in any order (README › Migration numbers). The worker never migrates, so it needs nothing.
4. Run `scripts/export-openapi.sh`; commit `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts`.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.flags.FLAG01FlagsIT' --tests 'dev.emitkit.api.OpenApiSnapshotTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): expose enabled flags on /me and enable out-of-order migrations"`

### Task 4: Frontend useFeature, useFeatureStatus and Feature gate

- [ ] **Step 1: Write the failing test**

`frontend/src/lib/features/useFeature.test.tsx` (Vitest + Testing Library + MSW; `renderWithProviders` from `@/test/render` seeds `me`; `server.use(...)` for the org-scoped case). A `Probe` renders `useFeatureStatus(flag, orgId)` as text.

```ts
it("global: on when the flag is in me.features", () => { });     // me: { ...defaultMe, features: ["ANALYTICS"] } -> "on"
it("global: pending while /me is loading", () => { });           // no me seeded, /me handler never resolves -> "pending"
it("global: off when the flag is absent", () => { });
it("orgScoped: reads GET /me?orgId= and ignores the global list", async () => { });
// MSW /api/v1/me returns features ["ANALYTICS"] only when searchParams.get("orgId") === "org1"; global me has [].
// ("ANALYTICS","org1") -> "on"; ("ANALYTICS","org2") -> "off"
it("orgScoped: off when the request fails", async () => { });   // 500 -> "off"
it("featuresQueryOptions: ensureQueryData returns the org's flags and caches them under qk.features(orgId)", async () => { }); // MSW returns ["AUDIT_LOG"] for ?orgId=org1; after the call queryClient.getQueryData(qk.features("org1")) equals it
it("Feature renders fallback when off and while pending", () => { }); // <Feature flag="AUDIT_LOG" fallback={<p>off</p>}>on</Feature> -> "off"
it("Feature renders children when on", () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

Run (from `frontend/`, Node 22): `pnpm vitest run src/lib/features/useFeature.test.tsx`

- [ ] **Step 3: Implement**

1. `flags.ts`: the `FeatureFlag` and `FeatureStatus` types.
2. `queryKeys.ts`: `features: (orgId: string) => ["me", "features", orgId],` next to `me`.
3. `queries.ts`:
   ```ts
   export const featuresQueryOptions = (orgId: string) =>
     queryOptions({
       queryKey: qk.features(orgId),
       queryFn: async (): Promise<FeatureFlag[]> => {
         const { data, error, response } = await api.GET("/me", { params: { query: { orgId } } });
         if (!response.ok) throw toAppError(response, error);
         return (data as Me).features;
       },
     });
   ```
   `useFeature.ts`:
   ```ts
   export function useFeatureStatus(flag: FeatureFlag, orgId?: string): FeatureStatus {
     const global = useMe();
     const scoped = useQuery({ ...featuresQueryOptions(orgId ?? ""), enabled: orgId !== undefined });
     const q = orgId === undefined ? global : scoped;
     if (q.isPending) return "pending";
     if (q.isError) return "off";
     const list = orgId === undefined ? global.data?.features : scoped.data;
     return list?.includes(flag) ? "on" : "off";
   }
   export const useFeature = (flag: FeatureFlag, orgId?: string) => useFeatureStatus(flag, orgId) === "on";
   ```
4. `Feature.tsx`: `return useFeature(flag, orgId) ? children : fallback;`
5. `index.ts`: re-export (including `featuresQueryOptions`).
6. Add `features: []` to `defaultMe` in `frontend/src/test/msw/handlers/me.ts` and to each `MeResponse` literal in the test files listed under Files. Run `pnpm tsc --noEmit` to find any missed literal.

- [ ] **Step 4: Run it — expect PASS**

Run (from `frontend/`): `pnpm vitest run src/lib/features src/lib/auth src/features/members src/test` then `pnpm tsc --noEmit`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): useFeature, useFeatureStatus and Feature gate"`

---

## Done when

- [ ] All tasks above are committed on `ticket/flag-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] Every seeded flag is off, so `GET /api/v1/me` returns `"features": []` for every user and every flagged route answers 404.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the `FeatureFlag` values, `FeatureFlags.isEnabled` / `enabledFor` and the org rule, `@RequiresFlag(value, global)`, the `FlagOrgResolver` variable table and how to extend it, `/me?orgId=` with `features`, `useFeatureStatus` / `useFeature(flag, orgId?)` and `<Feature flag orgId? fallback?>`.
