# NTF-08 · Web: notification bell

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Show a notification bell in the top bar with a live unread count over SSE, a dropdown of recent items, and a "Mark all read" action.

**Lane:** WEB · **Depends on:** [NTF-06](NTF-06-in-app-feed-backend.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) · **Size budget:** ~500 changed lines (hard limit 1000) · **Branch:** `ticket/ntf-08`

**Spec:** v2 §10 (Notification bell) · **Flag:** `IN_APP_FEED` (the bell is not rendered and no stream is opened when the flag is off for the current org)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create:
  - `frontend/src/features/notifications/index.ts` (exports `NotificationBellSlot`)
  - `frontend/src/features/notifications/NotificationBellSlot.tsx` (flag check; renders the bell or nothing)
  - `frontend/src/features/notifications/NotificationBell.tsx` (button with the unread badge, opens the dropdown)
  - `frontend/src/features/notifications/NotificationDropdown.tsx` (the list, the four data states, "Mark all read")
  - `frontend/src/features/notifications/api.ts` (`notificationsQuery`, `useMarkRead`)
  - `frontend/src/features/notifications/feedFrame.ts` (`FeedFrame` type and `unreadFrom`)
- Modify:
  - `frontend/src/lib/api/queryKeys.ts` (add `qk.feed`)
  - `frontend/src/features/shell/AppShell.tsx`: pass `actions={<NotificationBellSlot orgId={nav.currentOrgId} />}` to `TopBar`. This is SHELL-01's `TopBarProps.actions?: ReactNode` prop; there is no `TopBarActions.tsx` file.
- Test:
  - `frontend/src/features/notifications/feedFrame.test.ts`
  - `frontend/src/features/notifications/NotificationBell.test.tsx`
  - `frontend/src/features/notifications/NotificationDropdown.test.tsx`

## Interfaces
- **Consumes:**
  - From [NTF-06](NTF-06-in-app-feed-backend.md) (under `/api/v1`; 404 when `IN_APP_FEED` is off for every org of the caller). Generated schema names: `NotificationItem`, `NotificationPage`, `MarkReadRequest`, `MarkReadResponse`, `FeedFrame`.
    - `GET /me/notifications?cursor=&limit=` → `NotificationPage {items: NotificationItem[], nextCursor: string|null, unreadCount: number}`; items newest first, across all the caller's orgs.
    - `NotificationItem = {id, event, title, body, link, readAt: string|null, createdAt}`. `link` is an app-relative path such as `/runs/01J…`.
    - `POST /me/notifications/read` with `{ids: string[]}` or `{all: true}` → `{unreadCount: number}`.
    - `GET /me/notifications/stream` (SSE): event name `feed`, `id` = seq, `data` = `{"seq": number, "unreadCount": number, "latest": NotificationItem | null}`. One frame on connect, then one per change (new row or mark-read). `seq` strictly increases, also across reconnects.
  - `useEventStream<T extends {seq: number}>(url, {eventName})` (`@/lib/sse/useEventStream`) → `{items, status, reconnect}`; drops items whose `seq` is not above the last; reconnects with backoff from 1 s to a 10 s cap. URLs are same-origin paths, as `features/run-logs/useRunLogs.ts` uses (`/api/v1/runs/{id}/logs/stream`).
  - From SHELL-01: `TopBarProps.actions?: ReactNode`, rendered inside `<div data-slot="top-bar-actions">` before `ThemeMenu`.
  - From FLAG-01: `useFeature(flag, orgId?)` (`@/lib/features`).
  - Existing: `api` (`@/lib/api/client`), `qk`, `toAppError`, `failureFeedback`, `relativeTime(iso)` (`@/lib/utils/dates`), and from `@/ui`: `DropdownMenu`, `IconButton`, `Badge`, `Button`, `Skeleton`, `EmptyState`, `ErrorState`, `toast`. Tests: `renderWithProviders`, MSW `server.use`, and a `FakeEventSource` stubbed with `vi.stubGlobal("EventSource", …)` as in `lib/sse/useEventStream.test.ts`.
- **Produces:**
  - `NotificationBellSlot({ orgId }: { orgId: string | undefined })`: returns `<NotificationBell />` when `useFeature("IN_APP_FEED", orgId)` is true, else `null`.
  - `<NotificationBell />`: an `IconButton` (lucide `Bell`) whose accessible name is `"Notifications, N unread"` when N > 0 and `"Notifications"` when 0. A `Badge` shows N (capped as `"99+"`), `aria-hidden`; a visually hidden element with `aria-live="polite"` holds `"N unread"`, so screen readers hear each change once. Clicking opens the `DropdownMenu` with `NotificationDropdown`.
  - `FeedFrame = {seq: number; unreadCount: number; latest: NotificationItem | null}`.
  - `unreadFrom(frame: FeedFrame | undefined, page: NotificationPage | undefined): number`: the frame's `unreadCount` when a frame exists, else the page's `unreadCount`, else 0.
  - `qk.feed = ["me", "notifications"]` (under `["me"]`, so a sign-out that clears `qk.me` clears it too).
  - Behaviour:
    - The bell reads `items.at(-1)` from `useEventStream<FeedFrame>("/api/v1/me/notifications/stream", { eventName: "feed" })`. When a frame's `latest?.id` differs from the previous frame's, invalidate `qk.feed`.
    - Item click: `POST /me/notifications/read` `{ids: [id]}`, then `navigate({ to: link })` after the POST resolves (navigate also if it fails; the error toasts).
    - "Mark all read": `POST …/read` `{all: true}`, then invalidate `qk.feed`. Disabled when the unread count is 0.
    - The dropdown shows the first page (`limit: 10`) with four states: loading (`Skeleton` rows), empty (`EmptyState` "No notifications yet"), error (`ErrorState` with retry), data. Each row: title, body, `relativeTime(createdAt)`, and an unread dot (with text "Unread" for screen readers) when `readAt` is null.
    - `reconnecting` and `connecting` show nothing extra; the last count stays.

