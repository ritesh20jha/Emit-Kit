# SRC-10 · Contract step: drop projects.spec_path

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove the last reads and writes of `projects.spec_path`, then drop the column. The default spec source becomes the only place the spec path is stored.

**Lane:** CORE · **Depends on:** [SRC-04](SRC-04-worker-per-source.md), [SRC-05](SRC-05-webhooks-per-source.md), [SRC-07](SRC-07-spec-from-url-pipeline.md), [PRV-01](PRV-01-pr-preview-trigger.md), [SRC-09](SRC-09-web-sources-settings.md) · **Size budget:** ~300 changed lines (hard limit 1000) · **Branch:** `ticket/src-10`

**Spec:** v2 §3 (contract step), §1 exit criterion 4 · **Flag:** none. This is the contract step of an expand/migrate/contract change. It is not user-visible, and the v2 flags have no meaning for it. The release must go out only after the expand release (SRC-01 with its backfill) is deployed and has run.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create:
  - `backend/domain/src/main/resources/db/migration/V25__drop_projects_spec_path.sql`
  - `backend/architecture-tests/src/test/java/dev/emitkit/arch/ProjectSpecPathRemovedTest.java` (ArchUnit and source-scan test)
- Modify:
  - `backend/domain/src/main/java/dev/emitkit/domain/Project.java`: remove the `spec_path` field (line 29), the constructor parameter (line 74) and the `getSpecPath()` getter (line 95)
  - `backend/api-app/src/main/java/dev/emitkit/api/projects/ProjectService.java`: create writes the default `spec_sources` row (see Interfaces). `request.specPath()` at line 170 goes to the source, not the project
  - `backend/api-app/src/main/java/dev/emitkit/api/projects/ProjectController.java` (line 88): `ProjectDetail.specPath` is filled from the default source
  - `backend/api-app/src/main/java/dev/emitkit/api/projects/SpecService.java`, `webhooks/PushHandler.java`: remove any leftover `getSpecPath()` call (SRC-03 and SRC-05 already move most of them; the scan in Task 2 is the authority)
  - `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchSpecStep.java`: remove any leftover `getSpecPath()` (SRC-04 already moves it)
  - Test fixtures: every test that builds `Project` with a spec path (about 18 references under `src/test`) uses the new constructor, and the spec path goes to a `SpecSource` fixture
- Test: `backend/api-app/src/test/java/dev/emitkit/api/projects/SRC10ContractIT.java` (extends `PostgresIT`)

Do not touch the `v11` backfill or the `V11__spec_sources.sql` file.

## Interfaces

- **Consumes:**
  - From [SRC-01](SRC-01-spec-sources-schema.md): `SpecSource`, `SpecSourceKind`, `SpecSourceRepository.findDefault(projectId)`, `SpecSourceRepository.save`.
  - From [SRC-02](SRC-02-spec-sources-api.md): slug rule `^[a-z0-9][a-z0-9-]{0,39}$` and `default` as the reserved slug.
  - From [SRC-09](SRC-09-web-sources-settings.md): nothing at the code level. Its UI reads the default source from `/spec-sources`, which does not use `projects.spec_path`.
- **Produces:**
  - `V25__drop_projects_spec_path.sql`:
    ```sql
    -- Contract step (v2 §3). Ship only after the V11 expand release is deployed and the backfill has run.
    ALTER TABLE projects DROP COLUMN spec_path;
    ```
  - `Project` has no spec path. Its constructor drops the `specPath` argument.
  - API response contract **unchanged**. `ProjectDetail.specPath` (required string) stays, and its value is `SpecSourceRepository.findDefault(projectId).getSpecPath()`. No OpenAPI change and no client regeneration in this ticket. The field is removed in a later API version, not here.
  - `ProjectService.create` writes, in the same transaction as the project row, one `SpecSource(id=<ULID>, projectId, name="default", slug="default", kind=REPO_FILE, specPath=request.specPath(), packageSuffix=null)`.
  - `ProjectSpecPathRemovedTest` fails the build when any main-source file calls `getSpecPath()` on `Project`, or when `Project` declares a `specPath` member.

## Tasks

### Task 1: Create writes the default source; ProjectDetail reads it

- [ ] **Step 1: Write the failing test**

