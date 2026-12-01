# HLT-04 · Web: admin health page

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the `/admin/health` page for platform operators: queues, workers with in-flight runs, sandbox slots, GitHub quota and the DLQ list with requeue and discard. The page refreshes every 10 seconds and shows a 404 to everyone else.

**Lane:** WEB · **Depends on:** [HLT-02](HLT-02-health-api.md), [HLT-03](HLT-03-dlq-actions.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/hlt-04`

**Spec:** v2 §10 (`/admin/health`: platform-admin only; route guard; queues, DLQ actions, workers, sandbox slots, GitHub quota)

**Flag:** `OPS_HEALTH` · with the flag off the route renders the app's 404 page.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `frontend/src/routes/_app/admin/health.tsx` (route file, ≤ 150 lines)
- Create: `frontend/src/features/admin-health/HealthPage.tsx`
- Create: `frontend/src/features/admin-health/QueuesTable.tsx`
- Create: `frontend/src/features/admin-health/WorkersPanel.tsx` (workers list and sandbox slot totals)
- Create: `frontend/src/features/admin-health/QuotaTable.tsx`
- Create: `frontend/src/features/admin-health/DlqPanel.tsx`
- Create: `frontend/src/features/admin-health/api.ts` (query options and mutations)
- Create: `frontend/src/features/admin-health/index.ts`
- Modify: `frontend/src/lib/api/queryKeys.ts` (add `admin` keys)
- Create: `frontend/src/test/msw/handlers/admin.ts` (MSW handlers for the two endpoints)
- Test: `frontend/src/features/admin-health/HealthPage.test.tsx`
- Test: `frontend/src/features/admin-health/DlqPanel.test.tsx`
- Test: `frontend/src/routes/_app/admin/health.test.tsx`

## Interfaces

- **Consumes:**
  - `GET /api/v1/admin/health` and `GET /api/v1/admin/dlq?queue=`, `POST /api/v1/admin/dlq/{queue}/requeue` and `/discard` (HLT-02, HLT-03). Types come from `components["schemas"]` in `frontend/src/lib/api/generated/schema.d.ts` after the contract regen in those tickets.
  - `meQuery` and `useMe()` in `frontend/src/lib/auth/session.ts` (`isPlatformAdmin` from HLT-01).
  - From FLAG-01 (`frontend/src/lib/features`): the `FeatureFlag` type. `OPS_HEALTH` is a global flag (HLT-02/03 use `global = true`), so there is no org to pass to `featuresQueryOptions(orgId)`; the route guard reads the global `features` list that `meQuery` returns (`GET /me` without `orgId`, FLAG-01). `useFeature` is a hook and cannot run in `beforeLoad`.
  - `api` (openapi-fetch client) in `frontend/src/lib/api/client.ts`; `toAppError` in `lib/api/appError.ts`; `failureFeedback` and `toast` as the members feature uses them.
  - UI from `@/ui`: `PageHeader`, `Table`/`THead`/`TBody`/`Tr`/`Th`/`Td`, `StatusPill` (not needed here), `Badge`, `Button`, `ConfirmDialog`, `EmptyState`, `ErrorState`, `Skeleton`.
  - Router: `createFileRoute`, `notFound` from `@tanstack/react-router`; the router context `queryClient`, as the other `_app` routes use it (check `frontend/src/routes/__root.tsx`).
- **Produces:**
  - Route `/admin/health` (file `routes/_app/admin/health.tsx`). `beforeLoad` loads `meQuery`. When `isPlatformAdmin` is false or `OPS_HEALTH` is off, it calls `throw notFound()`, which renders the root `notFoundComponent`.
  - Query keys in `qk`: `admin: { health: ["admin", "health"], dlq: (queue: string) => ["admin", "dlq", queue] }`.
  - `healthQuery`: `queryOptions` with `refetchInterval: 10_000`, `refetchIntervalInBackground: false`.
  - `dlqQuery(queue)`: same refetch interval.
  - `useRequeueDlq()` and `useDiscardDlq()`: mutations taking `{ messageId }`. On success they toast and invalidate `qk.admin.dlq("generation.dlq")` and `qk.admin.health`. On failure they toast the error.
  - Page states, per data view: loading (`Skeleton` blocks), error (`ErrorState` with Retry that refetches), empty (`EmptyState`), ready.
    - Queues: empty never happens (the API always lists five queues). If `rabbitmq.available` is false, show an `ErrorState` with the message "RabbitMQ is unreachable" and no table.
    - Workers: empty shows "No workers are reporting." with the sandbox totals still shown as `0 / 0`.
    - GitHub quota: empty shows "No quota readings yet."
    - DLQ: empty shows "The dead-letter queue is empty." When the response has `truncated: true`, a note under the table says "Showing the first 50 messages."
  - Copy: table headers and labels are sentence case, with mono uppercase only for eyebrow labels (`text-2xs`), as in the design tokens.

## Tasks

### Task 1: Route guard and page shell

- [ ] **Step 1: Write the failing test**

```tsx
// frontend/src/routes/_app/admin/health.test.tsx
it("renders the 404 page for a signed-in user who is not a platform admin", async () => {
  renderRoute("/admin/health", { me: { ...defaultMe, isPlatformAdmin: false, features: ["OPS_HEALTH"] } });
  expect(await screen.findByRole("heading", { name: /not found|page not found/i })).toBeInTheDocument();
  expect(screen.queryByRole("heading", { name: "Health" })).not.toBeInTheDocument();
});
it("renders the 404 page when OPS_HEALTH is off, even for an admin", async () => {
  renderRoute("/admin/health", { me: { ...defaultMe, isPlatformAdmin: true, features: [] } });
  expect(await screen.findByRole("heading", { name: /not found|page not found/i })).toBeInTheDocument();
});
it("renders the page for a platform admin with the flag on", async () => {
  renderRoute("/admin/health", { me: { ...defaultMe, isPlatformAdmin: true, features: ["OPS_HEALTH"] } });
  expect(await screen.findByRole("heading", { name: "Health" })).toBeInTheDocument();
});
```

  `renderRoute` is the helper in `frontend/src/test/renderRoute.tsx`. It takes `me`, so `features` is set on the `me` object. `defaultMe.features` is `[]` (FLAG-01).

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `frontend/`, Node 22): `pnpm vitest run src/routes/_app/admin/health.test.tsx`

- [ ] **Step 3: Implement**

  - `routes/_app/admin/health.tsx`: `createFileRoute("/_app/admin/health")({ beforeLoad: async ({ context }) => { const me = await context.queryClient.ensureQueryData(meQuery); if (!me.isPlatformAdmin || !me.features.includes("OPS_HEALTH")) throw notFound(); }, component: HealthRoute })`. `meQuery` comes from `@/lib/auth/session`. `me.features` is the global list from `GET /me` (FLAG-01). `HealthRoute` renders `<HealthPage />`. Inside the page, `<Feature flag="OPS_HEALTH">` is not needed, because the route guard already returns 404.
  - `HealthPage` renders `PageHeader` with title "Health" and a subtitle "Refreshes every 10 seconds.", then the four sections in a grid: `QueuesTable`, `WorkersPanel`, `QuotaTable`, `DlqPanel`.
  - Keep the route file under 150 lines. All logic is in `features/admin-health`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/routes/_app/admin/health.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): /admin/health route guard and page shell"`

### Task 2: Queues, workers, sandbox and quota panels

- [ ] **Step 1: Write the failing test**

```tsx
// HealthPage.test.tsx
it("lists the five queues with messages and consumers", async () => {
  // MSW GET /api/v1/admin/health -> the JSON in HLT-02 Produces
  render(<HealthPage />);
  const row = await screen.findByRole("row", { name: /generation\.jobs/ });
  expect(within(row).getByText("2")).toBeInTheDocument(); // consumers
});
it("shows an error and no queue table when RabbitMQ is unavailable", async () => {
  // rabbitmq.available false
  expect(await screen.findByText("RabbitMQ is unreachable")).toBeInTheDocument();
  expect(screen.queryByRole("table", { name: "Queues" })).not.toBeInTheDocument();
});
it("lists workers with their in-flight run ids and slot counts", async () => {
  // one worker: instanceId "worker-7f3a-01JX", inFlightRunIds ["01JXRUN1"], slots 1/4, waiting 0
  const row = await screen.findByRole("row", { name: /worker-7f3a/ });
  expect(within(row).getByText("1 / 4")).toBeInTheDocument();
  expect(within(row).getByText("01JXRUN1")).toBeInTheDocument();
});
it("shows the empty workers message with sandbox totals 0 / 0", async () => {
  // workers []: sandbox {used 0, total 0, waiting 0}
  expect(await screen.findByText("No workers are reporting.")).toBeInTheDocument();
  expect(screen.getByText("0 / 0")).toBeInTheDocument();
});
it("lists GitHub quota readings", async () => {
  expect(await screen.findByRole("cell", { name: "412" })).toBeInTheDocument();
});
it("refetches the health data every 10 seconds", async () => {
  vi.useFakeTimers({ shouldAdvanceTime: true });
  // count GET /api/v1/admin/health calls
  render(<HealthPage />);
  await screen.findByRole("row", { name: /generation\.jobs/ });
  await vi.advanceTimersByTimeAsync(10_000);
  expect(healthCalls).toBe(2);
  vi.useRealTimers();
});
it("shows the loading skeleton before the first response", () => {
  render(<HealthPage />);
  expect(screen.getAllByTestId("admin-health-skeleton").length).toBeGreaterThan(0);
});
it("shows an error with retry when the health request fails", async () => {
  // MSW returns 500 with code INTERNAL, then 200 on retry
  await userEvent.click(await screen.findByRole("button", { name: "Retry" }));
  expect(await screen.findByRole("row", { name: /generation\.jobs/ })).toBeInTheDocument();
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/admin-health/HealthPage.test.tsx`

- [ ] **Step 3: Implement**

  - `api.ts`: `healthQuery` as in **Produces** (queryFn calls `api.GET("/admin/health")`, throws `toAppError` on failure). Use `refetchInterval: 10_000`.
  - `QueuesTable`: `Table` with caption "Queues" and columns Name, Messages, Consumers. The DLQ row is shown last, with the message count in `Badge` tone `failed` when > 0. Numbers are right-aligned and tabular (`tabular-nums`).
  - `WorkersPanel`: a list of workers (`Table` with caption "Workers": Instance, Host, In-flight runs, Slots, Waiting for a slot). In-flight run ids link to `/runs/$runId` using the `Link` from `@tanstack/react-router`. Show the sandbox totals above the table as `{used} / {total}` with label "Sandbox slots".
  - `QuotaTable`: `Table` with caption "GitHub quota": Token user, Remaining, Resets at (local time). Show at most the five readings the API returns.
  - `HealthPage` composes them. Each panel handles its own loading, error and empty states. The error for the whole page uses the query error from `healthQuery`, with Retry calling `refetch`.
  - MSW: `src/test/msw/handlers/admin.ts` with `adminHealthHandler` and `adminDlqHandler`. Register them in the default handler list the other handlers use.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/admin-health/HealthPage.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): health queues, workers, sandbox and quota panels"`

