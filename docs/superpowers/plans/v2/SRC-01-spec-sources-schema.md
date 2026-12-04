# SRC-01 · Migration: spec_sources + backfill

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add Flyway migration `V11__spec_sources` (table `spec_sources`, backfill of one `default` source per project, `spec_source_id` on runs, snapshots and versions) with the entities and repository finders that SRC-02 to SRC-05 use. v1 behaviour does not change.

**Lane:** CORE · **Depends on:** — · **Size budget:** ~600 changed lines (hard limit 1000) · **Branch:** `ticket/src-01`

**Spec:** v2 §3 (Data model), §9 (API additions), §1 exit criteria 3 and 4 · **Flag:** none (schema only; nothing user-visible changes)

**Global constraints & review focus:** see [README](README.md). They apply to every task below. This ticket owns the pinned test `backfill_createsDefaultSourceAndLinksHistory`.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V11__spec_sources.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/SpecSource.java`, `SpecSourceKind.java`, `SpecSourceRepository.java`
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRun.java` (field `specSourceId`, getter, setter)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/SpecSnapshot.java` (field `specSourceId`, getter, setter)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/SdkVersion.java` (field `specSourceId`, getter, setter)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRunRepository.java`, `SpecSnapshotRepository.java`, `SdkVersionRepository.java` (the `...BySpecSourceId` finders below)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/SRC01SpecSourcesIT.java` (extends `PostgresIT`)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/SRC01BackfillIT.java` (plain JUnit class in the same package, own database on `PostgresIT.POSTGRES`)

## Interfaces

- **Consumes:** `projects(id, spec_path, created_at, deleted_at)`, `generation_runs`, `spec_snapshots`, `sdk_versions` from V2–V8. `BaseEntity` (DB-01).
- **Produces:**

**Table `spec_sources`** (exactly v2 §3, plus the `CHECK`s that enforce its rules):

| Column | Type | Notes |
|---|---|---|
| `id` | `varchar(26)` PK | ULID from Java; backfill and trigger use the id rule below |
| `project_id` | `varchar(26)` NOT NULL FK `projects(id)` **ON DELETE CASCADE** | see "Why cascade" below |
| `name` | `varchar(255)` NOT NULL | display name; the backfilled row is `Default` |
| `slug` | `varchar(40)` NOT NULL | `CHECK (slug ~ '^[a-z0-9][a-z0-9-]{0,39}$')`; `UNIQUE (project_id, slug)`; `default` is reserved for the backfilled row |
| `kind` | `varchar(16)` NOT NULL | `CHECK (kind IN ('REPO_FILE','URL'))` |
| `spec_path` | `varchar(255)` NULL | REPO_FILE only |
| `url` | `varchar(2048)` NULL | URL only |
| `url_auth_header_enc` | `text` NULL | URL only; written through `SecretCipher` in SRC-02 |
| `package_suffix` | `varchar(30)` NULL | `CHECK (package_suffix IS NULL OR package_suffix ~ '^[a-z0-9-]{1,30}$')` |
| `created_at` | `timestamptz` NOT NULL | |

`CONSTRAINT spec_sources_kind_fields_check`: `REPO_FILE` requires `spec_path NOT NULL`, `url NULL`, `url_auth_header_enc NULL`; `URL` requires `url NOT NULL`, `spec_path NULL`.

**Why cascade.** v1 hard-deletes project rows in two places: `ProjectService.deleteProject` (rollback when the webhook cannot be registered) and the cleanup of 11 v1 integration tests (`projects.deleteAll()`, e.g. `RUN01RunsIT`, `RUN04FilesIT`, `OrgAccessServiceIT`). The project trigger below gives every project a `spec_sources` row, so without `ON DELETE CASCADE` all of these fail with a foreign-key violation (exit criterion 3). Production deletes projects only by soft delete, so the cascade never removes a source that has history: runs, snapshots and versions still reference `projects(id)` directly and block the delete first.

**Id rule (SQL side).** The backfill and the project trigger derive the default source id as `'0' || upper(substr(md5(<project_id> || ':default'), 1, 25))`: a leading `0` plus 25 hex characters. The leading `0` keeps the first character in ULID's `0-7` range (a ULID starting with 8-F overflows 128 bits, which an md5 prefix without the `0` would do about half the time), and every hex digit is also a Crockford base32 character. So each default id matches `^[0-7][0-9A-HJKMNP-TV-Z]{25}$`, the form ulid-creator accepts in `Ids.newUlid()`, and still fits the `^[0-9A-Z]{26}$` pattern that `MergeTagHandler.RUN_BRANCH` uses. Any other id comes from `Ids.newUlid()`.

**Columns added** (all `varchar(26) NOT NULL REFERENCES spec_sources (id)`): `generation_runs.spec_source_id`, `spec_snapshots.spec_source_id`, `sdk_versions.spec_source_id`. Each is backfilled to its project's `default` source.

**`projects.spec_path` becomes nullable** (`ALTER COLUMN spec_path DROP NOT NULL`). This relaxes a constraint, so it is expand-safe: v1 code always writes the column. It is the expand half of SRC-10's contract step, which first ships code that stops writing the column while the column still exists (see SRC-10).

**Unique constraints and indexes.** The real V1–V8 schema has two per-project unique constraints on the three tables and two per-project indexes. Each one is decided here:

| Object (V3/V4 name) | Decision |
|---|---|
| `spec_snapshots_project_id_content_hash_key` `UNIQUE (project_id, content_hash)` | dropped; replaced by `spec_snapshots_source_content_hash_key` `UNIQUE (spec_source_id, content_hash)`. Two sources may hold the same file. |
| `sdk_versions_project_id_version_key` `UNIQUE (project_id, version)` | dropped; replaced by `sdk_versions_source_version_key` `UNIQUE (spec_source_id, version)`. Versions are per source (v2 §3). |
| `generation_runs` | has no unique constraint; `generation_runs_project_created_idx` stays, `generation_runs_source_created_idx (spec_source_id, created_at DESC)` is added for the per-source run list and last-successful-run lookups |
| `sdk_versions_project_created_idx` | stays; `sdk_versions_source_created_idx (spec_source_id, created_at DESC)` is added |
| `spec_snapshots` lookups by source | served by the new unique constraint's index (`spec_source_id` leads) |
| `run_artifacts.run_id`, `run_approvals.run_id`, `generation_run_logs (run_id, seq)` | per run, not per project: unchanged |

The v1 project-scoped finders (`findByProjectIdAndContentHash`, `existsByProjectIdAndVersion`, …) stay so v1 code compiles. Once a project has two sources with the same hash, `findByProjectIdAndContentHash` can match two rows; its only caller (`ParseSpecStep`) moves to the per-source finder in SRC-04, and a second source can exist only behind `MULTI_SPEC` (SRC-02).

**Triggers (the expand bridge).** v1 code and v1 tests insert runs, snapshots and versions without a source, and create projects without a source. Two behaviours make the `NOT NULL` safe until SRC-03 and SRC-04 set the column themselves:
1. `AFTER INSERT ON projects` creates the project's `default` row (`REPO_FILE`, `spec_path = NEW.spec_path`, `created_at = NEW.created_at`). It does nothing when `NEW.spec_path IS NULL` (SRC-10's code then writes the row itself) and uses `ON CONFLICT (project_id, slug) DO NOTHING`.
2. `BEFORE INSERT` on `generation_runs`, `spec_snapshots` and `sdk_versions` fills a NULL `spec_source_id` with the project's `default` source id.

Both are `plpgsql` functions: `emitkit_create_default_spec_source()` and `emitkit_fill_spec_source_id()`. Trigger names: `projects_default_spec_source`, `generation_runs_fill_spec_source`, `spec_snapshots_fill_spec_source`, `sdk_versions_fill_spec_source`. SRC-10 drops all four triggers and both functions.

**Java:**
- `enum SpecSourceKind { REPO_FILE, URL }`, mapped `@Enumerated(STRING)`.
- `SpecSource extends BaseEntity`, `@Entity @Table(name = "spec_sources")`:
  - constant `public static final String DEFAULT_SLUG = "default";`
  - constructor `SpecSource(@Nullable String id, String projectId, String name, String slug, SpecSourceKind kind, @Nullable String specPath, @Nullable String url)`. A `null` id generates a ULID (as `BaseEntity` does). `projectId`, `name`, `slug` and `kind` are checked with `Objects.requireNonNull`.
  - getters for every column (`getId`, `getProjectId`, `getName`, `getSlug`, `getKind`, `getSpecPath`, `getUrl`, `getUrlAuthHeaderEnc`, `getPackageSuffix`, `getCreatedAt`). `createdAt` is `@CreationTimestamp`, `updatable = false`.
  - setters for `name`, `specPath`, `url`, `urlAuthHeaderEnc`, `packageSuffix`. `slug`, `kind` and `projectId` have no setter and are `updatable = false`: a slug is part of output paths and tag names, so it does not change after creation.
  - `boolean isDefault()`: `slug` equals `DEFAULT_SLUG`.
  - `String tagPrefix(String product)`: `product + "/v"` for the default source (`"sdk/v"`, `"mcp/v"`), and `slug + "/" + product + "/v"` for every other source (`"billing/sdk/v"`). Used by SRC-04 and SRC-05 so the tag names live in one place.
- `GenerationRun`, `SpecSnapshot`, `SdkVersion`: `String specSourceId` field, `@Column(name = "spec_source_id", length = 26, updatable = false)` (insertable, so Hibernate sends NULL and the fill trigger replaces it), `getSpecSourceId()`, `setSpecSourceId(String)`. The field stays `null` in memory after `persist()` unless it was set; reload the row to read the value the trigger filled. `updatable = false` keeps a v1 `save()` of a loaded entity from writing the column.
- `SpecSourceRepository extends JpaRepository<SpecSource, String>`:
  - `Optional<SpecSource> findByProjectIdAndSlug(String projectId, String slug)`
  - `List<SpecSource> findByProjectIdOrderByCreatedAtAscIdAsc(String projectId)` (the default source is backfilled with the project's `created_at`, so it sorts first)
  - `default Optional<SpecSource> findDefault(String projectId)`: `findByProjectIdAndSlug(projectId, SpecSource.DEFAULT_SLUG)`
- Finders added (names exact, used by SRC-02, SRC-03, SRC-04 and SRC-07):
  - `SpecSnapshotRepository`: `Optional<SpecSnapshot> findBySpecSourceIdAndContentHash(String specSourceId, String contentHash)`; `List<SpecSnapshot> findBySpecSourceIdOrderByCreatedAtDesc(String specSourceId)`; `List<SpecSnapshotSummary> findTop100BySpecSourceIdOrderByCreatedAtDescIdDesc(String specSourceId)`.
  - `SdkVersionRepository`: `List<SdkVersion> findBySpecSourceIdOrderByCreatedAtDesc(String specSourceId)`; `Optional<SdkVersion> findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(String specSourceId)`; `boolean existsBySpecSourceIdAndVersion(String specSourceId, String version)`.
  - `GenerationRunRepository`: `Optional<GenerationRun> findFirstBySpecSourceIdAndStatusAndDryRunFalseOrderByCreatedAtDescIdDesc(String specSourceId, RunStatus status)`; `default Optional<GenerationRun> findLastSuccessfulNonDryRunBySpecSourceId(String specSourceId)` (calls the former with `SUCCESS`). The name carries the suffix because `findLastSuccessfulNonDryRun(String projectId)` already exists with the same erasure.
- The v1 project-scoped finders stay unchanged.

## Tasks

### Task 1: Migration V11, entities and finders

- [ ] **Step 1: Write the failing test**

Add the stubs that Tasks 2 and 3 fill in, so the build fails on the missing classes:

```java
// SRC01BackfillIT
@Test void backfill_createsDefaultSourceAndLinksHistory() { }
// SRC01SpecSourcesIT
@Test void slugUniquePerProject() { }
@Test void kindFieldsCheck_rejectsUrlWithSpecPath() { }
@Test void slugFormat_rejectsUppercaseAndLeadingHyphen() { }
@Test void newProject_getsDefaultSourceFromTrigger() { }
@Test void runWithoutSourceId_getsProjectDefaultFromTrigger() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01*'`

