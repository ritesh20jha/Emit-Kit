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
- Create: `frontend/src/features/orgs/SettingsLayout.tsx` (page header plus sub-nav built on `RouteTabs` from `@/ui`)
- Modify: `frontend/src/features/orgs/OrgSettings.tsx` (its `PageHeader` moves to `SettingsLayout`)
- Modify: `frontend/src/features/orgs/index.ts` (export `SettingsLayout`)
- Modify: `frontend/src/features/shell/Sidebar.tsx` (flag-gated entries, see Interfaces)
- Modify: `frontend/src/routeTree.gen.ts` (regenerated, not hand-edited)
- Modify: `frontend/src/features/shell/TopBar.tsx` (adds the `actions` prop: the `TopBarActions` slot the brief names is this prop, not a file; NTF-08 already consumes it this way)
- Test: `frontend/src/features/orgs/SettingsLayout.test.tsx`
- Test: `frontend/src/features/shell/SidebarFlags.test.tsx`
- Test: `frontend/src/features/shell/TopBarActions.test.tsx`

Child routes for Tokens, Invites, Notifications and Credentials are not created here. Their own tickets create them. This ticket adds the nav entries only, and each entry stays hidden while its flag is off, so no link reaches a missing route.

## Interfaces

- **Consumes** (from FLAG-01, `frontend/src/lib/features/index.ts`):
  - `type FeatureFlag`
  - `useFeature(flag: FeatureFlag, orgId?: string): boolean` and `<Feature flag orgId>` (false / hidden while loading, so flagged entries never flash in)
- **Consumes** (existing):
  - `RouteTabs` and `RouteTab` from `@/ui` (`src/ui/RouteTabs.tsx`; `tabs: RouteTab[]`, `label?: string`; `RouteTab.to` is a plain `string`, so no typed-router cast is needed).
  - `PageHeader` from `@/ui`; `OrgSettings` today renders `PageHeader title="Settings" description="Organization details and how they are kept in step with GitHub."`.
  - `OrgSettings` from `@/features/orgs`.
  - `Sidebar`, `TopBar` in `src/features/shell/`.
  - Route guards: this ticket adds no route, so it uses no `featuresQueryOptions`. Page tickets that gate a whole route (`beforeLoad`) use FLAG-01's exported `featuresQueryOptions(orgId)`.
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
  - **Header ownership.** `SettingsLayout` renders the one `PageHeader` (title "Settings", the description above), then the tabs, then `children`, inside `flex flex-col gap-6`. `OrgSettings` loses its `PageHeader`. Child pages added by TOK-03, INV-03, NTF-07 and PUB-08 render **no** `PageHeader` of their own; they may start with a section heading.
  - **v1 look.** `RouteTabs` renders only when two or more tabs are listed. With every flag off the page is the v1 Settings page (same header, no tab strip).
  - Sidebar entries. `SECTIONS` in `Sidebar.tsx` gains an optional `flag` per entry. Projects, Members and Settings keep no flag. Two entries follow, listed after Settings:

    | Label | Icon (lucide) | `to` | Flag |
    |---|---|---|---|
    | Analytics | `BarChart3` | `/orgs/$orgId/analytics` | `ANALYTICS` |
    | Audit | `ScrollText` | `/orgs/$orgId/audit` | `AUDIT_LOG` |

    The map body moves into `SidebarLink({ section, orgId })` (the existing `Link` markup, unchanged). A flagged section renders as `<Feature flag={section.flag} orgId={orgId}><SidebarLink …/></Feature>`; an unflagged one as `<SidebarLink …/>`. No hook is called conditionally. The typed-router cast `as "/"` stays, as in the existing Sidebar (these routes are not in the route tree yet).
  - `TopBarProps` gains `actions?: ReactNode`. The bar renders it in the right-hand group, before `ThemeMenu`, inside `<div data-slot="top-bar-actions">`. When `actions` is undefined nothing is rendered there. NTF-08 passes the notification bell through this prop.

## Tasks

### Task 1: Settings layout and General child

- [ ] **Step 1: Write the failing test**

`frontend/src/features/orgs/SettingsLayout.test.tsx`. `RouteTabs` needs a router, so every render passes `route: "/orgs/org1/settings"`:

```tsx
it("renders the Settings header and no tab strip when every flag is off", async () => { });
// renderWithProviders(<SettingsLayout orgId="org1"><p>body</p></SettingsLayout>, { route: "/orgs/org1/settings", me: { ...defaultMe, features: [] } })
// heading "Settings" present; no navigation named "Organization settings"; the body renders.

it("shows Tokens when API_TOKENS is on for the org", () => { });
// server.use(http.get("/api/v1/me", ({ request }) => HttpResponse.json({ ...defaultMe, features: new URL(request.url).searchParams.get("orgId") === "org1" ? ["API_TOKENS"] : [] })))
// await: navigation "Organization settings" with links ["General", "Tokens"]; General href "/orgs/org1/settings"

it("hides Invites for an org not on the allowlist", () => { });
// features ["INVITES"] only for orgId "org2" -> SettingsLayout orgId="org1" shows no tab strip

it("OrgSettings renders no PageHeader of its own", async () => { });
// renderWithProviders(<OrgSettings orgId="org1" />, { route: "/orgs/org1/settings" }) -> no heading level 1 "Settings"
```

