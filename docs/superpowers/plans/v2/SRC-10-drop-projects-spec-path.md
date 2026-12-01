# SRC-10 · Contract step: drop projects.spec_path

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Stop reading and writing `projects.spec_path`, then drop the column together with the two V11 trigger functions and their four triggers. The default spec source becomes the only place the spec path is stored. Two releases, because the API and worker run two replicas each: a column dropped while an older replica still reads or writes it breaks that replica.

**Lane:** CORE · **Depends on:** [SRC-04](SRC-04-worker-per-source.md), [SRC-05](SRC-05-webhooks-per-source.md), [SRC-07](SRC-07-spec-from-url-pipeline.md), [PRV-01](PRV-01-pr-preview-trigger.md), [SRC-09](SRC-09-web-sources-settings.md) · **Size budget:** ~300 changed lines per part (hard limit 1000 each) · **Branch:** `ticket/src-10` (Part A) and `ticket/src-10-drop` (Part B)

**Spec:** v2 §3 (contract step), §1 exit criterion 4 · **Flag:** none. This is the contract step of an expand/migrate/contract change. It is not user-visible, and the v2 flags have no meaning for it. The release must go out only after the expand release (SRC-01 with its backfill) is deployed and has run.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Deploy order (read first)

- **Part A**: code only, no migration. Merge it and deploy it to every api and worker replica.
- **Part B**: migration `V25__drop_projects_spec_path.sql` plus test fixture changes. Open it only after Part A is running everywhere (all replicas recreated, no replica of the SRC-01..09 release left). Part B is the *contract* release. Ship it as late in the v2 programme as possible: every ticket that merges after it must build runs, snapshots and versions with an explicit `spec_source_id` in tests.
- Part A's rolling-deploy window: during the few seconds when old and new replicas overlap, a project created through a new replica has `spec_path = NULL`, so an old replica shows an empty `specPath` for it in `ProjectDetail`. Nothing crashes and nothing is written wrongly. Note it in the PR.

## Files

**Part A (`ticket/src-10`)**
- Modify:
  - `backend/domain/src/main/java/dev/emitkit/domain/Project.java`: remove the `specPath` field and its `@Column` (line 29-30), the constructor parameter (line 74, assignment line 81) and `getSpecPath()` (line 95). The column stays in the table and is nullable (V11), so inserts without it work.
  - `backend/api-app/src/main/java/dev/emitkit/api/projects/ProjectService.java`: the one place that builds a `Project` is `persist` (~line 355, inside `transactions.executeWithoutResult`). After `projects.save(project)` it saves `new SpecSource(null, projectId, "Default", SpecSource.DEFAULT_SLUG, SpecSourceKind.REPO_FILE, request.specPath(), null)` in the same transaction (inject `SpecSourceRepository`). `createExisting`/`createNew` both go through it. The `requireSpec` and `requireNewSpecPath` checks keep using `request.specPath()`.
  - `backend/api-app/src/main/java/dev/emitkit/api/projects/ProjectController.java` (line 88, the `ProjectDetail` mapping): `specPath` is `specSources.findDefault(project.getId()).orElseThrow(() -> new AppException(ErrorCode.INTERNAL, "default spec source missing")).getSpecPath()`. Inject `SpecSourceRepository` (or move the mapping to `ProjectService` if the controller has no repository today).
  - Any other `Project.getSpecPath()` caller the compiler reports (from the v1 grep: `SpecService`, `PushHandler`, `FetchSpecStep`; SRC-03, SRC-04 and SRC-05 already moved them, so expect none in `main`).
  - Test fixtures: 27 `new Project(` sites in 25 test files (`grep -rln "new Project(" backend --include=*.java | grep src/test`) drop the `specPath` argument. Each test that then needs a source (every test that creates a run, snapshot or version, or calls spec endpoints) saves one right after `projects.save(project)`: `TestSpecSources.saveDefault(sources, project, "openapi.yaml")`. Create that small helper once per test tree, in the same package name `dev.emitkit.testsupport`: `backend/domain/src/test/java/dev/emitkit/testsupport/TestSpecSources.java`, and copies in `api-app/src/test` and `worker-app/src/test` (the modules have no shared test-fixtures module). It does `sources.save(new SpecSource(null, project.getId(), "Default", "default", REPO_FILE, specPath, null))` and returns it. Raw-SQL project inserts (`SelftestDecryptTest`, `OPS03JobsIT`, `DB02RepositoriesIT`) keep their `spec_path` column in Part A; the V11 trigger still makes their source.
- Test: `backend/api-app/src/test/java/dev/emitkit/api/projects/SRC10ContractIT.java` (`@SpringBootTest` header copied from `PRJ03ProjectCrudIT`), `backend/architecture-tests/src/test/java/dev/emitkit/arch/ProjectSpecPathRemovedTest.java`

