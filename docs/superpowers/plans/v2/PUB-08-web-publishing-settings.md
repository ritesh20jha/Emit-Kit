# PUB-08 · Web: registry credentials + publishing settings

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give admins a credentials page for npm, PyPI and Maven Central (write-only secrets), and give project editors a publishing page that sets one target per source and generator.

**Lane:** WEB · **Depends on:** [PUB-02](PUB-02-publish-targets.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) · **Size budget:** ~750 changed lines (hard limit 1000) · **Branch:** `ticket/pub-08`

**Spec:** v2 §10 (`/orgs/$orgId/settings/credentials`, `/projects/$id/settings/publishing`), §6.4 · **Flag:** `DIRECT_PUBLISH` (the nav tab from SHELL-01 is hidden when off; the routes render a not-found state when off, because the API returns 404)

**Global constraints & review focus:** see [README](README.md). They apply to every task below. Review focus 3 applies: secrets are never pre-filled and never shown after save.

---

## Files

- Create: `frontend/src/routes/_app/orgs/$orgId/settings/credentials.tsx` (replace any placeholder SHELL-01 adds for this tab; ≤ 150 lines)
- Create: `frontend/src/routes/_app/projects/$id/settings/publishing.tsx` (≤ 150 lines)
- Create: `frontend/src/features/credentials/` — `CredentialsPage.tsx`, `CredentialsTable.tsx`, `CredentialDialog.tsx`, `MavenFields.tsx`, `schemas.ts` (zod), `api.ts`, `index.ts`
- Create: `frontend/src/features/publishing/` — `PublishingSettings.tsx`, `TargetRow.tsx`, `api.ts`, `schemas.ts`, `index.ts`
- Modify: `frontend/src/lib/api/queryKeys.ts` (add `publishCredentials(orgId)`, `publishTargets(projectId)`)
- Test: `frontend/src/features/credentials/credentials.test.tsx`, `frontend/src/features/publishing/publishing.test.tsx`

## Interfaces

- **Consumes:**
  - From [PUB-01](PUB-01-publish-schema-credentials.md) (API, generated types in `frontend/src/lib/api/generated/schema.d.ts`):
    - `GET /api/v1/orgs/{orgId}/publish-credentials` → 200 `{"credentials":[CredentialJson]}`, `CredentialJson = {"id","registry","name","metadata","secretSet","createdAt","rotatedAt"}`. Secret values are never returned.
    - `POST /api/v1/orgs/{orgId}/publish-credentials` body `{"registry","name","metadata","secret"}` → 201 `CredentialJson`. `secret` is a JSON **object** built by the form: npm `{"token":"…"}`, PyPI `{"token":"…"}`, Maven `{"token":"…","gpgPrivateKey":"…","gpgPassphrase":"…"}`.
    - `PUT /api/v1/orgs/{orgId}/publish-credentials/{cid}` (rotate) body `{"name?","metadata?","secret?"}` → 200. An absent `secret` keeps the stored bundle; a present one sets `rotatedAt`. `registry` cannot change.
    - `DELETE /api/v1/orgs/{orgId}/publish-credentials/{cid}` → 204, or 409 `CONFLICT` when a publish target uses the credential.
    - Maven metadata keys: `namespace`, `gpgKeyId` (PUB-01 requires them), plus `licenseName`, `licenseUrl`, `developerName` (PUB-06 reads them; PUB-08 is the first place they are entered).
  - From [PUB-02](PUB-02-publish-targets.md): `GET /api/v1/projects/{id}/publish-targets` → 200 `{"targets":[TargetJson]}`, `TargetJson = {"id","specSourceId","generator","registry","credentialId","mode","enabled"}` (`generator` ∈ `TYPESCRIPT|PYTHON|JAVA|KOTLIN`; `mode` ∈ `ON_MERGE|MANUAL`). `PUT /api/v1/projects/{id}/publish-targets` body `{"targets":[{"specSourceId","generator","credentialId","mode","enabled"}]}` replaces the whole list and returns 200 `{"targets":[…]}`. Permission: `CONFIG_EDIT`. Source names come from `GET /api/v1/projects/{id}/spec-sources` (SRC-02).
  - From [PUB-07](PUB-07-publish-triggers.md): `VersionResponse.publishes` (latest job per registry), used for "last publish result".
  - From [SHELL-01](SHELL-01-v2-navigation-shell.md): the org settings sub-nav (`settings.tsx` layout) and the project settings sub-tabs; `useFeature("DIRECT_PUBLISH")` from `@/lib/features`.
  - Existing UI: `SecretField` (`frontend/src/ui/SecretField.tsx`, `isSet` prop; `null` = keep, `""` = remove), `ConfirmDialog`, `Dialog`, `Select`, `FormField`, `Switch`, `Textarea`, `Badge`, `StatusPill`, `EmptyState`, `ErrorState`, `Skeleton`, `usePermission` from `@/lib/auth/permissions`, `toAppError` from `@/lib/api/appError`.
