# FLAG-01 · Feature flag service

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give every v2 feature a table-backed on/off switch that the API, the worker and the SPA all read the same way.

**Lane:** PLAT · **Depends on:** — · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/flag-01`

**Spec:** ov §5 (feature flags), v2 §1 exit criterion 1 · **Flag:** none (this ticket is the flag service. Every seeded flag starts off.)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/common/src/main/java/dev/emitkit/common/flags/FeatureFlag.java`
- Create: `backend/domain/src/main/resources/db/migration/V9__feature_flags.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/FeatureFlagEntity.java`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/FeatureFlagRepository.java`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/FeatureFlags.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/flags/RequiresFlag.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/flags/RequiresFlagInterceptor.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/flags/FeatureFlagWebConfig.java`
- Create: `docs/runbooks/feature-flags.md`
- Create: `frontend/src/lib/features/flags.ts`, `frontend/src/lib/features/useFeature.ts`, `frontend/src/lib/features/Feature.tsx`, `frontend/src/lib/features/index.ts`
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/me/MeResponse.java` (adds `features`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/me/MeController.java` (reads `orgId`, fills `features`)
- Modify: `backend/api-app/src/main/resources/application.yml` (`spring.flyway.out-of-order: true`)
- Modify: `frontend/src/lib/api/queryKeys.ts` (adds `qk.features`)
- Modify: `frontend/src/test/msw/handlers/me.ts` (`defaultMe.features: []`)
- Modify: every `MeResponse` literal in frontend tests (`frontend/src/test/render.test.tsx`, `frontend/src/features/members/members.test.tsx`, `frontend/src/lib/auth/permissions.test.tsx`): add `features: []`
- Regenerate: `frontend/openapi.json`, `frontend/src/lib/api/generated/schema.d.ts` (via `scripts/export-openapi.sh`)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/FeatureFlagsIT.java`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/flags/RequiresFlagIT.java`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/me/MeFeaturesIT.java`
- Test: `frontend/src/lib/features/useFeature.test.tsx`

## Interfaces

- **Produces (backend):**
  - `dev.emitkit.common.flags.FeatureFlag` (enum, `common` module). Values, in this order:
    `MULTI_SPEC, SPEC_URL, API_TOKENS, INVITES, AUDIT_LOG, NOTIFICATIONS, IN_APP_FEED, SCHEDULES, PR_PREVIEWS, SDK_GO, SDK_CSHARP, SDK_KOTLIN, OUTPUT_POSTMAN, OUTPUT_MOCK, OUTPUT_REACT_QUERY, OUTPUT_DOCS_SITE, SDK_TESTS, TEMPLATE_OVERRIDES, DIRECT_PUBLISH, ANALYTICS, OPS_HEALTH`. The enum name is the flag key. No other key exists.
  - Table `feature_flags(key varchar(64) PK CHECK key IN (<the 21 names>), enabled boolean NOT NULL DEFAULT false, org_allowlist jsonb NULL, updated_at timestamptz NOT NULL DEFAULT now())`. Migration seeds one row per enum value with `enabled = false`, `org_allowlist = NULL`.
  - `dev.emitkit.domain.FeatureFlags` (`@Service`, usable from api-app and worker-app):
    ```java
    public boolean isEnabled(FeatureFlag flag, @Nullable String orgId);
    public Set<FeatureFlag> enabledFor(@Nullable String orgId);   // EnumSet; orgId null = global only
    ```
    Rule: `isEnabled = row.enabled || (orgId != null && row.orgAllowlist contains orgId)`. A flag with no row returns false. The rows are cached in memory for 30 s; the cache reloads from the table after that. Clock is injected (`java.time.Clock` bean) so tests can move time.
  - `@RequiresFlag(FeatureFlag value)` (`dev.emitkit.api.flags`, runtime retention, target `TYPE` and `METHOD`). It is enforced by `RequiresFlagInterceptor` on Spring MVC handler methods only. A method annotation wins over a class annotation. The org is the value of the `{orgId}` path variable when the route has one. Otherwise the check is global only, so a route without `{orgId}` checks just the global switch. Off → `AppException(ErrorCode.NOT_FOUND)`, rendered as 404 Problem Details with `"code":"NOT_FOUND"` and detail `Not found.`.
  - Worker code and service code call `FeatureFlags.isEnabled(flag, orgId)` directly. `@RequiresFlag` is not supported on service methods.
  - `GET /api/v1/me?orgId={orgId}` (`orgId` optional). Response adds one field to `MeResponse`:
    `"features": ["ANALYTICS", ...]` (JSON array of `FeatureFlag` names, sorted by enum ordinal, `[]` when none are on).
    - Without `orgId`, or when `orgId` is not one of the caller's memberships: `features` is the global set, `enabledFor(null)`. A non-member never learns about an org's allowlist.
    - With a membership `orgId`: `enabledFor(orgId)`.
    - The OpenAPI component `FeatureFlag` is an enum of the 21 names.
- **Produces (frontend)** in `frontend/src/lib/features/`:
  - `export type FeatureFlag = components["schemas"]["FeatureFlag"];` (`flags.ts`, generated type, so no hand list).
  - `export function useFeature(flag: FeatureFlag, orgId?: string): boolean` (`useFeature.ts`). `orgId` undefined → reads `useMe().data?.features` (the `meQuery` that already exists in `lib/auth/session.ts`). `orgId` given → `useQuery` on `qk.features(orgId)` which calls `GET /me?orgId=`. Returns `false` while loading or on error.
  - `export function Feature({ flag, orgId, fallback = null, children }: { flag: FeatureFlag; orgId?: string; fallback?: ReactNode; children: ReactNode }): ReactNode` (`Feature.tsx`). Renders `children` when on, otherwise `fallback`.
  - `index.ts` re-exports `FeatureFlag`, `useFeature`, `Feature`.
  - `qk.features(orgId: string) = ["me", "features", orgId]` in `queryKeys.ts`. It sits under `["me"]`, so invalidating `qk.me` also refreshes it.

## Tasks

### Task 1: Flag table, enum and FeatureFlags service

- [ ] **Step 1: Write the failing test**

`backend/domain/src/test/java/dev/emitkit/domain/FeatureFlagsIT.java` (Testcontainers Postgres, same base as the other domain ITs):

```java
@Test void seededFlags_startOff() { }            // every FeatureFlag value has a row, enabled=false, org_allowlist null
@Test void globalOn_enabledForAnyOrgAndForNull() { }
@Test void orgAllowlisted_enabledOnlyForThatOrg() { }   // enabled=false, allowlist ["01ORG_A"]: isEnabled(F,"01ORG_A") true, isEnabled(F,"01ORG_B") false, isEnabled(F,null) false
@Test void enabledFor_nullOrg_returnsGlobalOnly() { }
@Test void noRow_returnsFalse() { }             // delete the row, isEnabled is false
@Test void cacheRefreshesAfter30Seconds() { }   // flip row via repository, read at t+29s still old value, at t+31s new value (injected Clock)
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.FeatureFlagsIT'`

