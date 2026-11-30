# SRC-01 · Migration: spec_sources + backfill

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add Flyway migration `V11__spec_sources` (table `spec_sources`, backfill of one `default` source per project, `spec_source_id` on runs, snapshots and versions) with the entities and repository finders that SRC-02 to SRC-05 use. v1 behaviour does not change.

**Lane:** CORE · **Depends on:** — · **Size budget:** ~600 changed lines (hard limit 1000) · **Branch:** `ticket/src-01`

**Spec:** v2 §3 (Data model), §9 (API additions) · **Flag:** none (schema only; nothing user-visible changes)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V11__spec_sources.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/SpecSource.java`, `SpecSourceKind.java`, `SpecSourceRepository.java`
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRun.java` (field `specSourceId`, getter, setter)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/SpecSnapshot.java` (field `specSourceId`, getter, setter)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/SdkVersion.java` (field `specSourceId`, getter, setter)
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRunRepository.java`, `SpecSnapshotRepository.java`, `SdkVersionRepository.java` (the `...BySpecSourceId` finders below)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/SRC01SpecSourcesIT.java` (extends `PostgresIT`)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/SRC01BackfillIT.java` (plain class, own database)

## Interfaces

- **Consumes:** `projects(id, spec_path, created_at)`, `generation_runs`, `spec_snapshots`, `sdk_versions` from V2–V8. `BaseEntity` (DB-01). `Ids.newUlid()` is not used by SQL (see the id rule below).
- **Produces:**

**Table `spec_sources`** (exactly v2 §3, plus the `CHECK`s that enforce its rules):

| Column | Type | Notes |
|---|---|---|
| `id` | `varchar(26)` PK | ULID from Java; backfill and trigger use the id rule below |
| `project_id` | `varchar(26)` NOT NULL FK `projects(id)` | |
| `name` | `varchar(255)` NOT NULL | display name; the backfilled row is `Default` |
| `slug` | `varchar(40)` NOT NULL | `CHECK (slug ~ '^[a-z0-9][a-z0-9-]{0,39}$')`; `UNIQUE (project_id, slug)`; `default` is reserved for the backfilled row |
| `kind` | `varchar(16)` NOT NULL | `CHECK (kind IN ('REPO_FILE','URL'))` |
| `spec_path` | `varchar(255)` NULL | REPO_FILE only |
| `url` | `varchar(2048)` NULL | URL only |
| `url_auth_header_enc` | `text` NULL | URL only; written through `SecretCipher` in SRC-02 |
| `package_suffix` | `varchar(30)` NULL | `CHECK (package_suffix IS NULL OR package_suffix ~ '^[a-z0-9-]{1,30}$')` |
| `created_at` | `timestamptz` NOT NULL | |

`CONSTRAINT spec_sources_kind_fields_check`: `REPO_FILE` requires `spec_path NOT NULL`, `url NULL`, `url_auth_header_enc NULL`; `URL` requires `url NOT NULL`, `spec_path NULL`.

**Id rule (SQL side).** The backfill and the project trigger derive the default source id as `substr(md5(<project_id> || ':default'), 1, 26)`. md5 gives 32 hex characters, which are valid ULID characters. Any other id comes from `Ids.newUlid()`.

**Columns added** (all `varchar(26) NOT NULL REFERENCES spec_sources (id)`): `generation_runs.spec_source_id`, `spec_snapshots.spec_source_id`, `sdk_versions.spec_source_id`. Each is backfilled to its project's `default` source.

**Constraints and indexes after the migration:**
- `spec_snapshots`: the v1 `UNIQUE (project_id, content_hash)` is dropped; `UNIQUE (spec_source_id, content_hash)` is added as `spec_snapshots_source_content_hash_key`.
- `sdk_versions`: the v1 `UNIQUE (project_id, version)` is dropped; `UNIQUE (spec_source_id, version)` is added as `sdk_versions_source_version_key`.
- `generation_runs (spec_source_id, created_at DESC)` index `generation_runs_source_created_idx`; `sdk_versions (spec_source_id, created_at DESC)` index `sdk_versions_source_created_idx`.
- `projects.spec_path` is kept. It is dropped in SRC-10.

**Triggers (the expand bridge).** v1 code and v1 tests insert runs, snapshots and versions without a source, and create projects without a source. Two behaviours make the `NOT NULL` safe until SRC-02 to SRC-05 set the column themselves:
1. `AFTER INSERT ON projects` creates the project's `default` row (`REPO_FILE`, `spec_path = NEW.spec_path`, `created_at = NEW.created_at`).
2. `BEFORE INSERT` on `generation_runs`, `spec_snapshots` and `sdk_versions` fills a NULL `spec_source_id` with the project's `default` source id.

Both are `plpgsql` functions: `emitkit_create_default_spec_source()` and `emitkit_fill_spec_source_id()`. SRC-10 drops them with the `spec_path` column.

**Java:**
- `enum SpecSourceKind { REPO_FILE, URL }`, mapped `@Enumerated(STRING)`.
- `SpecSource extends BaseEntity`, `@Table("spec_sources")`:
  - constant `public static final String DEFAULT_SLUG = "default";`
  - constructor `SpecSource(String id, String projectId, String name, String slug, SpecSourceKind kind, @Nullable String specPath, @Nullable String url)`. The `id` may be `null` for a generated ULID. Fields are checked with `Objects.requireNonNull` on `projectId`, `name`, `slug`, `kind`.
  - getters for every column; `getCreatedAt()` (`@CreationTimestamp`, `updatable = false`).
  - setters for `name`, `specPath`, `url`, `urlAuthHeaderEnc`, `packageSuffix`. `slug`, `kind` and `projectId` have no setter: a slug is part of output paths and tag names, so it does not change after creation.
  - `boolean isDefault()`: `slug` equals `DEFAULT_SLUG`.
  - `String tagPrefix(String product)`: returns `"sdk/v"` (or `"mcp/v"`) for the default source, and `slug + "/sdk/v"` (or `slug + "/mcp/v"`) for every other source. Used by SRC-04 and SRC-05 so the tag names live in one place.
- `GenerationRun`, `SpecSnapshot`, `SdkVersion`: `String specSourceId` field, `@Column(name = "spec_source_id", length = 26, updatable = false)`, `getSpecSourceId()`, `setSpecSourceId(String)`. The field is `null` after `persist()` unless it was set. Reload the row to read the value the trigger filled.
- `SpecSourceRepository extends JpaRepository<SpecSource, String>`:
  - `Optional<SpecSource> findByProjectIdAndSlug(String projectId, String slug)`
  - `List<SpecSource> findByProjectIdOrderByCreatedAtAscIdAsc(String projectId)`
  - `default Optional<SpecSource> findDefault(String projectId)`: `findByProjectIdAndSlug(projectId, SpecSource.DEFAULT_SLUG)`
- Finders added (names exact, used by SRC-03 and SRC-04):
  - `SpecSnapshotRepository`: `Optional<SpecSnapshot> findBySpecSourceIdAndContentHash(String specSourceId, String contentHash)`; `List<SpecSnapshot> findBySpecSourceIdOrderByCreatedAtDesc(String specSourceId)`; `List<SpecSnapshotSummary> findTop100BySpecSourceIdOrderByCreatedAtDescIdDesc(String specSourceId)`.
  - `SdkVersionRepository`: `List<SdkVersion> findBySpecSourceIdOrderByCreatedAtDesc(String specSourceId)`; `Optional<SdkVersion> findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(String specSourceId)`; `boolean existsBySpecSourceIdAndVersion(String specSourceId, String version)`.
  - `GenerationRunRepository`: `Optional<GenerationRun> findFirstBySpecSourceIdAndStatusAndDryRunFalseOrderByCreatedAtDescIdDesc(String specSourceId, RunStatus status)`; `default Optional<GenerationRun> findLastSuccessfulNonDryRunBySpecSourceId(String specSourceId)`. The name carries the suffix because `findLastSuccessfulNonDryRun(String)` already takes a project id, and two overloads with one erasure cannot coexist.
- The v1 project-scoped finders stay unchanged.

## Tasks

### Task 1: Migration V11 and the backfill

- [ ] **Step 1: Write the failing test**

Add the backfill stub from Task 3 in `SRC01BackfillIT`:

```java
@Test void backfill_createsDefaultSourceAndLinksHistory() { }
```

Also add the constraint and trigger stubs from Task 2 in `SRC01SpecSourcesIT`:

```java
@Test void slugUniquePerProject() { }
@Test void kindFieldsCheck_rejectsUrlWithSpecPath() { }
@Test void slugFormat_rejectsUppercaseAndLeadingHyphen() { }
@Test void newProject_getsDefaultSourceFromTrigger() { }
@Test void runWithoutSourceId_getsProjectDefaultFromTrigger() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01*'`