### Task 3: DLQ list with requeue and discard

- [ ] **Step 1: Write the failing test**

```tsx
// DlqPanel.test.tsx
it("lists dead-lettered messages with run id and death reason", async () => {
  // GET /api/v1/admin/dlq?queue=generation.dlq -> one message, runId "01JXRUN1", deathReason "rejected", deathCount 3
  const row = await screen.findByRole("row", { name: /3f9c0a1b/ });
  expect(within(row).getByRole("link", { name: "01JXRUN1" })).toHaveAttribute("href", "/runs/01JXRUN1");
  expect(within(row).getByText("rejected")).toBeInTheDocument();
});
it("a truncated list says only the first 50 are shown", async () => { /* truncated true -> note "Showing the first 50 messages." */ });
it("empty DLQ shows the empty message", async () => {
  // messages []
  expect(await screen.findByText("The dead-letter queue is empty.")).toBeInTheDocument();
});
it("requeue asks first, then posts the message id", async () => {
  await userEvent.click(await screen.findByRole("button", { name: "Requeue message 3f9c0a1b" }));
  const dialog = await screen.findByRole("alertdialog");
  await userEvent.click(within(dialog).getByRole("button", { name: "Requeue" }));
  expect(requeueBody).toEqual({ messageId: "3f9c0a1b2d4e5f60718293a4b5c6d7e8" });
  expect(await screen.findByText("Message requeued.")).toBeInTheDocument();
});
it("cancelling the confirm sends nothing", async () => {
  await userEvent.click(await screen.findByRole("button", { name: "Discard message 3f9c0a1b" }));
  await userEvent.click(within(await screen.findByRole("alertdialog")).getByRole("button", { name: "Cancel" }));
  expect(discardCalls).toBe(0);
});
it("discard posts to the discard route", async () => {
  // confirm discard: POST /api/v1/admin/dlq/generation.dlq/discard
  expect(discardCalls).toBe(1);
});
it("a 404 on requeue (message already gone) refreshes the list and says so", async () => {
  // MSW returns 404 NOT_FOUND
  expect(await screen.findByText("That message is no longer in the queue.")).toBeInTheDocument();
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `pnpm vitest run src/features/admin-health/DlqPanel.test.tsx`

- [ ] **Step 3: Implement**

  - `DlqPanel`: `dlqQuery("generation.dlq")`. A `Table` with caption "Dead-letter queue" and columns Message, Run, Reason, Deaths, Actions. The message column shows the first 8 characters of the id in mono. Each row has two `Button`s with `aria-label` "Requeue message {first 8 chars}" and "Discard message {first 8 chars}", using the same 8-char prefix as the visible text. The run id is a `Link` to `/runs/$runId` when present.
  - `ConfirmDialog` for each action. Requeue: title "Requeue this job?", description "It goes back on the generation queue with its original payload.", confirm label "Requeue". Discard: title "Discard this job?", description "It is removed from the queue and not run again. This cannot be undone.", confirm label "Discard".
  - Mutations in `api.ts`. On success: `toast.success("Message requeued.")` or `"Message discarded."`, then invalidate the DLQ and health keys. On 404: toast "That message is no longer in the queue." and invalidate. Other errors: `failureFeedback`.
  - The DLQ query uses the same 10 s refetch as the health query.

- [ ] **Step 4: Run it — expect PASS**

  Run: `pnpm vitest run src/features/admin-health/DlqPanel.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): DLQ list with requeue and discard confirmations"`

---

## Done when

- [ ] All tasks above are committed on `ticket/hlt-04`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), `pnpm lint`, `pnpm build` and the v1 suite.
- [ ] Non-admins and flag-off users see the 404 page at `/admin/health`, and an admin with the flag on sees the page.
- [ ] The page refreshes every 10 s and each data view shows loading, error, empty and ready states.
- [ ] No raw palette classes in feature code; the route file is ≤ 150 lines.
- [ ] PR description lists what this ticket **Produces** so E2E-02 can start (the `/admin/health` route, the DLQ confirmations, the query keys).