- [ ] **Step 3: Implement**

1. `common/.../flags/FeatureFlag.java`: `public enum FeatureFlag { ...21 values... }` with a Javadoc saying the name is the flag key stored in `feature_flags.key`.
2. `V9__feature_flags.sql`:
   ```sql
   CREATE TABLE feature_flags (
       key           varchar(64) PRIMARY KEY CONSTRAINT feature_flags_key_check
                       CHECK (key IN ('MULTI_SPEC', 'SPEC_URL', ... 'OPS_HEALTH')),
       enabled       boolean NOT NULL DEFAULT false,
       org_allowlist jsonb,
       updated_at    timestamptz NOT NULL DEFAULT now()
   );
   INSERT INTO feature_flags (key) VALUES ('MULTI_SPEC'), ('SPEC_URL'), ... ('OPS_HEALTH');
   ```
   The CHECK list is the 21 names, the same order as the enum. A new flag needs a new migration that widens the CHECK.
3. `FeatureFlagEntity` (`@Entity @Table(name = "feature_flags")`, not a `BaseEntity` because the key is not a ULID): `@Id @Enumerated(EnumType.STRING) @Column(name = "key", length = 64) FeatureFlag key;`, `boolean enabled`, `@JdbcTypeCode(SqlTypes.JSON) @Column(name = "org_allowlist") List<String> orgAllowlist` (nullable), `Instant updatedAt` (`@Column(name = "updated_at")`). JPA no-arg constructor is `protected`. Getters only, plus `setEnabled` and `setOrgAllowlist` for the SQL-driven runbook (not used by app code).
4. `FeatureFlagRepository extends JpaRepository<FeatureFlagEntity, FeatureFlag>`.
5. `FeatureFlags` (`@Service`, constructor takes `FeatureFlagRepository` and `Clock`). Holds an immutable `Snapshot(Map<FeatureFlag, FeatureFlagEntity> rows, Instant loadedAt)` in a `volatile` field. `isEnabled` and `enabledFor` reload when `now - loadedAt >= 30 s`, under `synchronized` reload only. A missing row is off. `enabledFor` returns `EnumSet.noneOf(FeatureFlag.class)` filled by the rule in Interfaces.
6. `docs/runbooks/feature-flags.md`: how to turn a flag on (`UPDATE feature_flags SET enabled = true WHERE key = 'X';`), how to allow one org (`UPDATE feature_flags SET org_allowlist = '["<orgId>"]'::jsonb WHERE key = 'X';`), the 30 s delay, and that a new flag needs a migration.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.FeatureFlagsIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): feature flag table and FeatureFlags service"`

