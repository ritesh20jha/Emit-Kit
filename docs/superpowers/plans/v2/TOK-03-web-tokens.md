# TOK-03 · Web: API tokens page

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An admin page at `/orgs/$orgId/settings/tokens` to list, create (token shown once, with copy) and revoke API tokens.

**Lane:** WEB · **Depends on:** [TOK-01](TOK-01-api-tokens-backend.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/tok-03`

**Spec:** v2 §10 (`/orgs/$orgId/settings/tokens`) · **Flag:** `API_TOKENS`

**Global constraints & review focus:** see [README](README.md). They apply to every task below. Feature code uses design-system tokens and `frontend/src/ui/` components only, with no raw palette classes.

---

## Files

- Create: `frontend/src/routes/_app/orgs/$orgId/settings/tokens.tsx` (route file, ≤ 150 lines; SHELL-01 turns `settings.tsx` into the layout that owns this child)
- Create: `frontend/src/features/tokens/` containing `TokensPage.tsx`, `TokensTable.tsx`, `CreateTokenDialog.tsx`, `scopes.ts`, `api.ts`, `index.ts`
- Create: `frontend/src/ui/CopyOnceDialog.tsx`, `frontend/src/ui/CopyOnceDialog.stories.tsx` (new shared component, with a story per the `ui/` rule)
- Modify: `frontend/src/lib/api/queryKeys.ts` (add `qk.orgs.tokens(orgId)`)
- Modify: `frontend/src/ui/index.ts` (export `CopyOnceDialog`)
- Test: `frontend/src/features/tokens/tokens.test.tsx`, `frontend/src/ui/CopyOnceDialog.test.tsx`

## Interfaces

- **Consumes** (from [TOK-01](TOK-01-api-tokens-backend.md), generated client types in `frontend/src/lib/api/generated/schema.d.ts`):
  - `GET /api/v1/orgs/{orgId}/tokens` → `TokenResponse[]`: `{id, name, prefix, scopes: string[], createdBy, createdAt, lastUsedAt: string | null, expiresAt: string | null}`.
  - `POST /api/v1/orgs/{orgId}/tokens` with `CreateTokenRequest`: `{name, scopes, expiresAt?}` → 201 `CreateTokenResponse`: `{token, id, name, prefix, scopes, createdAt, expiresAt}`. `token` is the only copy of the plaintext.
  - `DELETE /api/v1/tokens/{tid}` → 204.
  - Scope wire values: `runs:trigger`, `runs:read`, `specs:read`, `specs:write`, `versions:read`.
  - From the existing frontend: `api` client (`@/lib/api/client`), `failureFeedback` and `toAppError` (`@/lib/api/appError`), `usePermission("MEMBER_ROLE_EDIT", orgId)` (`@/lib/auth/permissions`), `qk` (`@/lib/api/queryKeys`), `toast` and the components `EmptyState`, `ErrorState`, `NoAccessState`, `PageHeader`, `Skeleton`, `Dialog`, `Button`, `Input`, `FormField`, `Checkbox`, `Select`, `CopyButton`, `ConfirmDialog`, `DataList`/`ResponsiveTable` (all from `@/ui`).
  - [SHELL-01](SHELL-01-v2-navigation-shell.md): the settings layout and the sub-nav entry for Tokens. [FLAG-01](FLAG-01-feature-flags.md): `useFeatureStatus(flag, orgId)` for the page gate. There is no `<Feature>` component.
  - `membersQuery(orgId)` (`features/members/api.ts`) for the `admins` list shown to non-admins.
- **Produces:**
  - `features/tokens/index.ts` exports `TokensPage({ orgId })`. The route renders only that.
  - `ui/CopyOnceDialog` props: `{ open: boolean; value: string; title: string; description: string; onClose(): void }`. The value is shown in a read-only field with `CopyButton`. The close action is labelled "I've copied it". Closing clears `value` from component state and never writes to storage.
  - `scopes.ts` exports `TOKEN_SCOPES: { value: TokenScope; label: string; help: string }[]`, one entry per wire value, with help text such as "Trigger generation runs".
  - Query key `qk.orgs.tokens(orgId)`.
  - Four data states on the list: loading (`Skeleton`), error (`ErrorState` with retry), empty (`EmptyState` with the create action), data (table).

## Tasks

### Task 1: Route, API layer and list with four states

- [ ] **Step 1: Write the failing test**

```tsx
// tokens.test.tsx (MSW for GET /api/v1/orgs/:orgId/tokens, and the session with MEMBER_ROLE_EDIT)
test("admin sees token rows with name, prefix, scopes, last used and expiry", async () => { });
test("editor sees NoAccessState instead of the list", async () => { });
test("empty list shows the create button and an explanation", async () => { });
test("list error shows ErrorState and retry refetches", async () => { });
test("loading shows the skeleton with aria-busy", async () => { });
test("token rows never show a full token value", async () => { });
test("flag off shows the not-available state and makes no tokens request", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/tokens`

- [ ] **Step 3: Implement**

  - `api.ts`: `tokensQuery(orgId)` (`queryOptions`, `queryKey: qk.orgs.tokens(orgId)`). Follow the `membersQuery` pattern in `features/members/api.ts`: `api.GET`, then `if (!response.ok) throw toAppError(response, error)`.
  - `TokensPage`: page gate first with `useFeatureStatus("API_TOKENS", orgId)`: `"pending"` → `Skeleton`; `"off"` → `EmptyState` "API tokens are not available for this organization." and no tokens request; `"on"` → the page. Then `usePermission("MEMBER_ROLE_EDIT", orgId)`. If false, render `<NoAccessState action="manage API tokens" admins={admins} />`, where `admins` is the logins of the `ADMIN` rows from `membersQuery(orgId)` (omit the prop while it loads or fails). Use the four states above.
  - `TokensTable`: columns name, prefix (shown as `ek_{prefix}_…`), scopes (badges), last used (`Never` when null), expires (`No expiry` when null), revoke action. Use `ResponsiveTable` so it fits a phone width.
  - Route file `routes/_app/orgs/$orgId/settings/tokens.tsx`: `createFileRoute` and a component that renders `<TokensPage orgId={orgId} />`. Nothing else.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/tokens`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): API tokens list page with four states"`

### Task 2: Create dialog with validation

- [ ] **Step 1: Write the failing test**

```tsx
test("name is required and at most 80 characters", async () => { });
test("at least one scope is required", async () => { });
test("expiry, when set, must be in the future", async () => { });
test("submit sends name, scopes and expiresAt; expiry empty sends no expiresAt", async () => { });
test("server 400 errors are shown inline on the field", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/tokens -t "name is required"`

- [ ] **Step 3: Implement**

  - `CreateTokenDialog`: react-hook-form with zod (`@hookform/resolvers`, as the other forms do). Fields: name (`Input`), scopes (`Checkbox` per `TOKEN_SCOPES`), expiry (date input, optional). Submit calls a `useCreateToken(orgId)` mutation that POSTs and returns `CreateTokenResponse`.
  - On success: close this dialog, invalidate `qk.orgs.tokens(orgId)`, and open `CopyOnceDialog` with `response.token`.
  - Map server `fieldErrors` onto form fields, as the config form does.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/tokens`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): create API token dialog with validation"`

### Task 3: CopyOnceDialog (shared component) and the show-once flow

- [ ] **Step 1: Write the failing test**

```tsx
// ui/CopyOnceDialog.test.tsx
test("shows the value once in a read-only field", () => { });
test("copy button writes the value to the clipboard and confirms", async () => { });
test("close requires the I've copied it action", () => { });
test("closing clears the value from the DOM", () => { });
test("nothing is written to localStorage or sessionStorage", () => { });
// tokens.test.tsx
test("create flow shows the token once, and reopening the list does not show it", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/ui/CopyOnceDialog src/features/tokens -t "shows the token once"`

- [ ] **Step 3: Implement**

  - `CopyOnceDialog` is presentational. It takes the value and callbacks as props and makes no API calls. Build it on `Dialog`, with a read-only `Input`-style field and `CopyButton`. Add a note: "You won't be able to see it again."
  - Add `CopyOnceDialog.stories.tsx` (one story, light and dark, short token value).
  - Export it from `ui/index.ts`.
  - Wire it in `CreateTokenDialog`'s success path. Keep the token in React state only. The `TokensPage` query cache holds the list only, never the plaintext.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/ui/CopyOnceDialog src/features/tokens`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): CopyOnceDialog for showing a new token once"`

### Task 4: Revoke with confirmation

- [ ] **Step 1: Write the failing test**

```tsx
test("revoke asks for confirmation before calling DELETE", async () => { });
test("confirming removes the row and shows a toast", async () => { });
test("cancel leaves the token in place", async () => { });
test("a failed revoke restores the row and shows the error", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/tokens -t "revoke"`

- [ ] **Step 3: Implement**

  - `useRevokeToken(orgId)` mutation: `DELETE /api/v1/tokens/{tid}`. Optimistic removal from the cached list, restored in `onError` with `toast.error(failureFeedback(error))`. Invalidate on settle, as `useChangeRole` does.
  - Use `ConfirmDialog` with copy that says the token stops working immediately.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/tokens`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): revoke API token with confirmation"`

---

## Done when

- [ ] All tasks above are committed on `ticket/tok-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. `pnpm vitest run` and the lint and typecheck scripts pass.
- [ ] The page is hidden and returns not-found when `API_TOKENS` is off. The settings sub-nav entry is hidden too (SHELL-01).
- [ ] The token value is never in the query cache, storage, or the DOM after the dialog closes.
- [ ] PR description lists what this ticket **Produces** (`CopyOnceDialog`, `TOKEN_SCOPES`, the route) so E2E-02 can start.
