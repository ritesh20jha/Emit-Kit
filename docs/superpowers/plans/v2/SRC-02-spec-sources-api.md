# SRC-02 · Spec-source CRUD API

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the REST API that lists, creates, edits and removes a project's spec sources, with a usage count for the removal confirmation.

**Lane:** API · **Depends on:** [SRC-01](SRC-01-spec-sources-schema.md), [FLAG-01](FLAG-01-feature-flags.md) · **Size budget:** ~700 changed lines (hard limit 1000) · **Branch:** `ticket/src-02`

**Spec:** v2 §3 (Data model, Spec from URL), §9 (spec-sources rows) · **Flag:** `MULTI_SPEC` (creating a `kind=URL` source also needs `SPEC_URL`)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/api-app/src/main/java/dev/emitkit/api/projects/SpecSourceController.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/projects/SpecSourceService.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/projects/SpecSourceView.java` (response record, includes `LastFetch`)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/projects/CreateSpecSourceRequest.java`, `UpdateSpecSourceRequest.java`, `SpecSourceUsage.java`
- Modify: `backend/domain/src/main/java/dev/emitkit/domain/GenerationRunRepository.java` (add `findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc`; the delete queries as `@Modifying` methods)
- No new `ErrorCode`: this ticket reuses `CONFLICT`, `VALIDATION_FAILED` and `NOT_FOUND`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/projects/SRC02SpecSourcesIT.java`
- Contract: `scripts/export-openapi.sh` output and the regenerated `frontend/src/lib/api/generated/schema.d.ts` in the same PR

## Interfaces

- **Consumes:**
  - From SRC-01: `SpecSource` (constructor, setters, `isDefault()`, `DEFAULT_SLUG`), `SpecSourceKind`, `SpecSourceRepository.findByProjectIdAndSlug`, `findByProjectIdOrderByCreatedAtAscIdAsc`, `findDefault`. `GenerationRun.getSpecSourceId()`, `SpecSnapshot`, `SdkVersion` `spec_source_id` columns.
  - From FLAG-01: `@RequiresFlag(FeatureFlag.MULTI_SPEC)` on the controller, `@RequiresFlag(FeatureFlag.SPEC_URL)` on the create method when `kind=URL`. Until FLAG-01 merges, this ticket cannot start.
  - `ProjectAccess.require(projectId, Permission)` returns `Project`. Permissions: `PROJECT_VIEW` (reads), `CONFIG_EDIT` (writes).
  - `SecretCipher.encrypt(String plaintext, SecretContext ctx)`, with `new SecretContext("spec_sources", "url_auth_header_enc", sourceId)`.
  - `AppException(ErrorCode, String detail, Map<String,Object> extra, Throwable cause)`.
- **Produces:** the endpoints below. Every request and response is JSON. Errors are RFC 9457 Problem Details.

| Method & path | Permission | Success | Errors |
|---|---|---|---|
| `GET /api/v1/projects/{id}/spec-sources` | `PROJECT_VIEW` | 200 `SpecSourceView[]`, default first then by `createdAt` | 404 unknown or non-member project |
| `POST /api/v1/projects/{id}/spec-sources` | `CONFIG_EDIT` | 201 `SpecSourceView` | 400 `VALIDATION_FAILED`; 409 `CONFLICT` (slug taken) |
| `PATCH /api/v1/spec-sources/{sid}` | `CONFIG_EDIT` | 200 `SpecSourceView` | 400 `VALIDATION_FAILED`; 404 unknown or foreign source |
| `DELETE /api/v1/spec-sources/{sid}?confirm=true` | `CONFIG_EDIT` | 204 | 409 `CONFLICT` for `default`; 409 with `{runs, versions}` when `confirm` is absent |
| `GET /api/v1/spec-sources/{sid}/usage` | `PROJECT_VIEW` | 200 `SpecSourceUsage` | 404 |

`SpecSourceView` (JSON, camelCase):

```json
{
  "id": "01J…", "projectId": "01J…", "name": "Billing API", "slug": "billing-api",
  "kind": "URL", "specPath": null, "url": "https://example.com/billing.yaml",
  "urlAuthHeaderSet": true, "packageSuffix": "billing",
  "isDefault": false, "createdAt": "2026-11-29T10:00:00Z",
  "lastFetch": { "status": "SUCCESS", "at": "2026-11-29T10:05:00Z", "runId": "01J…" }
}
```

`lastFetch` is `null` when the source has no run. `status` is the run's `RunStatus` name. `at` is the run's `createdAt`. The header value is never returned: `urlAuthHeaderSet` is the only trace of it.

`POST` body: `{ "name": string (1–100 chars), "slug": string, "kind": "REPO_FILE" | "URL", "specPath"?: string, "url"?: string, "urlAuthHeader"?: string, "packageSuffix"?: string | null }`.

`PATCH` body: any subset of `name`, `specPath`, `url`, `urlAuthHeader`, `packageSuffix`. `urlAuthHeader` absent means keep; `""` means clear. `slug` and `kind` in a PATCH body are a 400 `VALIDATION_FAILED`.

`SpecSourceUsage`: `{ "runs": int, "versions": int }`. `runs` counts `generation_runs` with this `spec_source_id`; `versions` counts `sdk_versions` with it.

Validation (in `SpecSourceService`, before any write):
- `slug` matches `^[a-z0-9][a-z0-9-]{0,39}$`. The value `default` is a 400 (`reserved`) on create.
- `REPO_FILE`: `specPath` required, non-blank, at most 255 chars; `url` and `urlAuthHeader` must be absent.
- `URL`: `url` required; scheme `https`, or `http` only when the active Spring profile is `dev`; `specPath` must be absent. `urlAuthHeader` optional.
- `packageSuffix`: `^[a-z0-9-]{1,30}$` or null.
- A slug taken in the same project → 409 `CONFLICT`.

Deletion of a source (`DELETE ... ?confirm=true`), in one transaction, in this order, so the foreign keys hold: `sdk_versions` of the source, `run_artifacts`, `lint_results`, `run_approvals`, `generation_run_logs` of its runs; then `generation_runs` of the source (null out `parent_run_id` first where it points into the deleted set); then `spec_snapshots` of the source; then the `spec_sources` row. Artifacts in object storage are left for `RetentionJob`. Note this in the PR.

## Tasks

### Task 1: Contract DTOs and the list and create endpoints

- [ ] **Step 1: Write the failing test** (`SRC02SpecSourcesIT`, extends the api-app Postgres test base used by `PRJ03ProjectCrudIT`)

```java
@Test void list_defaultSourceFirst_withLastFetchNull() { }
@Test void create_restSource_returns201AndKeepsSlug() {
  // POST {"name":"Billing API","slug":"billing","kind":"REPO_FILE","specPath":"specs/billing.yaml"}
  // -> 201; body.slug "billing", body.isDefault false, body.specPath "specs/billing.yaml"
}
@Test void create_urlSource_storesHeaderEncryptedAndReturnsFlagOnly() {
  // POST {"name":"Ext","slug":"ext","kind":"URL","url":"https://example.com/a.yaml","urlAuthHeader":"Bearer t0k"}
  // -> 201; body.urlAuthHeaderSet true; body has no "urlAuthHeader" key
  // DB row: url_auth_header_enc not null, not equal to "Bearer t0k"
}
@Test void create_httpUrl_outsideDevProfile_returns400() { }
@Test void create_httpUrl_inDevProfile_isAccepted() { }
@Test void create_slugDefault_returns400() { }
@Test void create_duplicateSlug_returns409() { }
@Test void create_restWithoutSpecPath_returns400() { }
@Test void create_urlWithSpecPath_returns400() { }
@Test void create_viewerRole_returns403() { }
@Test void multiSpecFlagOff_returns404() { }
@Test void create_urlKindWithSpecUrlFlagOff_returns404() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SRC02*'`