- [ ] **Step 3: Implement the migration**

Write `V11__spec_sources.sql` in this order. Flyway runs it in one transaction (PostgreSQL DDL is transactional), so concurrent v1 writers either finish before a table's lock is taken or wait for the commit and then see the triggers.

```sql
-- Spec sources: one or more API specs per project (spec v2 §3). Expand-only: projects.spec_path stays
-- (nullable from here on; SRC-10 drops it). Conventions as in V3__runs.sql.
-- A migration that cannot get its locks within 10 s fails (and the api-app start with it) instead of
-- queueing every request behind it. Retry the deploy in a quieter moment.
SET LOCAL lock_timeout = '10s';

CREATE TABLE spec_sources (
    id                  varchar(26)  PRIMARY KEY,
    project_id          varchar(26)  NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    name                varchar(255) NOT NULL,
    slug                varchar(40)  NOT NULL CONSTRAINT spec_sources_slug_check
                            CHECK (slug ~ '^[a-z0-9][a-z0-9-]{0,39}$'),
    kind                varchar(16)  NOT NULL CONSTRAINT spec_sources_kind_check
                            CHECK (kind IN ('REPO_FILE', 'URL')),
    spec_path           varchar(255),
    url                 varchar(2048),
    url_auth_header_enc text,
    package_suffix      varchar(30)  CONSTRAINT spec_sources_package_suffix_check
                            CHECK (package_suffix IS NULL OR package_suffix ~ '^[a-z0-9-]{1,30}$'),
    created_at          timestamptz  NOT NULL,
    CONSTRAINT spec_sources_project_slug_key UNIQUE (project_id, slug),
    CONSTRAINT spec_sources_kind_fields_check CHECK (
        (kind = 'REPO_FILE' AND spec_path IS NOT NULL AND url IS NULL AND url_auth_header_enc IS NULL)
        OR (kind = 'URL' AND url IS NOT NULL AND spec_path IS NULL))
);

-- Expand half of the SRC-10 contract step: code may stop writing the column before it is dropped.
ALTER TABLE projects ALTER COLUMN spec_path DROP NOT NULL;

-- Every new project gets its default source, so v1 code paths need not create it. A project written
-- without a spec path (SRC-10 code) creates its default source itself.
CREATE FUNCTION emitkit_create_default_spec_source() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.spec_path IS NULL THEN
        RETURN NULL;
    END IF;
    INSERT INTO spec_sources (id, project_id, name, slug, kind, spec_path, created_at)
    VALUES ('0' || upper(substr(md5(NEW.id || ':default'), 1, 25)), NEW.id, 'Default', 'default',
            'REPO_FILE', NEW.spec_path, NEW.created_at)
    ON CONFLICT (project_id, slug) DO NOTHING;
    RETURN NULL;
END;
$$;
CREATE TRIGGER projects_default_spec_source AFTER INSERT ON projects
    FOR EACH ROW EXECUTE FUNCTION emitkit_create_default_spec_source();

-- Backfill: one default source per project. Soft-deleted projects are included, since their runs stay.
INSERT INTO spec_sources (id, project_id, name, slug, kind, spec_path, created_at)
SELECT '0' || upper(substr(md5(p.id || ':default'), 1, 25)), p.id, 'Default', 'default', 'REPO_FILE',
       p.spec_path, p.created_at
FROM projects p
ON CONFLICT (project_id, slug) DO NOTHING;

ALTER TABLE generation_runs ADD COLUMN spec_source_id varchar(26) REFERENCES spec_sources (id);
ALTER TABLE spec_snapshots  ADD COLUMN spec_source_id varchar(26) REFERENCES spec_sources (id);
ALTER TABLE sdk_versions    ADD COLUMN spec_source_id varchar(26) REFERENCES spec_sources (id);

-- Fill a NULL source on insert, so v1 code and v1 tests keep inserting without one. Created before
-- the backfill UPDATEs, so no row inserted after this point can be left NULL.
CREATE FUNCTION emitkit_fill_spec_source_id() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.spec_source_id IS NULL THEN
        SELECT s.id INTO NEW.spec_source_id FROM spec_sources s
        WHERE s.project_id = NEW.project_id AND s.slug = 'default';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER generation_runs_fill_spec_source BEFORE INSERT ON generation_runs
    FOR EACH ROW EXECUTE FUNCTION emitkit_fill_spec_source_id();
CREATE TRIGGER spec_snapshots_fill_spec_source BEFORE INSERT ON spec_snapshots
    FOR EACH ROW EXECUTE FUNCTION emitkit_fill_spec_source_id();
CREATE TRIGGER sdk_versions_fill_spec_source BEFORE INSERT ON sdk_versions
    FOR EACH ROW EXECUTE FUNCTION emitkit_fill_spec_source_id();

-- One UPDATE per table. At current scale this is fine (each table is locked by its ADD COLUMN
-- anyway); for a table of millions of rows, batch the UPDATE by id range in a separate migration.
UPDATE generation_runs r SET spec_source_id = s.id
FROM spec_sources s WHERE s.project_id = r.project_id AND s.slug = 'default';
UPDATE spec_snapshots t SET spec_source_id = s.id
FROM spec_sources s WHERE s.project_id = t.project_id AND s.slug = 'default';
UPDATE sdk_versions v SET spec_source_id = s.id
FROM spec_sources s WHERE s.project_id = v.project_id AND s.slug = 'default';

ALTER TABLE generation_runs ALTER COLUMN spec_source_id SET NOT NULL;
ALTER TABLE spec_snapshots  ALTER COLUMN spec_source_id SET NOT NULL;
ALTER TABLE sdk_versions    ALTER COLUMN spec_source_id SET NOT NULL;

ALTER TABLE spec_snapshots DROP CONSTRAINT spec_snapshots_project_id_content_hash_key;
ALTER TABLE spec_snapshots ADD CONSTRAINT spec_snapshots_source_content_hash_key
    UNIQUE (spec_source_id, content_hash);
ALTER TABLE sdk_versions DROP CONSTRAINT sdk_versions_project_id_version_key;
ALTER TABLE sdk_versions ADD CONSTRAINT sdk_versions_source_version_key
    UNIQUE (spec_source_id, version);

CREATE INDEX generation_runs_source_created_idx ON generation_runs (spec_source_id, created_at DESC);
CREATE INDEX sdk_versions_source_created_idx ON sdk_versions (spec_source_id, created_at DESC);
```