- [ ] **Step 3: Implement the migration**

Write `V11__spec_sources.sql` in this order. Each statement is in one place so the order is easy to review:

```sql
-- Spec sources: one or more API specs per project (spec v2 §3). Expand-only: projects.spec_path stays.
-- Conventions as in V3__runs.sql.

CREATE TABLE spec_sources (
    id                  varchar(26)  PRIMARY KEY,
    project_id          varchar(26)  NOT NULL REFERENCES projects (id),
    name                varchar(255) NOT NULL,
    slug                varchar(40)  NOT NULL CONSTRAINT spec_sources_slug_check
                            CHECK (slug ~ '^[a-z0-9][a-z0-9-]{0,39}$'),
    kind                varchar(16)  NOT NULL CONSTRAINT spec_sources_kind_check
                            CHECK (kind IN ('REPO_FILE', 'URL')),
    spec_path           varchar(255),
    url                 varchar(2048),
    url_auth_header_enc text,
    package_suffix     varchar(30)  CONSTRAINT spec_sources_package_suffix_check
                            CHECK (package_suffix IS NULL OR package_suffix ~ '^[a-z0-9-]{1,30}$'),
    created_at          timestamptz  NOT NULL,
    UNIQUE (project_id, slug),
    CONSTRAINT spec_sources_kind_fields_check CHECK (
        (kind = 'REPO_FILE' AND spec_path IS NOT NULL AND url IS NULL AND url_auth_header_enc IS NULL)
        OR (kind = 'URL' AND url IS NOT NULL AND spec_path IS NULL))
);

-- Every new project gets its default source, so no code path has to create it.
CREATE FUNCTION emitkit_create_default_spec_source() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO spec_sources (id, project_id, name, slug, kind, spec_path, created_at)
    VALUES (substr(md5(NEW.id || ':default'), 1, 26), NEW.id, 'Default', 'default',
            'REPO_FILE', NEW.spec_path, NEW.created_at);
    RETURN NULL;
END;
$$;
CREATE TRIGGER projects_default_spec_source AFTER INSERT ON projects
    FOR EACH ROW EXECUTE FUNCTION emitkit_create_default_spec_source();

-- Backfill: one default source per project. Soft-deleted projects are included, since their runs stay.
INSERT INTO spec_sources (id, project_id, name, slug, kind, spec_path, created_at)
SELECT substr(md5(p.id || ':default'), 1, 26), p.id, 'Default', 'default', 'REPO_FILE',
       p.spec_path, p.created_at
FROM projects p;

ALTER TABLE generation_runs ADD COLUMN spec_source_id varchar(26) REFERENCES spec_sources (id);
ALTER TABLE spec_snapshots  ADD COLUMN spec_source_id varchar(26) REFERENCES spec_sources (id);
ALTER TABLE sdk_versions    ADD COLUMN spec_source_id varchar(26) REFERENCES spec_sources (id);

-- One UPDATE per table. At current scale this is fine; for a large table, batch it by id range first.
UPDATE generation_runs r SET spec_source_id = s.id
FROM spec_sources s
WHERE s.project_id = r.project_id AND s.slug = 'default' AND r.spec_source_id IS NULL;
-- same UPDATE for spec_snapshots and sdk_versions

ALTER TABLE generation_runs ALTER COLUMN spec_source_id SET NOT NULL;
ALTER TABLE spec_snapshots  ALTER COLUMN spec_source_id SET NOT NULL;
ALTER TABLE sdk_versions    ALTER COLUMN spec_source_id SET NOT NULL;

-- Fill a NULL source on insert, so v1 code and v1 tests keep inserting without one.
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
-- same trigger for spec_snapshots and sdk_versions

ALTER TABLE spec_snapshots DROP CONSTRAINT spec_snapshots_project_id_content_hash_key;
ALTER TABLE spec_snapshots ADD CONSTRAINT spec_snapshots_source_content_hash_key
    UNIQUE (spec_source_id, content_hash);
ALTER TABLE sdk_versions DROP CONSTRAINT sdk_versions_project_id_version_key;
ALTER TABLE sdk_versions ADD CONSTRAINT sdk_versions_source_version_key
    UNIQUE (spec_source_id, version);

CREATE INDEX generation_runs_source_created_idx ON generation_runs (spec_source_id, created_at DESC);
CREATE INDEX sdk_versions_source_created_idx ON sdk_versions (spec_source_id, created_at DESC);
```