- [ ] **Step 3: Implement**
  - `SpecSourceView` record with the fields above; a static factory `SpecSourceView.of(SpecSource source, LastFetch lastFetch)` where `urlAuthHeaderSet = source.getUrlAuthHeaderEnc() != null`.
  - `SpecSourceController` at `/api/v1/projects/{id}/spec-sources` (GET, POST) and `/api/v1/spec-sources` (PATCH, DELETE, usage), both under `@RequiresFlag(FeatureFlag.MULTI_SPEC)`. The create method also carries `@RequiresFlag(FeatureFlag.SPEC_URL)` when the body's `kind` is `URL`, enforced in the service so the flag check can see the body.
  - `SpecSourceService.create(projectId, request)`:
    1. `projectAccess.require(projectId, Permission.CONFIG_EDIT)`.
    2. Validate (rules above).
    3. `new SpecSource(null, projectId, name, slug, kind, specPath, url)` first, so its id exists before encryption. Then `source.setUrlAuthHeaderEnc(cipher.encrypt(header, new SecretContext("spec_sources", "url_auth_header_enc", source.getId())))` and `setPackageSuffix`.
    4. Save. A duplicate slug is caught by the `UNIQUE (project_id, slug)` violation and mapped to 409 `CONFLICT`, after a `findByProjectIdAndSlug` check that gives the same answer without the exception.
  - `lastFetch` comes from `GenerationRunRepository.findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(sourceId)` (add it: `Optional<GenerationRun>`).
  - Never put `urlAuthHeader` in a log line, a Problem Details `detail`, or an audit row.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SRC02*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): spec source list and create endpoints"`