**Part B (`ticket/src-10-drop`)**
- Create: `backend/domain/src/main/resources/db/migration/V25__drop_projects_spec_path.sql`
- Modify (tests only, because the fill triggers are gone and `spec_source_id` is `NOT NULL`):
  - Every test that saves a `GenerationRun`, `SpecSnapshot` or `SdkVersion` through its repository sets `setSpecSourceId(...)` first (about 21, 7 and 6 `new` sites in 20, 4 and 4 files: `grep -rn "new GenerationRun(\|new SpecSnapshot(\|new SdkVersion(" backend --include=*.java | grep src/test`), using the source `TestSpecSources.saveDefault` returned.
  - Raw SQL: `OPS03JobsIT` (`insert into generation_runs`, ~line 252), `DB03RepositoriesIT` (~253), `PRJ06LintDiffIT` (`insert into spec_snapshots`, ~319) add the `spec_source_id` column and value; `SelftestDecryptTest` (~117), `OPS03JobsIT` (~224) and `DB02RepositoriesIT` (~72) drop `spec_path` from `insert into projects` and insert a `spec_sources` row for the project.
  - `backend/domain/src/test/java/dev/emitkit/domain/SRC01SpecSourcesIT.java`: delete `newProject_getsDefaultSourceFromTrigger`, `newProjectWithoutSpecPath_getsNoTriggerSource`, `runWithoutSourceId_getsProjectDefaultFromTrigger`, `snapshotAndVersionWithoutSourceId_getDefaultFromTrigger` (the triggers no longer exist); keep the rest, setting `specSourceId` explicitly where a fixture relied on the trigger.
  - `backend/domain/src/test/java/dev/emitkit/domain/SRC01BackfillIT.java`: its Flyway run to "latest" now also applies V25. Run the backfill assertions after `target("24")` (the state V11 was designed for), then migrate on to latest and assert only the V25 effects (column gone, triggers gone). Drop the assertion that a project inserted after the migration gets a trigger source.
  - Fixtures of tickets already merged by then that build runs, snapshots or versions without a source (`grep` as above finds them): same one-line fix.
- Test: `backend/domain/src/test/java/dev/emitkit/domain/SRC10DropIT.java` (extends `PostgresIT`)

Do not edit `V11__spec_sources.sql`.

## Interfaces

- **Consumes:**
  - From [SRC-01](SRC-01-spec-sources-schema.md): `SpecSource` (constructor, `DEFAULT_SLUG`), `SpecSourceKind`, `SpecSourceRepository.findDefault`, `save`; the objects Part B drops: triggers `projects_default_spec_source` (on `projects`), `generation_runs_fill_spec_source`, `spec_snapshots_fill_spec_source`, `sdk_versions_fill_spec_source`, and functions `emitkit_create_default_spec_source()`, `emitkit_fill_spec_source_id()`.
  - From [SRC-03](SRC-03-scope-endpoints-by-source.md), [SRC-04](SRC-04-worker-per-source.md), [SRC-05](SRC-05-webhooks-per-source.md), [SRC-07](SRC-07-spec-from-url-pipeline.md), PRV-01: they already set `spec_source_id` on every run, snapshot and version the app creates (`RunService.create(SpecSource, ...)`, `ParseSpecStep`, `FinalizeStep`), and read the spec path from the source, which is what makes the fill triggers and the column removable. [SRC-09](SRC-09-web-sources-settings.md): nothing in code; its UI lists sources through `/spec-sources`.
- **Produces:**
  - Part A: `Project` without a spec path; project creation writes the default `spec_sources` row in its own transaction; `ProjectDetail.specPath` filled from the default source. API contract **unchanged** (`ProjectDetail.specPath` stays required; `CreateProjectRequest.specPath` stays): no OpenAPI diff, no client regeneration.
  - Part B, `V25__drop_projects_spec_path.sql`:
    ```sql
    -- Contract step (spec v2 §3). Ship only after every replica runs the Part A code.
    SET LOCAL lock_timeout = '10s';
    DROP TRIGGER projects_default_spec_source ON projects;
    DROP TRIGGER generation_runs_fill_spec_source ON generation_runs;
    DROP TRIGGER spec_snapshots_fill_spec_source ON spec_snapshots;
    DROP TRIGGER sdk_versions_fill_spec_source ON sdk_versions;
    DROP FUNCTION emitkit_create_default_spec_source();
    DROP FUNCTION emitkit_fill_spec_source_id();
    ALTER TABLE projects DROP COLUMN spec_path;
    ```
  - `ProjectSpecPathRemovedTest` fails the build when `Project` has a member named `specPath` or `getSpecPath`, or when a `src/main` file mentions `projects.spec_path`, outside `db/migration`.

## Tasks

### Task 1 (Part A): create writes the default source; ProjectDetail reads it

- [ ] **Step 1: Write the failing test**