The two dropped constraint names are PostgreSQL's generated names for the unnamed `UNIQUE` clauses in `V3__runs.sql` and `V4__run_results.sql` (`V6` dropped `projects_org_id_repo_full_name_key` the same way). If `\d spec_snapshots` shows a different name in a local database, the database was not built by Flyway; do not change the migration.

Deploy note for the PR: no downtime. v1 instances that still run during the rollout insert without a source, and the fill and project triggers cover them. `ADD COLUMN`, `SET NOT NULL` and the constraint swaps take short ACCESS EXCLUSIVE locks on `generation_runs`, `spec_snapshots` and `sdk_versions` (full scans for `SET NOT NULL` and the new unique indexes; seconds at current scale), bounded by `lock_timeout`.

- [ ] **Step 3b: Implement the entities and finders** as listed under *Produces*. Add the `specSourceId` field to the three existing entities. Add the finders to the three existing repositories. Do not change `Project` (its `spec_path` mapping stays until SRC-10).

- [ ] **Step 4: Run it — expect PASS** (the stubs are empty, so the build and the v1 domain tests now pass)

  Run: `cd backend && ./gradlew :domain:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): V11 spec_sources table, backfill and per-source finders"`

### Task 2: Constraint, trigger and per-source finder tests

- [ ] **Step 1: Write the failing tests** (`SRC01SpecSourcesIT extends PostgresIT`; fixtures built with the v1 constructors, e.g. `new Project(null, org.getId(), "acme/api", "openapi.yaml", "main", OutputMode.APPEND, user.getId())`, `new GenerationRun(null, project.getId(), config.getId(), RunTrigger.MANUAL, false, t)`)

