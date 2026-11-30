# SRC-08 · Web: spec source switcher

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A source switcher in the project header that sets `?source=slug` and filters the Editor, Diff, Runs and Versions tabs by it.

**Lane:** WEB · **Depends on:** [SRC-02](SRC-02-spec-sources-api.md), [SRC-03](SRC-03-scope-endpoints-by-source.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/src-08`

**Spec:** v2 §3 (UI), §10 (`/projects/$id/*` row) · **Flag:** `MULTI_SPEC` (switcher hidden when off; the tabs then behave as v1)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create:
  - `frontend/src/features/spec-sources/SourceSwitcher.tsx`: the header control (a `Select` from `frontend/src/ui`)
  - `frontend/src/features/spec-sources/source-param.ts`: `sourceSearchSchema` (zod), `selectedSourceSlug(search)`, and `withSource(to, slug)`
  - `frontend/src/features/spec-sources/api.ts`: `specSourcesQuery(projectId)` for `GET /projects/{id}/spec-sources`
  - `frontend/src/features/spec-sources/index.ts`
  - `frontend/src/features/spec-sources/source-switcher.test.tsx`
  - `frontend/src/test/msw/handlers/spec-sources.ts`
- Modify:
  - `frontend/src/features/project-overview/ProjectLayout.tsx`: mount the switcher in the header; pass `search` to the tab links
  - `frontend/src/ui/RouteTabs.tsx`: accept an optional `search` per tab (add it if missing; no change when it is already there)
  - `frontend/src/routes/_app/projects/$id/editor.tsx`, `diff.tsx`, `runs.tsx`, `versions.tsx`: `validateSearch` with `sourceSearchSchema`; read the slug with `selectedSourceSlug`
  - `frontend/src/features/spec-editor/api.ts`, `SpecEditor.tsx`: `specQuery(projectId, specSource)`; read-only mode and the "fetched from" note for URL sources
  - `frontend/src/features/spec-diff/api.ts` and `SpecDiffPage.tsx`: pass `specSource`
  - `frontend/src/features/runs/api.ts` and `RunsPage.tsx`: pass `specSource`
  - `frontend/src/features/versions/api.ts` and `VersionsList.tsx`: pass `specSource`
  - `frontend/src/lib/api/queryKeys.ts`: source-aware keys for spec, runs, versions and diff
  - `frontend/src/test/msw/server.ts`: register the new handlers
- Test: `frontend/src/features/spec-sources/source-switcher.test.tsx`, and one new case in each of `spec-editor/spec-editor.test.tsx`, `versions/versions.test.tsx`, `runs/list.test.tsx`.

## Interfaces

- **Consumes** (backend, from the generated client `frontend/src/lib/api/generated/schema.d.ts`):
  - `GET /api/v1/projects/{id}/spec-sources` → `SpecSourceResponse[]`, each with `id`, `name`, `slug`, `kind` (`REPO_FILE | URL`), `specPath?`, `url?`, `packageSuffix?`, `urlAuthHeaderSet`, `lastFetch { status, at, runId }?`.
  - Query `specSource={sid}` (the source **id**, per SRC-03 and v2 §9) on the existing spec, diff, runs and versions endpoints. The URL carries the **slug**. The client maps slug → id with the list from `specSourcesQuery`, and sends no `specSource` while the list is loading (the backend then uses the `default` source).
  - Permission: `PROJECT_VIEW` from the existing `usePermission`.
  - Feature: `useFeature("MULTI_SPEC")` from FLAG-01 (`frontend/src/lib/features/`).
- **Produces:**
  - `sourceSearchSchema`: `z.object({ source: z.string().regex(/^[a-z0-9][a-z0-9-]{0,39}$/).optional() })`. Route `validateSearch` uses it. A missing or invalid value means `default`.
  - `selectedSourceSlug(search: { source?: string }): string` returns `search.source ?? "default"`.
  - `withSource(to: string, slug: string)` returns `{ to, search: { source: slug } }`, and `source` is omitted when the slug is `default` so v1 URLs stay clean.
  - `<SourceSwitcher projectId={string} value={string} onChange={(slug: string) => void} />`. It is rendered only when `sources.length > 1` and `MULTI_SPEC` is on.
  - Query keys: `qk.projects.spec(projectId, slug)`, `qk.projects.specSources(projectId)`, `qk.runs.list(projectId, slug)`, `qk.versions.list(projectId, slug)`.
  - `specQuery(projectId, specSource)` (SpecEditor, SRC-08 owns this signature change).
  - Editor for a URL source: read-only CodeMirror, banner text `This spec is fetched from {url}`, and a Run button that starts a run for that source.

## Tasks

### Task 1: Source param helpers, switcher, header mount

- [ ] **Step 1: Write the failing test**

```tsx
// source-switcher.test.tsx
test("switcher is hidden when the project has one source", async () => { });
test("switcher is hidden when MULTI_SPEC is off", async () => { });
test("selecting a source writes ?source=slug and keeps the other params", async () => { });
test("default source is written without ?source", async () => { });
test("unknown slug in the URL falls back to default", async () => { });
test("switcher shows the four data states: loading, error, empty, data", async () => { });
test("tab links keep ?source= across Editor, Diff, Runs and Versions", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `frontend/`, Node 22): `pnpm vitest run src/features/spec-sources`

- [ ] **Step 3: Implement**

  `source-param.ts` holds the schema, `selectedSourceSlug` and `withSource`. `SourceSwitcher` uses `Select` from `@/ui`, and its `onChange` navigates with `useNavigate({ search: (prev) => ({ ...prev, source }) })`, dropping `source` when it is `default`. `ProjectLayout` reads the slug from the route search and mounts the switcher beside the repository name. Each tab link is built with `withSource`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/spec-sources`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): spec source switcher in the project header"`

### Task 2: Editor and Diff filtered by source, URL sources read-only

- [ ] **Step 1: Write the failing test**

```tsx
// spec-editor.test.tsx (new cases)
test("URL source opens read-only with the fetched-from note", async () => { });
test("URL source shows a Run button and no save button", async () => { });
test("REPO_FILE source keeps the editor writable", async () => { });
test("editor requests the spec for the selected source", async () => { /* MSW asserts specSource=<id> on the request */ });