- **Produces:**
  - Routes: `/orgs/$orgId/settings/credentials` and `/projects/$id/settings/publishing`.
  - Components: `CredentialsPage({ orgId })`, `PublishingSettings({ projectId })`. Both render four states (loading, error, empty, data).
  - Form rules (zod in `schemas.ts`):
    - Credential name: required, 1–60 characters.
    - npm and PyPI: `token` required on create; on rotate it is optional (blank = keep).
    - Maven: `token`, `gpgPrivateKey` (textarea, must contain `BEGIN PGP PRIVATE KEY BLOCK`), `gpgPassphrase`, `namespace`, `gpgKeyId`, `licenseName`, `licenseUrl` (https URL), `developerName` required on create. On rotate, the three secret fields are optional, and the metadata fields are required.
  - Secret handling: a secret field shows "Set" (from `isSet`) and an empty input; the value is never pre-filled. The payload includes `secret` only when at least one secret field was typed on rotate.
  - Publishing rules: one row per enabled source × generator. A credential select only offers credentials whose `registry` matches the row's registry. Switching a row to "enabled" with no credential is blocked with an inline error. Mode is a `Select` (`On merge`, `Manual`).

## Tasks

### Task 1: Credentials page (list, create, rotate, delete)

- [ ] **Step 1: Write the failing test**

```tsx
// credentials.test.tsx (MSW for the API)
test("npm credential needs a token on create", async () => { });
test("maven credential requires token, GPG key, passphrase, namespace, GPG key id, license and developer", async () => { });
test("gpg key must contain a PGP private key block", async () => { });
test("secret fields show Set and are never pre-filled", async () => { });
test("rotate sends only the secret fields that were typed", async () => { });
test("delete asks for confirmation; a 409 shows the in-use message", async () => { });
test("members without the admin role see a no-access state", async () => { });
test("flag off: the page renders the not-found state", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/credentials`

- [ ] **Step 3: Implement**
  - `api.ts`: `publishCredentialsQuery(orgId)`, `useCreateCredential`, `useRotateCredential`, `useDeleteCredential` (TanStack Query mutations that invalidate `qk.publishCredentials(orgId)`). Use `api.GET/POST/PUT/DELETE` from `@/lib/api/client`.
  - `schemas.ts`: the rules in **Produces**, one zod schema per registry plus a discriminated union on `registry`.
  - `CredentialsTable.tsx`: columns name, registry (`Badge`), "Secret" (`Set` badge), last rotated (`formatDate`), actions (Rotate, Delete). Use the table pattern from `ResponsiveTable`.
  - `CredentialDialog.tsx`: create and rotate. `MavenFields.tsx` renders the Maven fields; the GPG key is a `Textarea` with `spellCheck={false}`.
  - `CredentialsPage.tsx`: `usePermission("PUBLISH_MANAGE", orgId)` gates the add and rotate actions. Delete uses `ConfirmDialog`. 409 shows the detail text, not a generic error.
  - Route file: `createFileRoute("/_app/orgs/$orgId/settings/credentials")`, renders `<Feature flag="DIRECT_PUBLISH">` around `CredentialsPage`; the fallback is the not-found state.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/credentials`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): registry credentials page"`

### Task 2: Publishing settings per source and generator

- [ ] **Step 1: Write the failing test**

```tsx
// publishing.test.tsx
test("one row per enabled source and generator", async () => { });
test("credential select offers only credentials for the row's registry", async () => { });
test("enabling a row without a credential shows an inline error", async () => { });
test("mode and enabled save together through PUT publish-targets", async () => { });
test("last publish result shows the newest job status for the row's registry", async () => { });
test("editor without CONFIG_EDIT sees read-only values", async () => { });
test("flag off: the page renders the not-found state", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/publishing`

- [ ] **Step 3: Implement**
  - `api.ts`: `publishTargetsQuery(projectId)` and `useSavePublishTargets(projectId)`; the save sends the whole `targets` list (PUT replaces it).
  - `PublishingSettings.tsx`: a form with `react-hook-form` and the zod schema from `schemas.ts`. Dirty state drives the save button; unsaved guard uses the same hook as the config form. Read-only values when `usePermission("CONFIG_EDIT", project.orgId)` is false.
  - `TargetRow.tsx`: a `Switch` for enabled, `Select` for credential (filtered by registry), `Select` for mode, and the last result (`StatusPill` from the newest version's `publishes`, read through `versionsQuery(projectId)`).
  - Route file `projects/$id/settings/publishing.tsx`: `<Feature flag="DIRECT_PUBLISH">` plus `Route` export only; under 150 lines.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/publishing`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): publishing settings per source and generator"`

### Task 3: Navigation check and route size

- [ ] **Step 1: Write the failing test**

```tsx
// in credentials.test.tsx
test("Credentials tab appears in org settings only with DIRECT_PUBLISH on", async () => { });
test("Publishing tab appears in project settings only with DIRECT_PUBLISH on", async () => { });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/credentials src/features/publishing`

- [ ] **Step 3: Implement** the tab wiring if SHELL-01 left the tab entries out for these routes, using the `alsoActiveAt` pattern SHELL-01 uses. Check both route files with `wc -l` (≤ 150).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run && pnpm lint`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): publishing tabs behind DIRECT_PUBLISH"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-08`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on (the tabs and routes follow the flag).
- [ ] PR description lists the routes and the Maven metadata keys so E2E-01 and PUB-09 can rely on them. It states that `licenseName`, `licenseUrl` and `developerName` are entered here for PUB-06 to read.