## Tasks

### Task 1: Frame model and the feed query

- [ ] **Step 1: Write the failing test**

```tsx
// feedFrame.test.ts
test("unreadFrom_prefersFrameOverPage", () => {
  expect(unreadFrom({ seq: 2, unreadCount: 4, latest: null }, { items: [], nextCursor: null, unreadCount: 1 })).toBe(4);
});
test("unreadFrom_fallsBackToPage_thenZero", () => {
  expect(unreadFrom(undefined, { items: [], nextCursor: null, unreadCount: 1 })).toBe(1);
  expect(unreadFrom(undefined, undefined)).toBe(0);
});

// NotificationDropdown.test.tsx (MSW)
test("feedQuery_requestsLimit10", async () => {});         // GET /api/v1/me/notifications?limit=10
test("markRead_postsIdsForOneItem", async () => {});       // body {ids:["n1"]}
test("markAll_postsAllTrue", async () => {});              // body {all:true}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `frontend/`, Node 22): `pnpm vitest run src/features/notifications`

- [ ] **Step 3: Implement**
  - `feedFrame.ts`: `FeedFrame` from `components["schemas"]["FeedFrame"]` (or built from `NotificationItem` if the generator inlines it), and `unreadFrom`.
  - `api.ts`: `notificationsQuery()` with `queryOptions`, key `qk.feed`, `api.GET("/me/notifications", { params: { query: { limit: 10 } } })`, `if (!response.ok) throw toAppError(response, error)`. `useMarkRead()`: `useMutation` posting `{ids}` or `{all: true}`, invalidating `qk.feed` on settle, error toast via `failureFeedback`.
  - `queryKeys.ts`: add `feed`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/notifications`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): notification feed query and frame model"`

### Task 2: Bell with live count, dropdown, and the top-bar mount

- [ ] **Step 1: Write the failing test**

```tsx
// NotificationBell.test.tsx (FakeEventSource stubbed; MSW for the page)
test("bell_showsUnreadBadgeFromSseFrame", async () => {
  // stream emits event "feed" with {seq:1, unreadCount:3, latest:null}
  // the badge shows "3"; the button's accessible name is "Notifications, 3 unread"
});
test("bell_noFrameYet_usesPageCount", async () => {});
test("bell_zeroUnread_noBadge_nameIsNotifications", async () => {});
test("bell_over99_showsNinetyNinePlus", async () => {});
test("bell_countRegionIsAriaLivePolite", async () => {});
test("frameWithNewLatest_refetchesList", async () => {});  // second GET /me/notifications after a frame with latest.id "n2"
test("reconnecting_keepsLastCount_noErrorState", async () => {});
test("slot_flagOff_rendersNothing_opensNoEventSource", async () => {}); // FakeEventSource.instances.length === 0
test("slot_flagOnForOrg_rendersBell", async () => {});     // GET /me?orgId=org1 → features ["IN_APP_FEED"]
test("topBar_mountsBellInActionsSlot", async () => {});    // AppShell render: the bell is inside [data-slot="top-bar-actions"]

// NotificationDropdown.test.tsx
test("loading_showsSkeletonRows", async () => {});
test("empty_showsNoNotificationsYet", async () => {});
test("error_showsErrorStateWithRetry", async () => {});
test("rows_showTitleBodyRelativeTimeAndUnreadDot", async () => {});
test("clickItem_marksReadThenNavigatesToLink", async () => {
  // POST body {ids:["n1"]}; navigation to "/runs/r1" happens only after the POST resolves
});
test("markAllRead_disabledWhenZeroUnread", async () => {});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/notifications src/features/shell`

- [ ] **Step 3: Implement**
  - `NotificationBell.tsx` and `NotificationDropdown.tsx` as in **Produces**. Rows are `DropdownMenu` items, so arrow keys and Enter work.
  - `NotificationBellSlot.tsx`: the flag check. Because the hook runs only when the bell renders, the stream is not opened while the flag is off.
  - `AppShell.tsx`: pass `actions={<NotificationBellSlot orgId={nav.currentOrgId} />}` to `TopBar`. Import from `@/features/notifications` (the entry point; the lint boundaries rule forbids deep imports).

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/notifications src/features/shell`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): notification bell and dropdown"`

---

## Done when

- [ ] All tasks above are committed on `ticket/ntf-08`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), frontend lint and typecheck, and the v1 suite.
- [ ] The feature is off by default behind `IN_APP_FEED` and on when the flag is on for the org: with it off the bell is absent and no stream is opened.
- [ ] Accessibility: the button name carries the count, the count region is `aria-live="polite"`, rows are keyboard reachable.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