```java
@Test void slugUniquePerProject() {
  // two sources with slug "billing" in one project -> DataIntegrityViolationException on the second saveAndFlush
}
@Test void kindFieldsCheck_rejectsUrlWithSpecPath() {
  // kind URL, url "https://x.test/a.yaml", specPath "openapi.yaml" -> DataIntegrityViolationException
}
@Test void kindFieldsCheck_rejectsRepoFileWithAuthHeader() {
  // REPO_FILE with urlAuthHeaderEnc "vault:v1:x" -> DataIntegrityViolationException
}
@Test void slugFormat_rejectsUppercaseAndLeadingHyphen() {
  // slugs "Billing" and "-billing" each -> DataIntegrityViolationException
}
@Test void newProject_getsDefaultSourceFromTrigger() {
  // projects.saveAndFlush(project with spec path "openapi.yaml")
  // findDefault(project.getId()) present; specPath "openapi.yaml"; kind REPO_FILE; name "Default"; isDefault() true
  // its id matches ^[0-7][0-9A-HJKMNP-TV-Z]{25}$
}
@Test void newProjectWithoutSpecPath_getsNoTriggerSource() {
  // JdbcTemplate INSERT INTO projects (...) with spec_path NULL -> findDefault(id) empty (SRC-10 bridge)
}
@Test void projectHardDelete_cascadesDefaultSource() {
  // project with its trigger-made default source and no runs; projects.deleteById + flush -> no FK error,
  // spec_sources row gone (the v1 cleanup and ProjectService.deleteProject path)
}
@Test void runWithoutSourceId_getsProjectDefaultFromTrigger() {
  // runs.saveAndFlush(new GenerationRun(null, project.getId(), config.getId(), MANUAL, false, t)); em.clear();
  // reload -> getSpecSourceId() equals findDefault(project.getId()).get().getId()
}
@Test void snapshotAndVersionWithoutSourceId_getDefaultFromTrigger() { }
@Test void explicitSourceId_isKeptByTrigger() {
  // run with setSpecSourceId(billing.getId()) -> reload -> billing id, not default
}
@Test void snapshotHash_uniquePerSourceNotPerProject() {
  // same content_hash in default and in a second REPO_FILE source of the project -> both saved
  // same content_hash twice in the same source -> DataIntegrityViolationException
}
@Test void sdkVersion_uniquePerSourceNotPerProject() {
  // version "1.0.0" in default and in a second source -> both saved; a repeat in one source -> violation
}
@Test void findLastSuccessfulNonDryRunBySpecSourceId_ignoresOtherSources() {
  // default source: SUCCESS at t1; second source: SUCCESS at t2 (later) -> default lookup returns t1's run
}
@Test void existsBySpecSourceIdAndVersion_scopesToSource() {
  // "2.0.0" released in source B only -> existsBySpecSourceIdAndVersion(A, "2.0.0") false, (B) true
}
@Test void tagPrefix_defaultKeepsV1Names_otherSourcesAreSlugged() {
  // default: tagPrefix("sdk") "sdk/v", tagPrefix("mcp") "mcp/v"; slug "billing": "billing/sdk/v", "billing/mcp/v"
}
```