### Task 2: @RequiresFlag guard

- [ ] **Step 1: Write the failing test**

`backend/api-app/src/test/java/dev/emitkit/api/flags/RequiresFlagIT.java` (MockMvc with a test controller in the test tree):

```java
@Test void flagOff_returns404NotFoundProblem() { }   // status 404, $.code == "NOT_FOUND", $.detail == "Not found."
@Test void flagOn_passesThrough() { }                // status 200
@Test void orgScopedRoute_usesPathOrgId() { }        // GET /test/orgs/01ORG_A/x: 200 when org allowlisted, 404 for 01ORG_B
@Test void routeWithoutOrgId_checksGlobalOnly() { }  // allowlisted org does not open a route with no {orgId}
@Test void methodAnnotationWinsOverClassAnnotation() { }
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.flags.RequiresFlagIT'`

- [ ] **Step 3: Implement**

1. `RequiresFlag`: `@Retention(RUNTIME) @Target({TYPE, METHOD}) @Documented public @interface RequiresFlag { FeatureFlag value(); }`.
2. `RequiresFlagInterceptor implements HandlerInterceptor`, `@Component`, constructor takes `FeatureFlags`. In `preHandle`:
   - Skip when `handler` is not a `HandlerMethod`.
   - Read the annotation from the method, else from `getBeanType()`. Skip when none.
   - Read `orgId` from `request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE)` as a `Map<String, String>`. Null when the route has no `orgId`.
   - When `!flags.isEnabled(value, orgId)` throw `new AppException(ErrorCode.NOT_FOUND, "Not found.")`. `ProblemDetailsAdvice` renders it.
3. `FeatureFlagWebConfig implements WebMvcConfigurer`, `@Configuration`: `registry.addInterceptor(interceptor).addPathPatterns("/api/v1/**")`.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.flags.RequiresFlagIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): @RequiresFlag guard for controller routes"`

### Task 3: Flags on /me, Flyway out-of-order, OpenAPI

- [ ] **Step 1: Write the failing test**

`backend/api-app/src/test/java/dev/emitkit/api/me/MeFeaturesIT.java`:

```java
@Test void me_withoutOrgId_returnsGlobalFlagsOnly() { }          // a flag with enabled=true and one with an allowlist: only the enabled one appears
@Test void me_withOrgIdOfMembership_includesAllowlistedFlags() { }  // GET /api/v1/me?orgId=<member org>: allowlisted flag present
@Test void me_withOrgIdOfNonMember_returnsGlobalOnly() { }          // allowlisted flag absent for a non-member org id
@Test void me_allFlagsOff_featuresIsEmptyArray() { }                 // "features": []
```

Update `OpenApiSnapshotTest` expectations if it compares a committed snapshot (`MeResponse.features` and the `FeatureFlag` schema are new).

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.me.MeFeaturesIT'`

- [ ] **Step 3: Implement**