// spec-diff/diff.test.tsx (new case)
test("diff requests use the selected source", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/spec-editor src/features/spec-diff`

- [ ] **Step 3: Implement**

  `specQuery(projectId, specSource)` puts the source into its query key. `SpecEditor` receives `source: SpecSourceResponse` as a prop from the route. When `kind === "URL"`, it renders the editor with `readOnly` and the note text `This spec is fetched from {url}`. The save button is removed and a Run button appears. The Run button calls the existing trigger hook with `specSourceId`. The diff page passes the source to its existing queries.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/spec-editor src/features/spec-diff`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): editor and diff follow the selected spec source"`

### Task 3: Runs and Versions filtered by source

- [ ] **Step 1: Write the failing test**

```tsx
// runs/list.test.tsx (new case)
test("runs list filters by the selected source", async () => { });

// versions/versions.test.tsx (new case)
test("versions list filters by the selected source", async () => { });
test("versions tab keeps tags per source in the list", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/runs src/features/versions`

- [ ] **Step 3: Implement**

  Add the source to the runs and versions API calls and their query keys. Pass the slug from the route search. Add the `source` search to the `runs.tsx` and `versions.tsx` route `validateSearch`. Keep both route files under 150 lines.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/runs src/features/versions` and then `pnpm vitest run`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): runs and versions filter by spec source"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-08`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. `pnpm vitest run` passes with `MULTI_SPEC` off.
- [ ] Off by default behind `MULTI_SPEC`: with the flag off, no switcher is shown and no `source` param is sent.
- [ ] Each data view shows the four states (loading, error, empty, data) in tests.
- [ ] PR description lists what this ticket **Produces**: `sourceSearchSchema`, `selectedSourceSlug`, `withSource`, `SourceSwitcher`, and the new query keys.
