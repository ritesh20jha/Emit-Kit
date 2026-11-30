# SHELL-01 · v2 navigation: org Settings sub-pages, sidebar entries, top-bar slot

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the v2 navigation hooks (Settings sub-nav, Analytics and Audit sidebar entries, a top-bar actions slot), each shown only when its flag is on.

**Lane:** WEB · **Depends on:** [FLAG-01](FLAG-01-feature-flags.md) · **Size budget:** ~450 changed lines (hard limit 1000) · **Branch:** `ticket/shell-01`

**Spec:** v2 §10 (sidebar items, org Settings area) · **Flag:** none on this ticket itself. Each nav entry is gated by the flag named in its row below.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `frontend/src/routes/_app/orgs/$orgId/settings.tsx` (becomes a layout route: sub-nav plus `<Outlet />`, 12 lines today)
- Create: `frontend/src/routes/_app/orgs/$orgId/settings/index.tsx` (General child: the current `OrgSettings` content)
- Create: `frontend/src/features/orgs/SettingsLayout.tsx` (sub-nav built on `RouteTabs` from `@/ui`)
- Modify: `frontend/src/features/orgs/index.ts` (export `SettingsLayout`)
- Modify: `frontend/src/features/shell/Sidebar.tsx` (flag-gated entries, see Interfaces)
- Modify: `frontend/src/features/shell/TopBar.tsx` (adds `actions` prop)
- Test: `frontend/src/features/orgs/SettingsLayout.test.tsx`
- Test: `frontend/src/features/shell/SidebarFlags.test.tsx`
- Test: `frontend/src/features/shell/TopBarActions.test.tsx`

Child routes for Tokens, Invites, Notifications and Credentials are not created here. Their own tickets create them. This ticket adds the nav entries only, and each entry stays hidden while its flag is off, so no link reaches a missing route.

## Interfaces

- **Consumes** (from FLAG-01, `frontend/src/lib/features/index.ts`):
  - `type FeatureFlag`
  - `useFeature(flag: FeatureFlag, orgId?: string): boolean`
- **Consumes** (existing):
  - `RouteTabs` and `RouteTab` from `@/ui` (`src/ui/RouteTabs.tsx`; `tabs: RouteTab[]`, `label?: string`).
  - `OrgSettings` from `@/features/orgs`.
  - `Sidebar`, `TopBar` in `src/features/shell/`.
- **Produces:**
  - Settings sub-nav tabs. `SettingsLayout` renders one `RouteTab` per item below. An item is listed only when `useFeature(flag, orgId)` is true. The General item has no flag and is always listed.

    | Label | `to` | Flag |
    |---|---|---|
    | General | `/orgs/$orgId/settings` | none |
    | Tokens | `/orgs/$orgId/settings/tokens` | `API_TOKENS` |
    | Invites | `/orgs/$orgId/settings/invites` | `INVITES` |
    | Notifications | `/orgs/$orgId/settings/notifications` | `NOTIFICATIONS` |
    | Credentials | `/orgs/$orgId/settings/credentials` | `DIRECT_PUBLISH` |

    The General tab has no `alsoActiveAt`, and its route is `_app/orgs/$orgId/settings/index.tsx`.
  - Sidebar entries. `SECTIONS` in `Sidebar.tsx` gains an optional `flag` per entry. Projects, Members and Settings keep no flag. Two entries follow, listed after Settings:

    | Label | Icon (lucide) | `to` | Flag |
    |---|---|---|---|
    | Analytics | `BarChart3` | `/orgs/$orgId/analytics` | `ANALYTICS` |
    | Audit | `ScrollText` | `/orgs/$orgId/audit` | `AUDIT_LOG` |

    The flag check runs in a child component `SidebarLink({ section, orgId, onNavigate })`, because a hook cannot run inside `SECTIONS.map`. `SidebarLink` returns `null` when `useFeature(section.flag, orgId)` is false. The typed-router cast `as "/"` is used as in the existing Sidebar.
  - `TopBarProps` gains `actions?: ReactNode`. The bar renders it in the right-hand group, before `ThemeMenu`, inside `<div data-slot="top-bar-actions">`. When `actions` is undefined nothing is rendered there. NTF-08 passes the notification bell through this prop.

## Tasks

### Task 1: Settings layout and General child

- [ ] **Step 1: Write the failing test**

`frontend/src/features/orgs/SettingsLayout.test.tsx`:

```tsx
it("lists General and no flagged tab when every flag is off", () => { });
// renderWithProviders(<SettingsLayout orgId="org1"><p>body</p></SettingsLayout>, { me: { ...defaultMe, features: [] } })
// expect links: ["General"] only; the body renders.

it("shows Tokens when API_TOKENS is on for the org", () => { });
// server.use(http.get("/api/v1/me", ({ request }) => HttpResponse.json({ ...defaultMe, features: new URL(request.url).searchParams.get("orgId") === "org1" ? ["API_TOKENS"] : [] })))
// expect links: ["General", "Tokens"]

it("hides Invites for an org not on the allowlist", () => { });
// features ["INVITES"] only for orgId "org2" -> SettingsLayout orgId="org1" lists only General
```

- [ ] **Step 2: Run it — expect FAIL**

Run (from `frontend/`, Node 22): `pnpm vitest run src/features/orgs/SettingsLayout.test.tsx`

- [ ] **Step 3: Implement**

1. `SettingsLayout.tsx` (`export function SettingsLayout({ orgId, children }: { orgId: string; children: ReactNode })`):
   - Calls `useFeature` once per flagged tab. Assembles the `RouteTab[]` (`to` is `` `/orgs/${orgId}/settings/tokens` `` and so on, as typed paths, with the `as "/"` cast the Sidebar uses). Renders `<RouteTabs tabs={tabs} label="Organization settings" />` above `children`.
2. `routes/_app/orgs/$orgId/settings.tsx` becomes:
   ```tsx
   export const Route = createFileRoute("/_app/orgs/$orgId/settings")({ component: SettingsRoute });
   function SettingsRoute() {
     const { orgId } = Route.useParams();
     return <SettingsLayout orgId={orgId}><Outlet /></SettingsLayout>;
   }
   ```
   `Outlet` comes from `@tanstack/react-router`.
3. `routes/_app/orgs/$orgId/settings/index.tsx` holds the old body: `createFileRoute("/_app/orgs/$orgId/settings/")` and `<OrgSettings orgId={orgId} />`.
4. Export `SettingsLayout` from `features/orgs/index.ts`.
5. Regenerate the route tree (`pnpm tsr generate` or the dev server; `routeTree.gen.ts` changes with it).

- [ ] **Step 4: Run it — expect PASS**

Run: `pnpm vitest run src/features/orgs/SettingsLayout.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): org settings sub-nav layout"`

### Task 2: Sidebar Analytics and Audit entries

- [ ] **Step 1: Write the failing test**

`frontend/src/features/shell/SidebarFlags.test.tsx`:

```tsx
it("hides Analytics and Audit when their flags are off", () => { });
// <Sidebar orgs={[org1]} currentOrgId="org1" />, features [] -> no link named "Analytics" or "Audit"; "Settings" present

it("shows Analytics only when ANALYTICS is on for the org", () => { });
// features ["ANALYTICS"] for org1 -> link "Analytics" with href "/orgs/org1/analytics"; no "Audit"

it("shows Audit only when AUDIT_LOG is on", () => { });
// features ["AUDIT_LOG"] -> link "Audit" href "/orgs/org1/audit"
```

`frontend/src/features/shell/TopBarActions.test.tsx`:

```tsx
it("renders the actions slot content", () => { });   // <TopBar user={...} actions={<button>Bell</button>} /> -> button "Bell" inside [data-slot="top-bar-actions"]
it("renders no slot when actions is undefined", () => { }); // container has no [data-slot="top-bar-actions"]
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `pnpm vitest run src/features/shell/SidebarFlags.test.tsx src/features/shell/TopBarActions.test.tsx`

- [ ] **Step 3: Implement**

1. `Sidebar.tsx`: add `flag?: FeatureFlag` to the section type. Add the two entries with `flag` set. Replace the `SECTIONS.map` link body with `<SidebarLink>` (see Interfaces). Keep the existing `aria-current` classes and the `activeOptions={{ exact: true }}`.
2. `TopBar.tsx`: add `actions?: ReactNode` to `TopBarProps`. Render `{actions && <div data-slot="top-bar-actions" className="flex items-center gap-3">{actions}</div>}` before `<ThemeMenu />`.

- [ ] **Step 4: Run it — expect PASS**

Run: `pnpm vitest run src/features/shell`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): flag-gated Analytics and Audit sidebar entries, top-bar actions slot"`

---

## Done when

- [ ] All tasks above are committed on `ticket/shell-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Existing `shell.test.tsx` and `OrgSettings` tests still pass.
- [ ] With every flag off the Settings sub-nav shows General only, the sidebar matches v1, and the top bar looks as before.
- [ ] `routes/_app/orgs/$orgId/settings.tsx` and `settings/index.tsx` are each under 150 lines.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the `SettingsLayout` tab table with flags, the sidebar entries, `TopBarProps.actions`.