```java
// SRC10ContractIT extends PostgresIT
@Test void createProject_writesDefaultSpecSourceRow() {
  // POST /api/v1/orgs/{orgId}/projects with specPath "openapi/petstore.yaml"
  // -> exactly one spec_sources row: slug "default", kind "REPO_FILE", spec_path "openapi/petstore.yaml"
}
@Test void projectDetail_specPathComesFromDefaultSource() {
  // GET /api/v1/projects/{id} -> 200, specPath == "openapi/petstore.yaml"
}
@Test void projectDetail_specPathUnchangedAfterSourceEdit_isDefaultSourcePath() {
  // PATCH /api/v1/spec-sources/{defaultSid} with specPath "specs/v2.yaml" -> GET project -> specPath "specs/v2.yaml"
}
@Test void createProject_failsWhenDefaultSourceWriteFails_projectNotCreated() {
  // force SpecSourceRepository.save to throw in the test -> 500 and no projects row (same transaction)
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :api-app:test --tests '*SRC10ContractIT*'`

- [ ] **Step 3: Implement**

  - `ProjectService.create`: after the project is saved, call `sources.save(new SpecSource(...))` with the slug `default` and kind `REPO_FILE`, in the same `@Transactional` method. Remove the `request.specPath()` argument from the `Project` constructor call.
  - `ProjectController` and the `ProjectDetail` mapping: take the path from `specSources.findDefault(project.getId()).orElseThrow(...)`. Map a missing default to `INTERNAL`. It cannot happen after SRC-01's backfill.
  - `Project`: delete the field, the constructor argument, and the getter.
  - Fix the compile errors in the call sites. Each `getSpecPath()` on `Project` becomes a read through the default source, or is deleted when SRC-03/04/05/07 already moved it.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test --tests '*SRC10ContractIT*'`

- [ ] **Step 5: Commit**: `git commit -m "refactor(api): create and read the spec path from the default source"`

### Task 2: Drop the column and guard against its return

- [ ] **Step 1: Write the failing test**

```java
// SRC10ContractIT
@Test void contract_dropsProjectsSpecPathColumn() {
  // information_schema.columns where table_name='projects' and column_name='spec_path' -> 0 rows after migrate
}
@Test void migrationRunsAfterBackfill_andV11DataSurvives() {
  // seed a project with runs before V25 (run Flyway to 24), then migrate to 25 -> spec_sources default row present, generation_runs.spec_source_id set
}
```

```java
// ProjectSpecPathRemovedTest (architecture-tests)
@Test void projectHasNoSpecPathMember() {
  // reflection/ArchUnit: no field or method named "specPath" or "getSpecPath" on dev.emitkit.domain.Project
}
@Test void noMainSourceCallsProjectGetSpecPath() {
  // scan backend/*/src/main/java for "getSpecPath(" and "projects.spec_path" -> none, except in dev.emitkit.domain.SpecSource and its repository
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :api-app:test --tests '*SRC10ContractIT*' :architecture-tests:test --tests '*ProjectSpecPathRemovedTest*'`

- [ ] **Step 3: Implement**

  - Add `V25__drop_projects_spec_path.sql` (text in Interfaces).
  - Run the scan in the arch test. Fix every hit it reports. Fixed hits, reported in the PR: the callers in `SpecService`, `PushHandler`, `FetchSpecStep` and the test fixtures, if any remain.
  - Add the arch test to the existing `architecture-tests` module next to `ModuleDependencyRulesTest`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :api-app:test :architecture-tests:test` and then `./gradlew test`

- [ ] **Step 5: Commit**: `git commit -m "feat(db): drop projects.spec_path (v2 contract step)"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-10`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] PR description says the release must ship **after** the SRC-01 expand release is deployed and its backfill has run. Roll-back note: the column is gone, so a roll-back of this release must restore the column from the default source's `spec_path`. Write this into `docs/runbooks/` only if the ops team asks.
- [ ] PR description lists what this ticket **Produces**: `V25__drop_projects_spec_path.sql`, `Project` without a spec path, the unchanged `ProjectDetail.specPath` source, and the arch guard.
- [ ] No OpenAPI or generated-client change is in this PR. `scripts/export-openapi.sh` is run and shows no diff.