### Task 2: Edit, remove, usage and the default guard

- [ ] **Step 1: Write the failing test**

```java
@Test void patch_renamesAndSetsPackageSuffix() { }
@Test void patch_slugInBody_returns400() { }
@Test void patch_urlAuthHeaderEmptyString_clearsHeader() { }
@Test void patch_urlAuthHeaderAbsent_keepsHeader() { }
@Test void delete_defaultSource_returns409() { }
@Test void delete_withoutConfirm_returns409WithCounts() {
  // one run and one version belong to source "ext"
  // -> 409; body.extra.runs == 1, body.extra.versions == 1; nothing deleted
}
@Test void delete_withConfirm_removesRunsVersionsSnapshotsAndSource() {
  // same data; DELETE ?confirm=true -> 204; source row gone; the run, version and snapshot rows gone;
  // default source's rows untouched
}
@Test void usage_returnsCounts() { }
@Test void foreignSource_returns404() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SRC02*'`

- [ ] **Step 3: Implement**
  - `PATCH` applies the fields present in the request. Rejects `slug` and `kind` in the body.
  - `DELETE` looks up the source, then `projectAccess.require(source.getProjectId(), CONFIG_EDIT)`. A non-member gets 404 (`NOT_FOUND`), so a foreign source id does not leak. Default source: 409 `CONFLICT`, message "the default spec source cannot be removed".
  - Without `confirm=true`: count runs and versions. If either is > 0, return 409 `CONFLICT` with `extra = {runs, versions}`. If both are 0, delete without confirmation.
  - With `confirm=true`: run the ordered delete from *Produces* in one `@Transactional` method. Use repository `@Modifying` queries; do not load every run into memory.
  - `usage` uses the same counts.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :api-app:test --tests '*SRC02*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(api): edit, remove and usage for spec sources"`

### Task 3: Contract export

- [ ] **Step 1: Write the failing check**

  Run: `scripts/export-openapi.sh && git diff --exit-code -- frontend/openapi.json frontend/src/lib/api/generated/` — this must **fail** before the regenerated files are committed, because the new endpoints are missing from them.

- [ ] **Step 2: Run it — expect FAIL** (the diff is not empty)

- [ ] **Step 3: Implement**: run `scripts/export-openapi.sh`, then regenerate the TypeScript client the way the repo does (see `frontend/package.json` script for the generator). Commit the regenerated `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts`.

- [ ] **Step 4: Run it — expect PASS**: rerun the diff check; it must be empty.

- [ ] **Step 5: Commit**: `git commit -m "chore(api): export OpenAPI and regenerate the TS client for spec sources"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] With `MULTI_SPEC` off, every endpoint above returns 404. With it on, the default source is visible and the URL-kind create also needs `SPEC_URL`.
- [ ] `frontend/openapi.json` and the generated TS client are regenerated in the same PR.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
