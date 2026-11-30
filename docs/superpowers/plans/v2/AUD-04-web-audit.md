# AUD-04 · Web: audit log page

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The `/orgs/$orgId/audit` page: a filterable audit table with filters kept in the URL, load-more pagination, and a CSV export link for admins.

**Lane:** WEB · **Depends on:** [AUD-03](AUD-03-audit-query-api.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/aud-04`

**Spec:** v2 §10 (`/orgs/$orgId/audit`) · **Flag:** `AUDIT_LOG`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `frontend/src/routes/_app/orgs/$orgId/audit.tsx` (≤ 150 lines; it only reads params and renders the feature)
- Create: `frontend/src/features/audit/AuditPage.tsx`, `AuditTable.tsx`, `AuditFilterBar.tsx`, `schema.ts`, `api.ts`, `index.ts`
- Create: `frontend/src/ui/FilterBar.tsx`, `frontend/src/ui/FilterBar.stories.tsx` (new shared component, per the README)
- Create: `frontend/src/test/msw/handlers/audit.ts`
- Modify: `frontend/src/ui/index.ts` (export `FilterBar`)
- Modify: `frontend/src/lib/auth/permissions.ts` (add `"AUDIT_VIEW"` to the `Permission` union and to the ADMIN list, to match the backend)
- Modify: `frontend/src/lib/api/queryKeys.ts` (add `orgs.audit(orgId, filters)`)
- Modify: the MSW registration file that already registers `orgHandlers` (`frontend/src/test/msw/browser.ts`), so `audit` handlers run the same way
- Test: `frontend/src/features/audit/audit.test.tsx`

## Interfaces

- **Consumes** (from [AUD-03](AUD-03-audit-query-api.md)):
  - `GET /orgs/{orgId}/audit` with `actor`, `action`, `targetType`, `targetId`, `from`, `to`, `cursor`, `limit`. Response `{items, nextCursor}`.
  - `AuditEventView`: `{id, createdAt, actorType, actorId, action, targetType, targetId, metadata, ip, userAgent}`.
  - `GET /orgs/{orgId}/audit?format=csv` with the same filters, as a file download.
  - The generated types `components["schemas"]["AuditEventView"]`.
- **Consumes** (from [SHELL-01](SHELL-01-v2-navigation-shell.md)): the org settings and sidebar entry, and `useFeature` / `<Feature>` from FLAG-01.
- **Produces:**
  - Route `/orgs/$orgId/audit`, search params `actor`, `action`, `targetType`, `targetId`, `from`, `to` (all strings; empty means unset). `from` and `to` are `YYYY-MM-DD`.
  - `AUDIT_ACTIONS` in `schema.ts`. Its values are the action names from v2 §4.3 plus the ones later tickets add: `project.create`, `project.delete`, `config.update`, `spec.update`, `run.trigger`, `run.cancel`, `run.rerun`, `run.approve`, `run.reject`, `member.role_change`, `member.invite`, `member.remove`, `token.create`, `token.revoke`, `publish.credentials_update`, `notification.channel_update`.
  - `FilterBar` (`ui/`): props `{ fields: FilterField[]; values: Record<string, string>; onChange(next: Record<string, string>): void }`, where `FilterField` is `{ key; label; kind: "text" | "select" | "date"; options?: {value; label}[] }`. "Clear all" is in the bar.
  - Query key `qk.orgs.audit(orgId, filters)`, using `useInfiniteQuery`.
  - Date conversion: `from=YYYY-MM-DD` becomes `from=<that day>T00:00:00Z`. `to=YYYY-MM-DD` becomes `to=<the next day>T00:00:00Z`, so the picked day is included.
  - Export link: `<a href="{baseUrl}/orgs/{orgId}/audit?format=csv&…" download>`. `baseUrl` is the API client's base URL (`/api/v1` on the current origin), and the current filters are included. The browser sends the session cookie, so no fetch is used.

## Tasks

### Task 1: Route, feature gate and four data states

- [ ] **Step 1: Write the failing test**

```tsx
// frontend/src/features/audit/audit.test.tsx
test("loading shows skeleton rows", async () => { });
test("error shows ErrorState with retry that refetches", async () => { });
test("empty result shows EmptyState 'No audit events match these filters'", async () => { });
test("data shows one row per event with actor, action and target", async () => { });
test("403 from the API shows NoAccessState", async () => { });
test("flag off redirects to the org index", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/audit`

- [ ] **Step 3: Implement**
  - Route file: `createFileRoute("/_app/orgs/$orgId/audit")` with `validateSearch` from `schema.ts` (zod). It renders `<AuditPage orgId search />`, and nothing else.
  - `AuditPage` wraps its content in the `<Feature flag="AUDIT_LOG">` gate. When the flag is off it redirects to `/orgs/$orgId` with `Navigate`.
  - Use `ResponsiveTable` for the table: rows on desktop, stacked cards on phone width. Each row shows time (local), actor (`actorType` and `actorId`), action, and target (`targetType` and `targetId`). The metadata cell is a `CodeBlock`, collapsed by default.
  - Data states: `Skeleton` rows while loading; `ErrorState` with retry; `EmptyState`; table. A 403 renders `NoAccessState`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(web): audit log page with four data states"`

### Task 2: Filters in the URL and load more

- [ ] **Step 1: Write the failing test**

```tsx
test("filters are read from the URL on load", async () => { });
test("changing a filter writes it to the URL and refetches from the first page", async () => { });
test("clear all removes every filter from the URL", async () => { });
test("load more appends the next page using nextCursor", async () => { });
test("load more hidden when nextCursor is null", async () => { });
test("from and to dates are sent as UTC instants with to exclusive", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - `FilterBar` in `ui/` with a story per state (empty, filled, with clear). Export it from `ui/index.ts`.
  - `AuditFilterBar` maps the search params to the field list. Action and target type are `select` fields using `AUDIT_ACTIONS` and the target types the backend writes.
  - `api.ts`: `useInfiniteQuery` with `queryKey: qk.orgs.audit(orgId, filters)`. `getNextPageParam` returns `nextCursor`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(web): audit filters in the URL with keyset load-more"`

### Task 3: CSV export and permission

- [ ] **Step 1: Write the failing test**

```tsx
test("export link is shown only to admins", async () => { });
test("export link href carries the current filters and format=csv", async () => { });
test("export link has download attribute", async () => { });
test("viewer sees the table without the export link", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - Add `"AUDIT_VIEW"` to `Permission` and the ADMIN list in `permissions.ts`. The permissions test checks the role table against the backend, so do both in the same commit.
  - Render the export `<a>` when `usePermission("AUDIT_VIEW", orgId)` is true. Build `href` from the client base URL, `orgId`, and `URLSearchParams` of the filters, with `format=csv`.
  - Add MSW handlers in `frontend/src/test/msw/handlers/audit.ts`: a list handler that returns pages by cursor, and a CSV handler that returns `text/csv`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(web): audit CSV export for admins"`

---

## Done when

- [ ] All tasks above are committed on `ticket/aud-04`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), the v1 suite, and the permissions parity test.
- [ ] The feature is off by default behind `AUDIT_LOG` and on when the flag is on. With the flag off, the route redirects to the org index and the sidebar entry is hidden.
- [ ] PR description lists what this ticket **Produces** so E2E-02 can start: the route, the search params, and the `FilterBar` props.