1. `MeResponse`: add the last component `@Schema(requiredMode = REQUIRED) List<FeatureFlag> features`.
2. `MeController`: inject `FeatureFlags` (constructor). `me(@CurrentUser EmitKitUser principal, @RequestParam(name = "orgId", required = false) @Nullable String orgId)`. Compute `memberOrgIds` from `memberships`. Scope = `orgId` when it is in `memberOrgIds`, else `null`. Pass `flags.enabledFor(scope).stream().sorted().toList()` to the `MeResponse` constructor. Add `@Parameter(description = "...")` if the other params in the file use it.
3. `api-app/src/main/resources/application.yml`: under `spring:` add `flyway: out-of-order: true`, with a comment that reserved migration versions may merge in any order (README › Migration numbers).
4. Run `scripts/export-openapi.sh` and commit the regenerated `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts`.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.me.MeFeaturesIT' --tests 'dev.emitkit.api.OpenApiSnapshotTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): expose enabled flags on /me and enable out-of-order migrations"`

### Task 4: Frontend useFeature and Feature gate

- [ ] **Step 1: Write the failing test**

`frontend/src/lib/features/useFeature.test.tsx` (Vitest + Testing Library + MSW; `renderWithProviders` seeds `me`; use `server.use(...)` for the org-scoped case):

```ts
it("global: true when the flag is in me.features", () => { });           // renderWithProviders(<Probe flag="ANALYTICS" />, { me: { ...defaultMe, features: ["ANALYTICS"] } }) -> "true"
it("global: false while /me is loading", () => { });                     // no me seeded -> "false" first render
it("global: false when the flag is absent", () => { });
it("orgScoped: reads GET /me?orgId= and ignores global list", () => { }); // MSW returns features ["ANALYTICS"] for orgId=org1 only -> useFeature("ANALYTICS","org1") true, ("ANALYTICS","org2") false
it("Feature renders fallback when off", () => { });                       // <Feature flag="AUDIT_LOG" fallback={<p>off</p>}>on</Feature> -> "off"
it("Feature renders children when on", () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

Run (from `frontend/`, Node 22): `pnpm vitest run src/lib/features/useFeature.test.tsx`

- [ ] **Step 3: Implement**

1. `flags.ts`: `import type { components } from "@/lib/api/generated/schema"; export type FeatureFlag = components["schemas"]["FeatureFlag"];`
2. `queryKeys.ts`: add `features: (orgId: string) => ["me", "features", orgId],` next to `me`.
3. `useFeature.ts`:
   ```ts
   export function useFeature(flag: FeatureFlag, orgId?: string): boolean {
     const global = useMe();
     const org = useQuery({
       queryKey: qk.features(orgId ?? ""),
       enabled: orgId !== undefined,
       queryFn: async (): Promise<FeatureFlag[]> => {
         const { data, error, response } = await api.GET("/me", { params: { query: { orgId } } });
         if (!response.ok) throw toAppError(response, error);
         return (data as Me).features;
       },
     });
     if (orgId === undefined) return global.data?.features.includes(flag) ?? false;
     return org.data?.includes(flag) ?? false;
   }
   ```
   `useMe` and `Me` come from `@/lib/auth/session`. Follow the `meQuery` pattern there.
4. `Feature.tsx`: `export function Feature({ flag, orgId, fallback = null, children }: FeatureProps) { return useFeature(flag, orgId) ? children : fallback; }`
5. `index.ts`: re-export `FeatureFlag`, `useFeature`, `Feature`.
6. Add `features: []` to `defaultMe` in `frontend/src/test/msw/handlers/me.ts` and to each `MeResponse` literal in `render.test.tsx`, `members.test.tsx`, `permissions.test.tsx`. Run `pnpm tsc --noEmit` to find any missed literal.

- [ ] **Step 4: Run it — expect PASS**

Run (from `frontend/`): `pnpm vitest run src/lib/features src/lib/auth src/features/members src/test` then `pnpm tsc --noEmit`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): useFeature hook and Feature gate"`

---

## Done when

- [ ] All tasks above are committed on `ticket/flag-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] Every seeded flag is off, so `GET /api/v1/me` returns `"features": []` for every user and every flagged route answers 404.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the `FeatureFlag` values, `FeatureFlags.isEnabled` / `enabledFor`, `@RequiresFlag`, `/me?orgId=` with `features`, `useFeature(flag, orgId?)` and `<Feature flag orgId? fallback?>`.