- [ ] **Step 2: Run it — expect FAIL**

Run (from `frontend/`, Node 22): `pnpm vitest run src/features/orgs/SettingsLayout.test.tsx`

- [ ] **Step 3: Implement**

1. `SettingsLayout.tsx` (`export function SettingsLayout({ orgId, children }: { orgId: string; children: ReactNode })`):
   - Calls `useFeature(flag, orgId)` once per flagged tab, unconditionally, in table order. Assembles the `RouteTab[]` (`to` is the plain string `` `/orgs/${orgId}/settings/tokens` `` and so on). Renders the `PageHeader` moved from `OrgSettings`, then `{tabs.length > 1 && <RouteTabs tabs={tabs} label="Organization settings" />}`, then `children`.
   - Remove the `PageHeader` from `OrgSettings.tsx`; keep its body.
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
5. Regenerate the route tree: the TanStack router plugin rewrites `frontend/src/routeTree.gen.ts` during `pnpm build` (there is no separate CLI script). Run it once and commit the result.

- [ ] **Step 4: Run it — expect PASS**

Run: `pnpm vitest run src/features/orgs/SettingsLayout.test.tsx`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): org settings sub-nav layout"`

### Task 2: Sidebar Analytics and Audit entries

- [ ] **Step 1: Write the failing test**

`frontend/src/features/shell/SidebarFlags.test.tsx`:

```tsx
it("hides Analytics and Audit when their flags are off", () => { });
// renderWithProviders(<Sidebar orgs={[org1]} currentOrgId="org1" />, { route: "/orgs/org1" }), features [] -> no link "Analytics" or "Audit"; "Settings" present

it("keeps the v1 entries and their order", () => { });  // links in order: Projects, Members, Settings (flags off)

it("shows Analytics only when ANALYTICS is on for the org", () => { });
// /me?orgId=org1 returns features ["ANALYTICS"] -> await link "Analytics" href "/orgs/org1/analytics"; no "Audit"

it("shows Audit only when AUDIT_LOG is on", () => { });
// features ["AUDIT_LOG"] -> link "Audit" href "/orgs/org1/audit"
```

`frontend/src/features/shell/TopBarActions.test.tsx`:

```tsx
it("renders the actions slot content", () => { });   // renderWithProviders(<ThemeProvider><TopBar user={...} actions={<button>Bell</button>} /></ThemeProvider>, { route: "/" }) (ThemeMenu needs ThemeProvider, as in shell.test.tsx) -> button "Bell" inside [data-slot="top-bar-actions"], before the theme menu
it("renders no slot when actions is undefined", () => { }); // container has no [data-slot="top-bar-actions"]
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `pnpm vitest run src/features/shell/SidebarFlags.test.tsx src/features/shell/TopBarActions.test.tsx`

- [ ] **Step 3: Implement**

1. `Sidebar.tsx`: type `SECTIONS` as `{ label: string; path: string; icon: LucideIcon; flag?: FeatureFlag }[]`. Add the two entries (`path: "/analytics"`, `"/audit"`) with `flag` set. Replace the `SECTIONS.map` link body with `<SidebarLink>`, wrapped in `<Feature>` for flagged sections (see Interfaces). Keep the existing classes, the `as "/"` cast and `activeOptions={{ exact: true }}`.
2. `TopBar.tsx`: add `actions?: ReactNode` to `TopBarProps`. Render `{actions && <div data-slot="top-bar-actions" className="flex items-center gap-3">{actions}</div>}` before `<ThemeMenu />`.

- [ ] **Step 4: Run it — expect PASS**

Run: `pnpm vitest run src/features/shell src/features/orgs` then `pnpm tsc --noEmit`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): flag-gated Analytics and Audit sidebar entries, top-bar actions slot"`

---

## Done when

- [ ] All tasks above are committed on `ticket/shell-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. Existing `shell.test.tsx`, `commands.test.tsx` and the `OrgSettings` tests in `members.test.tsx` still pass. (The sidebar now reads `GET /me?orgId=` once per org through FLAG-01's `qk.features(orgId)` query, answered by the default MSW `/me` handler, so tests that stub `/me` with their own object keep working: a response without `features` counts as every flag off.)
- [ ] With every flag off the Settings sub-nav shows General only, the sidebar matches v1, and the top bar looks as before.
- [ ] `routes/_app/orgs/$orgId/settings.tsx` and `settings/index.tsx` are each under 150 lines.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the `SettingsLayout` tab table with flags, the header-ownership rule for child pages, the sidebar entries, `TopBarProps.actions`.