Deploy note for the PR: the migration needs no downtime. v1 instances that still run insert without a source, and the fill trigger covers them. The `ALTER TABLE` statements take short ACCESS EXCLUSIVE locks.

- [ ] **Step 3b: Implement the entities and finders** as listed under *Produces*. Add the `specSourceId` field to the three existing entities. Add the finders to the three existing repositories.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): V11 spec_sources table, backfill and per-source finders"`

### Task 2: Constraint, trigger and per-source finder tests

- [ ] **Step 1: Write the failing tests** (`SRC01SpecSourcesIT extends PostgresIT`)

```java
@Test void slugUniquePerProject() {
  // two sources named "billing" in one project -> DataIntegrityViolationException on the second saveAndFlush
}
@Test void kindFieldsCheck_rejectsUrlWithSpecPath() {
  // kind URL, url "https://x.test/a.yaml", specPath "openapi.yaml" -> DataIntegrityViolationException
}
@Test void slugFormat_rejectsUppercaseAndLeadingHyphen() {
  // slugs "Billing" and "-billing" each -> DataIntegrityViolationException
}
@Test void newProject_getsDefaultSourceFromTrigger() {
  // projects.saveAndFlush(new Project(null, org, "acme/api", "openapi.yaml", "main", APPEND, user))
  // findDefault(project.getId()) present; specPath "openapi.yaml"; kind REPO_FILE; isDefault() true
}
@Test void runWithoutSourceId_getsProjectDefaultFromTrigger() {
  // runs.saveAndFlush(new GenerationRun(null, project, config, MANUAL, false, t)); em.clear();
  // reload -> getSpecSourceId() equals findDefault(project).getId()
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
```

