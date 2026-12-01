# NTF-07 · Web: notification channels, rules and mutes

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give org admins a page to manage notification channels and event rules, and give each member a per-project email mute toggle.

**Lane:** WEB · **Depends on:** [NTF-03](NTF-03-notification-channels-api.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) · **Size budget:** ~800 changed lines (hard limit 1000) · **Branch:** `ticket/ntf-07`

**Spec:** v2 §7 (UI), §10 (`/orgs/$orgId/settings/notifications`) · **Flag:** `NOTIFICATIONS` (SHELL-01's sub-nav item is hidden when off; the page itself renders a not-found state when off, and the mute toggle is hidden)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create:
  - `frontend/src/routes/_app/orgs/$orgId/settings/notifications.tsx` (child of SHELL-01's settings layout; ≤ 150 lines; only reads `orgId` and renders `NotificationSettingsPage`)
  - `frontend/src/features/notification-settings/index.ts` (exports `NotificationSettingsPage`, `ProjectMuteToggle`)
  - `frontend/src/features/notification-settings/api.ts` (query options and mutations)
  - `frontend/src/features/notification-settings/schemas.ts` (channel form schema, event labels)
  - `frontend/src/features/notification-settings/NotificationSettingsPage.tsx`
  - `frontend/src/features/notification-settings/ChannelList.tsx`
  - `frontend/src/features/notification-settings/ChannelDialog.tsx` (add and edit)
  - `frontend/src/features/notification-settings/RulesMatrix.tsx` (event × channel grid, with a project scope select)
  - `frontend/src/features/notification-settings/ProjectMuteToggle.tsx`
- Modify:
  - `frontend/src/routeTree.gen.ts` (regenerated, not hand-edited)
  - `frontend/src/lib/api/queryKeys.ts` (add `qk.notifications`)
  - `frontend/src/features/project-overview/ProjectOverview.tsx` (mount `ProjectMuteToggle`; the route file `routes/_app/projects/$id/index.tsx` stays unchanged)
- Test:
  - `frontend/src/features/notification-settings/ChannelList.test.tsx`
  - `frontend/src/features/notification-settings/ChannelDialog.test.tsx`
  - `frontend/src/features/notification-settings/RulesMatrix.test.tsx`
  - `frontend/src/features/notification-settings/ProjectMuteToggle.test.tsx`

## Interfaces
- **Consumes:**
  - From [NTF-03](NTF-03-notification-channels-api.md) (all under `/api/v1`, admin = `MEMBER_ROLE_EDIT`, 404 when `NOTIFICATIONS` is off). Generated schema names in `schema.d.ts`: `ChannelResponse`, `ChannelRequest`, `ChannelPatchRequest`, `RuleDto`.
    - `GET /orgs/{orgId}/notification-channels` → 200 `ChannelResponse[]`, oldest first. `ChannelResponse = {id, kind: "EMAIL"|"SLACK"|"DISCORD", name, enabled, target, lastError: string|null, lastErrorAt: string|null, createdAt}`. `target` is the full address list for EMAIL and only `"{host}/…"` (for example `hooks.slack.com/…`) for SLACK and DISCORD.
    - `POST /orgs/{orgId}/notification-channels` body `ChannelRequest {kind, name, target, enabled}` → 201 `ChannelResponse`. EMAIL `target` is a comma-separated list of 1 to 10 addresses; SLACK must be `https://hooks.slack.com/services/…`; DISCORD `https://discord.com/api/webhooks/…`. Invalid → 400 `VALIDATION_FAILED`.
    - `PATCH /orgs/{orgId}/notification-channels/{cid}` body `ChannelPatchRequest` (any subset of `name`, `target`, `enabled`; `kind` → 400) → 200. `DELETE` → 204 (rules cascade).
    - `POST /orgs/{orgId}/notification-channels/{cid}/test` → 202 `{"status":"queued"}`.
    - `GET /orgs/{orgId}/notification-rules` → 200 `RuleDto[]`; `PUT` with a JSON **array** of `RuleDto` replaces all rules → 200 `RuleDto[]`. `RuleDto = {event, projectId: string|null, channelId}`. At most 500 items; duplicates → 400.
    - `event` values: `RUN_FAILED`, `RUN_SUCCEEDED`, `PR_OPENED`, `RELEASE_TAGGED`, `APPROVAL_REQUIRED`, `PUBLISH_FAILED`, `PUBLISH_SUCCEEDED`.
    - `PUT /me/notification-mutes/{projectId}` → 204; `DELETE /me/notification-mutes/{projectId}` → 204 (both idempotent).
    - `GET /projects/{id}` (`ProjectDetail`) has `emailMuted: boolean` for the caller.
  - From SHELL-01: the layout route `routes/_app/orgs/$orgId/settings.tsx` (sub-nav + `<Outlet />`) and its Notifications tab (`/orgs/$orgId/settings/notifications`, flag `NOTIFICATIONS`).
  - From FLAG-01: `useFeature(flag, orgId?)` from `@/lib/features`. Always pass the org id, so an org on the allowlist sees the feature.
  - Existing: `api` (`@/lib/api/client`), `qk` (`@/lib/api/queryKeys`), `toAppError`, `failureFeedback` (`@/lib/api/appError`), `projectQuery`, `QueryBody`, `Panel` (`@/features/projects`), and from `@/ui`: `Table`/`ResponsiveTable`, `Badge`, `Button`, `Dialog`, `ConfirmDialog`, `FormField`, `Input`, `Select`, `SecretField`, `Checkbox`, `Switch`, `Skeleton`, `EmptyState`, `ErrorState`, `NoAccessState`, `toast`. Tests use `renderWithProviders` (`src/test/render.tsx`) and MSW `server.use(...)`.
- **Produces:**
  - Route `/orgs/$orgId/settings/notifications` rendering `NotificationSettingsPage({ orgId })`.
  - `qk.notifications = { channels: (orgId) => ["orgs", orgId, "notification-channels"], rules: (orgId) => ["orgs", orgId, "notification-rules"] }`.
  - Components:
    - `ChannelList({ orgId, onEdit })`: owns the channels query and the four data states; row actions Edit (`onEdit(channel)`), Send test, Delete.
    - `ChannelDialog({ orgId, channel, open, onOpenChange })`: `channel` undefined = add.
    - `RulesMatrix({ orgId, channels })`: owns the rules query and the save mutation.
    - `ProjectMuteToggle({ projectId, muted })`: a `Switch` labelled "Mute email for this project".
  - Tests query by role and accessible name; no test ids.

## Tasks

### Task 1: Channel list, page and the four data states

- [ ] **Step 1: Write the failing test**

```tsx
// ChannelList.test.tsx (MSW handlers for /api/v1/orgs/org1/notification-channels)
test("loading_showsSkeletonRows", async () => {});
test("empty_showsEmptyStateWithAddChannelAction", async () => {});
test("error_showsErrorStateWithRetry", async () => {});
test("forbidden_showsNoAccessState", async () => {});          // 403 FORBIDDEN for an EDITOR
test("channels_showKindNameEnabledAndLastError", async () => {
  // row {kind:"SLACK", name:"eng-alerts", enabled:true, target:"hooks.slack.com/…", lastError:"slack returned 404"}
  // shows "Slack", "eng-alerts", "hooks.slack.com/…", an "Enabled" badge and the text "slack returned 404"
});
test("sendTest_posts202_showsTestSentToast", async () => {});   // toast "Test sent"
test("delete_confirms_thenDeletesAndRefetches", async () => {});
test("flagOff_pageShowsNotFound_noRequest", async () => {});    // features: [] → no GET to notification-channels
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `frontend/`, Node 22): `pnpm vitest run src/features/notification-settings/ChannelList.test.tsx`

- [ ] **Step 3: Implement**
  - `queryKeys.ts`: the `qk.notifications` group from **Produces**.
  - `api.ts`: `channelsQuery(orgId)` with `queryOptions` and `api.GET("/orgs/{orgId}/notification-channels", { params: { path: { orgId } } })`, `if (!response.ok) throw toAppError(response, error)`; mutations `useDeleteChannel`, `useTestChannel` that invalidate `qk.notifications.channels(orgId)` (delete also invalidates `qk.notifications.rules(orgId)`, since rules cascade).
  - `ChannelList.tsx`: `ResponsiveTable` with columns kind label (`Email`, `Slack`, `Discord`), name, target (as returned), an `Enabled`/`Disabled` `Badge`, and `lastError` with its relative time when set. Loading → `Skeleton` rows; empty → `EmptyState` with "Add channel"; error → `ErrorState` with retry; 403 → `NoAccessState`. Delete opens `ConfirmDialog`. Errors toast via `failureFeedback`.
  - `NotificationSettingsPage({ orgId })`: if `!useFeature("NOTIFICATIONS", orgId)`, render `EmptyState` with title "Page not found" (as the root `notFoundComponent` in `routes/__root.tsx` does) and make no request. Otherwise: an "Add channel" button, `ChannelList`, `ChannelDialog`, and `RulesMatrix` in two `Panel`s ("Channels", "Rules").
  - Route file `settings/notifications.tsx`: `createFileRoute("/_app/orgs/$orgId/settings/notifications")`, reads `orgId`, renders the page. The page renders no `PageHeader` (SHELL-01's `SettingsLayout` owns it). Regenerate `frontend/src/routeTree.gen.ts` (`pnpm tsr generate` or the dev server) and commit it.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/notification-settings/ChannelList.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): notification channel list"`

### Task 2: Add and edit a channel

- [ ] **Step 1: Write the failing test**

```tsx
// ChannelDialog.test.tsx
test("addSlack_postsKindNameTargetEnabled", async () => {
  // POST body equals {kind:"SLACK", name:"eng-alerts", target:"https://hooks.slack.com/services/T0/B0/x", enabled:true}
});
test("addEmail_trimsCommaSeparatedList", async () => {});        // " a@x.com , b@y.org " → target "a@x.com,b@y.org"
test("invalidEmail_showsFieldError_noPost", async () => {});
test("elevenEmails_showsFieldError_noPost", async () => {});
test("slackUrlWrongHost_showsFieldError_noPost", async () => {});
test("editWebhook_targetShowsSetState_neverTheUrl", async () => {}); // SecretField shows "Key set" with a Replace button; no input holds the old URL
test("editWithoutReplacingTarget_patchesNameOnly", async () => {});  // PATCH body {name:"new"} with no target key
test("editKindSelect_isDisabled", async () => {});
test("server400_showsErrorToast_dialogStaysOpen", async () => {});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/notification-settings/ChannelDialog.test.tsx`

- [ ] **Step 3: Implement**
  - `schemas.ts`: zod schema (as other feature `schemas.ts` files) with `kind`, `name` (trimmed, 1–255 chars), `enabled`, `target`. On add, `target` is required: EMAIL 1–10 addresses each matching `^[^\s@]+@[^\s@]+\.[^\s@]+$`, normalised to `a@x.com,b@y.org`; SLACK `https://hooks.slack.com/services/…`; DISCORD `https://discord.com/api/webhooks/…` (same rules as NTF-03, so most errors show before the request). On edit, `target` is optional. Also the `EVENT_LABELS` map: `RUN_FAILED` "Run failed", `RUN_SUCCEEDED` "Run succeeded", `PR_OPENED` "Pull request opened", `RELEASE_TAGGED` "Release tagged", `APPROVAL_REQUIRED` "Approval required", `PUBLISH_FAILED` "Publish failed", `PUBLISH_SUCCEEDED` "Publish succeeded".
  - `ChannelDialog.tsx`: `Dialog` + `FormField`s. `kind` is a `Select`, disabled on edit. For SLACK and DISCORD, `target` is a `SecretField` (`isSet` true on edit; `null` from the field means "keep", so the PATCH omits `target`). For EMAIL, `target` is an `Input` prefilled with the returned list, since the server shows it. Create → POST; edit → PATCH with only the changed fields. On success: invalidate `qk.notifications.channels(orgId)`, toast "Channel saved", close. On error: toast via `failureFeedback`, keep the dialog open.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/notification-settings/ChannelDialog.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): add and edit notification channels"`

### Task 3: Rules matrix and project mute toggle

- [ ] **Step 1: Write the failing test**

```tsx
// RulesMatrix.test.tsx
test("matrix_rowPerEvent_columnPerChannel", async () => {});    // 7 rows × 2 channels = 14 checkboxes
test("tickCell_thenSave_putsFullArray", async () => {
  // rules = [] ; tick "Run failed" × "eng-alerts", click Save
  // PUT body equals [{event:"RUN_FAILED", projectId:null, channelId:"ch1"}]
});
test("projectScope_showsOnlyRulesForThatProject_andSaveKeepsOtherScopes", async () => {});
test("noChannels_showsEmptyStatePointingToAddChannel", async () => {});
test("saving_disablesSaveButton", async () => {});
test("rulesError_showsErrorStateWithRetry", async () => {});

// ProjectMuteToggle.test.tsx
test("mute_putsMuteEndpoint_switchOn", async () => {});
test("unmute_deletesMuteEndpoint_switchOff", async () => {});
test("muteFails_rollsBackSwitch_andToasts", async () => {});
test("overview_flagOff_noToggle", async () => {});              // ProjectOverview with features [] shows no "Mute email for this project"
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/notification-settings/RulesMatrix.test.tsx src/features/notification-settings/ProjectMuteToggle.test.tsx`

- [ ] **Step 3: Implement**
  - `api.ts`: `rulesQuery(orgId)`, `useSaveRules(orgId)` (PUT the array; on success `setQueryData` with the response), `projectOptionsQuery(orgId)` (`GET /orgs/{orgId}/projects` with `limit: 100`, used for the scope select; label = `repoFullName`), `useSetMute(projectId)`.
  - `RulesMatrix.tsx`: a `Table`; rows are the seven events in the order above, columns the channels, each cell a `Checkbox` with an accessible name like "Run failed via eng-alerts". A `Select` above picks the scope: "All projects" (`projectId: null`) or one project. The component keeps the full rule list in local state; the grid shows the rules for the chosen scope. Save sends the full list (all scopes). Save is enabled only when the list differs from the server's.
  - `ProjectMuteToggle.tsx`: `Switch`. Optimistic update of `emailMuted` in `qk.projects.one(projectId)`, rolled back with an error toast on failure.
  - `ProjectOverview.tsx`: inside the `QueryBody` render, show `<ProjectMuteToggle projectId={detail.id} muted={detail.emailMuted} />` when `useFeature("NOTIFICATIONS", detail.orgId)` is on (call the hook in a small child component, since it runs inside a render prop).

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/notification-settings src/features/project-overview`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): notification rules matrix and project mute"`

---

## Done when

- [ ] All tasks above are committed on `ticket/ntf-07`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), frontend lint and typecheck, and the v1 suite.
- [ ] The feature is off by default behind `NOTIFICATIONS` and on when the flag is on for the org: the sub-nav item, the page and the project mute toggle are hidden when it is off.
- [ ] Each data view shows the four states: loading, empty, error and data.
- [ ] No webhook URL is ever rendered after save (`editWebhook_targetShowsSetState_neverTheUrl`).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
