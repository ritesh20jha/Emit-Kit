# INV-03 · Web: invites, accept page, member removal

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Admin pages to send, resend and cancel invites; a public accept page at `/invite/$token` that works for signed-out visitors; and a Remove action on the members page.

**Lane:** WEB · **Depends on:** [INV-01](INV-01-invites-backend.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/inv-03`

**Spec:** v2 §10 (`settings/invites`, `/invite/$token`), §4.2 · **Flag:** `INVITES`

**Global constraints & review focus:** see [README](README.md). They apply to every task below. Feature code uses design-system tokens and `frontend/src/ui/` components only, with no raw palette classes.

---

## Files

- Create: `frontend/src/routes/_app/orgs/$orgId/settings/invites.tsx` (≤ 150 lines)
- Create: `frontend/src/routes/invite/$token.tsx` (≤ 150 lines). Public route, outside `_app`, like `login.tsx`, so signed-out visitors can open it.
- Create: `frontend/src/features/invites/` containing `InvitesPage.tsx`, `InvitesTable.tsx`, `InviteDialog.tsx`, `AcceptInvitePage.tsx`, `api.ts`, `index.ts`
- Modify: `frontend/src/features/members/api.ts` (add `useRemoveMember`)
- Modify: `frontend/src/features/members/MembersPage.tsx` (flag check, `useRemoveMember`, the confirm dialog state), `frontend/src/features/members/MembersTable.tsx` (Remove action for admins, in both the table and the card layout)
- Modify: `frontend/src/lib/api/queryKeys.ts` (add `qk.orgs.invites(orgId)`)
- Modify: `frontend/src/lib/api/client.ts` (`redirectToLogin` must not navigate while the page is `/invite/…`; see Task 2)
- Test: `frontend/src/features/invites/invites.test.tsx`, `frontend/src/features/members/members.test.tsx` (extend the existing file), `frontend/src/lib/api/client.test.ts` (one added case)

## Interfaces

- **Consumes** (from [INV-01](INV-01-invites-backend.md), generated client types):
  - `GET /api/v1/orgs/{orgId}/invites` → `InviteResponse[]`: `{id, email, role, invitedByLogin, createdAt, expiresAt, expired}`.
  - `POST /api/v1/orgs/{orgId}/invites` with `{email, role}` → 201 `InviteResponse`. 409 when a pending invite exists for the email.
  - `POST /api/v1/invites/{iid}/resend` → 200 `InviteResponse`. 410 when accepted.
  - `DELETE /api/v1/invites/{iid}` → 204. 409 when accepted.
  - `POST /api/v1/invites/{token}/accept` → 200 `{orgId, role}`. 401 with no session, 404 unknown, 410 expired or used, 409 already a member.
  - `DELETE /api/v1/orgs/{orgId}/members/{userId}` → 200 `{willReturnOnSync}`. 400 `VALIDATION_FAILED` with detail "An organization needs at least one admin" for the last admin (the same error the v1 role change returns).
  - `ErrorCode` `GONE` in `ERROR_CODES` and `errorMessages.ts` (added by INV-01).
  - From the existing frontend: `RoleSelect` (`features/members/RoleSelect.tsx`), `membersQuery`, `usePermission`, `meQuery` (`@/lib/auth/session`), `ConfirmDialog`, `Dialog`, `EmptyState`, `ErrorState`, `NoAccessState`, `Skeleton`, `toast`, `failureFeedback`, `toAppError`.
  - [SHELL-01](SHELL-01-v2-navigation-shell.md): the settings sub-nav entry for Invites. [FLAG-01](FLAG-01-feature-flags.md): `useFeatureStatus(flag, orgId)` for the page gate and `useFeature(flag, orgId)` for controls.
  - Sign-in: `/oauth2/authorization/github?next=<encoded path>`, the same URL `routes/login.tsx` builds. `SecurityConfig` stores `next` and `LoginSuccessHandler` returns the user there after validating it as a same-origin path.
- **Produces:**
  - `/orgs/$orgId/settings/invites` page (`InvitesPage`). Pending list (email, role, expires, resend, cancel) and an invite dialog (email and role).
  - `/invite/$token` page (`AcceptInvitePage`) with these states:
    - signed out: explains the invite and shows "Sign in with GitHub", linking to `/oauth2/authorization/github?next=/invite/{token}`
    - signed in, ready: an Accept button
    - accepted: redirect to `/orgs/{orgId}`
    - 410: "This invite has expired or was already used." with a link to sign in
    - 409: "You are already a member of this organization." with a link to the org
    - 404: "This invite link is not valid."
  - Members page Remove action (admin only). The confirm text is: for `SYNC` members, "They come back on the next GitHub sync if they are still in the organization." For `MANUAL` members, "They lose access now." The toast reads from `willReturnOnSync`.
  - Query keys `qk.orgs.invites(orgId)`.

## Tasks

### Task 1: Invites page with four states, create dialog, resend and cancel

- [ ] **Step 1: Write the failing test**

```tsx
// invites.test.tsx (MSW)
test("pending list shows email, role, expires and actions", async () => { });
test("expired invite shows Expired and a resend action", async () => { });
test("empty list shows the invite call to action", async () => { });
test("list error shows ErrorState with retry", async () => { });
test("editor sees NoAccessState", async () => { });
test("invite dialog sends email and role and closes on success", async () => { });
test("duplicate email shows the 409 message inline on the email field", async () => { });
test("resend shows a toast; cancel asks for confirmation first", async () => { });
test("resend of an accepted invite is hidden (list only has pending)", async () => { });
test("flag off shows the not-available state and makes no invites request", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/invites -t "pending list"`

- [ ] **Step 3: Implement**

  - `api.ts`: `invitesQuery(orgId)`, and mutations `useCreateInvite(orgId)`, `useResendInvite(orgId)`, `useCancelInvite(orgId)`. Each maps `toAppError` and invalidates `qk.orgs.invites(orgId)` on settle.
  - `InvitesPage`: page gate first with `useFeatureStatus("INVITES", orgId)`: `"pending"` → `Skeleton`; `"off"` → `EmptyState` "Invites are not available for this organization."; `"on"` → the page. Then `usePermission("MEMBER_ROLE_EDIT", orgId)`; non-admins get `NoAccessState` with `action="manage invites"` and `admins` from `membersQuery`. Four states on the list.
  - `InviteDialog`: react-hook-form with zod. Email is required, valid, max 255. Role uses `RoleSelect`. Lower-casing is done by the server, so do not transform it here.
  - Route `routes/_app/orgs/$orgId/settings/invites.tsx`: renders `<InvitesPage orgId={orgId} />`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/invites`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): invites settings page with resend and cancel"`

### Task 2: Accept page at /invite/$token (public)

- [ ] **Step 1: Write the failing test**

```tsx
test("signed out: explains the invite and links to GitHub sign-in with next=/invite/{token}", async () => { });
test("signed in: Accept posts once and redirects to the org on success", async () => { });
test("410 shows the expired or used state", async () => { });
test("409 shows already-a-member with a link to the org", async () => { });
test("404 shows the invalid link state", async () => { });
test("accept button is disabled while the request is in flight", async () => { });
test("success refetches /me before navigating to the org", async () => { });
test("signed out: the /me 401 does not redirect to /login", async () => { });
// in client.test.ts: with window.location.pathname "/invite/abc", a 401 UNAUTHENTICATED rejects with
// AppError but leaves window.location.href unchanged.
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/invites -t "signed out"`

- [ ] **Step 3: Implement**

  - `lib/api/client.ts`: in `redirectToLogin`, also return early when `pathname.startsWith("/invite/")`. Without this, the `/me` request on the accept page sends a signed-out visitor to `/login` and the signed-out state never shows. The middleware still throws the `AppError`, so the page sees the 401.
  - `AcceptInvitePage({ token })`: reads `meQuery`. A 401 from `/me` means signed out, which is not an error for this page. Use the query's error status, as `_app.tsx` does with `AppError`. The page does not check a feature flag (a signed-out visitor has no org context); a flag-off org gets 404 from accept, which shows the invalid-link state.
  - The sign-in link is `/oauth2/authorization/github?next=${encodeURIComponent(`/invite/${token}`)}`.
  - `useAcceptInvite(token)` mutation: `POST /api/v1/invites/{token}/accept`. On success, `await queryClient.invalidateQueries({ queryKey: qk.me, exact: true })` (so the new org is in the org switcher and its permissions are known), then `router.navigate({ to: "/orgs/$orgId", params: { orgId } })`.
  - Route file `routes/invite/$token.tsx`: outside `_app`, so it has no auth guard. It renders `<AcceptInvitePage token={token} />`.
  - Do not put the token in logs or in analytics. It appears only in the path.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/invites src/lib/api/client.test.ts`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): public accept-invite page with expired and used states"`

### Task 3: Remove member on the members page

- [ ] **Step 1: Write the failing test**

```tsx
// added to members.test.tsx
test("admin sees Remove on each row; editor does not", async () => { });
test("remove asks for confirmation; SYNC member gets the return-on-sync note", async () => { });
test("MANUAL member gets the lose-access-now note", async () => { });
test("willReturnOnSync true → toast says they return on next sync", async () => { });
test("willReturnOnSync false → toast says they were removed", async () => { });
test("400 last admin shows the server message and keeps the row", async () => { });
test("Remove is hidden when INVITES is off for the org", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/members` (the whole folder: `-t` is case-sensitive and the test names mix "Remove" and "remove")

- [ ] **Step 3: Implement**

  - `useRemoveMember(orgId)` in `features/members/api.ts`: `DELETE /api/v1/orgs/{orgId}/members/{userId}`. Optimistic removal from the cached list, restored on error, invalidated on settle (the same shape as `useChangeRole`).
  - `MembersPage`: `const canRemove = canEditRoles && useFeature("INVITES", orgId)` (call the hook unconditionally, then combine). Keep `const [pending, setPending] = useState<Member | null>(null)`; the `ConfirmDialog` opens when it is set, with the copy from Interfaces chosen by `pending.roleSource`, and confirming calls `remove.mutate(pending.userId)`.
  - `MembersTable`: new optional props `canRemove?: boolean` and `onRemove?: (member: Member) => void`. When `canRemove` is true add an actions column (`header: ""`, a ghost `Button` "Remove {login}" with an accessible name per row) and the same button in `renderCard`. The v1 role change stays as it is when the flag is off.
  - On success, toast by `willReturnOnSync`. Do not refetch the `me` query unless the removed user is the signed-in user (then invalidate `qk.me`, as `useChangeRole` does for self-demotion).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/members`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): admin member removal with sync note"`

---

## Done when

- [ ] All tasks above are committed on `ticket/inv-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Vitest, lint and typecheck pass.
- [ ] The Invites sub-nav entry, the page and the Remove action are hidden when `INVITES` is off. `/invite/$token` shows the not-found state when off.
- [ ] Route files are ≤ 150 lines each.
- [ ] PR description lists what this ticket **Produces** (the invite pages, the accept route, the Remove action) so E2E-02 can start.