Create the second source with `new SpecSource(null, project.getId(), "Billing", "billing", SpecSourceKind.REPO_FILE, "specs/billing.yaml", null)`.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01SpecSourcesIT'`

- [ ] **Step 3: Implement** — the migration and entities from Task 1 should make these pass. Adjust only the test setup, not the schema.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01SpecSourcesIT'`

- [ ] **Step 5: Commit**: `git commit -m "test(domain): spec source constraints, triggers and per-source finders"`

### Task 3: Backfill proof on a populated v1 database

- [ ] **Step 1: Write the failing test** (`SRC01BackfillIT`, plain class in `dev.emitkit.domain`, uses `PostgresIT.POSTGRES`)

```java
@Test void backfill_createsDefaultSourceAndLinksHistory() {
  // 1. CREATE DATABASE src01_backfill on the shared container (via DriverManager, superuser).
  // 2. Flyway.configure().dataSource(<same host, db src01_backfill>).target(MigrationVersion.fromVersion("8")).load().migrate();
  // 3. Insert v1 rows with JdbcTemplate, ids from Ids.newUlid():
  //    - users, organizations, two projects P1 (spec_path "openapi.yaml") and P2 (spec_path "specs/api.json", soft-deleted: deleted_at = now())
  //    - project_configs for P1 and P2
  //    - generation_runs: two for P1 (status SUCCESS, one with dry_run = true), one for P2
  //    - spec_snapshots: one for P1 (content_hash "h1", api_model '{}'), one for P2
  //    - sdk_versions: one for P1 (version "1.0.0", run_id = a P1 run), one for P2
  //    - a third project P3 with no rows at all
  // 4. Flyway.configure()...load().migrate();  // to latest
  // Assertions:
  //  - spec_sources has exactly one row per project (3 rows), each slug "default", kind REPO_FILE
  //  - spec_sources for P1 has spec_path "openapi.yaml"; for P2 "specs/api.json" (soft-deleted project covered)
  //  - count(*) of generation_runs, spec_snapshots, sdk_versions WHERE spec_source_id IS NULL = 0
  //  - every generation_runs / spec_snapshots / sdk_versions row points at its project's default source
  //  - projects.spec_path column still exists
  //  - a project inserted after the migration (JdbcTemplate INSERT into projects) has its default row
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01BackfillIT'`

- [ ] **Step 3: Implement** — no new code is needed beyond Task 1. If the test shows the backfill misses rows, fix the migration, not the test.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests '*SRC01BackfillIT'`

- [ ] **Step 5: Commit**: `git commit -m "test(domain): backfill proof for V11 spec sources"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. v1 tests insert runs, snapshots and versions without a source; the fill trigger covers them.
- [ ] `backfill_createsDefaultSourceAndLinksHistory` passes in `SRC01BackfillIT`.
- [ ] Flag: none. The migration is invisible to users.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
- [ ] PR description notes that SRC-10 drops the two triggers and their functions together with `projects.spec_path`.