Create the second source with `new SpecSource(null, project.getId(), "Billing", "billing", SpecSourceKind.REPO_FILE, "specs/billing.yaml", null)`.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01SpecSourcesIT'`

- [ ] **Step 3: Implement** — the migration and entities from Task 1 should make these pass. Adjust only the test setup, not the schema, unless a test shows the schema is wrong.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01SpecSourcesIT'`

- [ ] **Step 5: Commit**: `git commit -m "test(domain): spec source constraints, triggers and per-source finders"`

### Task 3: Backfill proof on a populated v1 database

- [ ] **Step 1: Write the failing test** (`SRC01BackfillIT`, plain class in `dev.emitkit.domain`, uses `PostgresIT.POSTGRES`)

```java
@Test void backfill_createsDefaultSourceAndLinksHistory() {
  // 1. CREATE DATABASE src01_backfill on the shared container (DriverManager, the container's user).
  // 2. Flyway.configure().dataSource(<same host, db src01_backfill>).target(MigrationVersion.fromVersion("8")).load().migrate();
  // 3. Insert v1 rows with JdbcTemplate, ids from Ids.newUlid():
  //    - users, organizations, three projects: P1 (spec_path "openapi.yaml"), P2 (spec_path "specs/api.json",
  //      soft-deleted: deleted_at = now()), P3 (no rows at all)
  //    - project_configs for P1 and P2
  //    - generation_runs: two for P1 (status SUCCESS, one with dry_run = true), one for P2
  //    - spec_snapshots: one for P1 (content_hash "h1", api_model '{}'), one for P2 (content_hash "h1" too, api_model '{}')
  //    - sdk_versions: one for P1 (version "1.0.0", run_id = a P1 run), one for P2 ("1.0.0")
  // 4. Flyway.configure()...load().migrate();  // to latest
  // Assertions:
  //  - spec_sources has exactly one row per project (3 rows), each slug "default", kind REPO_FILE, name "Default"
  //  - each row's id = '0' || upper(substr(md5(project_id || ':default'), 1, 25)) and matches ^[0-7][0-9A-HJKMNP-TV-Z]{25}$
  //  - P1's row has spec_path "openapi.yaml"; P2's "specs/api.json" (soft-deleted project covered)
  //  - count(*) of generation_runs, spec_snapshots, sdk_versions WHERE spec_source_id IS NULL = 0
  //  - every generation_runs / spec_snapshots / sdk_versions row points at its own project's default source
  //  - information_schema: projects.spec_path still exists and is_nullable = 'YES';
  //    spec_source_id is_nullable = 'NO' on all three tables
  //  - pg_constraint: spec_snapshots_project_id_content_hash_key and sdk_versions_project_id_version_key absent,
  //    spec_snapshots_source_content_hash_key and sdk_versions_source_version_key present
  //  - a project inserted after the migration (JdbcTemplate INSERT into projects with a spec_path) has its default row
  // Drop the database in @AfterAll.
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01BackfillIT'`

- [ ] **Step 3: Implement** — no new code is needed beyond Task 1. If the test shows the backfill misses rows, fix the migration, not the test.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01BackfillIT'`, then the whole v1 suite: `cd backend && ./gradlew test`

- [ ] **Step 5: Commit**: `git commit -m "test(domain): backfill proof for V11 spec sources"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the full v1 suite, unchanged. v1 tests insert runs, snapshots and versions without a source (the fill trigger covers them) and hard-delete projects (the cascade covers them).
- [ ] `backfill_createsDefaultSourceAndLinksHistory` passes in `SRC01BackfillIT`.
- [ ] Flag: none. The migration is invisible to users.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
- [ ] PR description notes: SRC-10 drops the four triggers and two functions together with `projects.spec_path`; `projects.spec_path` is nullable from V11 on; new tables that reference `spec_sources(id)` should use `ON DELETE CASCADE` (SRC-02 deletes sources).