```java
// SRC10ContractIT
@Test void createProject_existing_writesExactlyOneDefaultSpecSource() {
  // POST /api/v1/orgs/{orgId}/projects mode EXISTING, specPath "openapi/petstore.yaml"
  // -> spec_sources has exactly one row for the project: slug "default", kind REPO_FILE, spec_path "openapi/petstore.yaml"
  //    (the V11 trigger no-ops because projects.spec_path is NULL, so no duplicate and no unique violation)
}
@Test void createProject_new_writesDefaultSpecSource() { /* mode NEW, specPath "api/openapi.yml" */ }
@Test void projects_specPathColumnStaysNull() { /* SELECT spec_path FROM projects WHERE id = ? is NULL after create */ }
@Test void projectDetail_specPathComesFromDefaultSource() { /* GET /api/v1/projects/{id} -> specPath "openapi/petstore.yaml" */ }
@Test void projectDetail_followsDefaultSourcePathEdit() {
  // MULTI_SPEC on; PATCH /api/v1/spec-sources/{defaultSid} specPath "specs/v2.yaml" -> GET project -> "specs/v2.yaml"
}
@Test void createProject_sourceWriteFails_noProjectRow() { /* SpecSourceRepository.save throws -> 500, no projects row, no project_configs row */ }
@Test void projectList_andDetail_unchangedForV1Fields() { /* the v1 PRJ03 list/detail assertions still pass */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :api-app:test --tests '*SRC10ContractIT*'`

- [ ] **Step 3: Implement** `Project`, `ProjectService.persist`, `ProjectController` and the fixtures as listed under *Files, Part A*.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew test` (the whole backend; the fixture changes touch three modules)

- [ ] **Step 5: Commit**: `git commit -m "refactor: read and write the spec path through the default spec source"`

### Task 2 (Part A): guard against reads of the column

- [ ] **Step 1: Write the failing test**

```java
// ProjectSpecPathRemovedTest (architecture-tests)
@Test void projectHasNoSpecPathMember() { /* reflection: no field or method named specPath / getSpecPath on dev.emitkit.domain.Project */ }
@Test void noMainSourceMentionsProjectsSpecPath() {
  // scan backend/*/src/main/java and src/main/resources (not db/migration) for "projects.spec_path", ".getSpecPath()" on a Project,
  // and native SQL "p.spec_path" -> none. SpecSource.getSpecPath() is allowed (match on the receiver type via ArchUnit:
  // no class calls dev.emitkit.domain.Project.getSpecPath)
}
```

- [ ] **Step 2: Run it — expect FAIL** (before Task 1) / PASS after. Run: `./gradlew :architecture-tests:test --tests '*ProjectSpecPathRemovedTest*'`
- [ ] **Step 3: Implement** the test with ArchUnit (`noClasses().should().callMethod(Project.class, "getSpecPath")`) plus the text scan for native SQL. Fix every hit.
- [ ] **Step 4: Run it — expect PASS**: `./gradlew :architecture-tests:test`
- [ ] **Step 5: Commit**: `git commit -m "test(arch): nothing reads projects.spec_path"`

### Task 3 (Part B): drop the column and the triggers

- [ ] **Step 1: Write the failing test** (`SRC10DropIT extends PostgresIT`)

```java
@Test void projectsSpecPathColumn_isGone() { /* information_schema.columns: projects.spec_path -> 0 rows */ }
@Test void v11TriggersAndFunctions_areGone() { /* pg_trigger has none of the four names; pg_proc has neither function */ }
@Test void insertRunWithoutSpecSourceId_failsNotNull() { /* JdbcClient insert into generation_runs without spec_source_id -> DataIntegrityViolationException (no trigger fills it) */ }
@Test void insertSnapshotAndVersionWithoutSourceId_failNotNull() { }
@Test void projectInsert_createsNoSourceByItself() { /* insert into projects (no spec_path column) -> spec_sources has no row for it */ }
@Test void spec_sources_dataSurvives() { /* a seeded project + default source + run keeps its rows; run.spec_source_id intact */ }
```

- [ ] **Step 2: Run it — expect FAIL**: `./gradlew :domain:test --tests '*SRC10DropIT*'`
- [ ] **Step 3: Implement** V25 (text in *Produces*) and the fixture, `SRC01SpecSourcesIT` and `SRC01BackfillIT` changes listed under *Files, Part B*.
- [ ] **Step 4: Run it — expect PASS**: `./gradlew test` (whole backend; any test still inserting without a source fails here, and that failure is the checklist)
- [ ] **Step 5: Commit**: `git commit -m "feat(db): drop projects.spec_path and the V11 bridge triggers (v2 contract step)"`

---

## Done when

- [ ] Part A is committed on `ticket/src-10`, merged and deployed to every replica. Part B is committed on `ticket/src-10-drop` and opened only after that.
- [ ] CI is green on both parts, including `scripts/pr-size.sh` (≤ 1000 counted lines each) and the full v1 suite.
- [ ] The Part A PR says: no migration; rolling-deploy window as described above; `projects.spec_path` is now always NULL for new projects.
- [ ] The Part B PR says: ship only after Part A is on every replica; the column drop is not reversible (to roll back, add the column back as nullable and fill it from the default source's `spec_path`); every ticket merging later must set `spec_source_id` in test fixtures (use `TestSpecSources`).
- [ ] No OpenAPI or generated-client change: `scripts/export-openapi.sh` shows no diff.
