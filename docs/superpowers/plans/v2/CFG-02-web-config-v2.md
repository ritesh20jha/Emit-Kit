# CFG-02 · Web: config form for v2 outputs and languages

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The config form offers the v2 outputs, the Go, C# and Kotlin languages, their package fields, the docs-site base path and the generated-tests toggle, each shown only while its flag is on, with zod rules that mirror CFG-01.

**Lane:** WEB · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md) · **Size budget:** ~600 changed lines (hard limit 1000) · **Branch:** `ticket/cfg-02`

**Spec:** v2 §6.1–6.2, §10 · **Flag:** `OUTPUT_POSTMAN`, `OUTPUT_MOCK`, `OUTPUT_REACT_QUERY`, `OUTPUT_DOCS_SITE`, `SDK_GO`, `SDK_CSHARP`, `SDK_KOTLIN`, `SDK_TESTS` (UI hidden when off; the API already rejects them via CFG-01)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `frontend/src/features/config/schema.ts`
- Modify: `frontend/src/features/config/ConfigForm.tsx`
- Modify: `frontend/src/features/config/sections/OutputsSection.tsx`
- Modify: `frontend/src/features/config/sections/LanguagesSection.tsx`
- Modify: `frontend/src/features/config/sections/PackagesSection.tsx`
- Create: `frontend/src/features/config/sections/DocsSiteSection.tsx`
- Create: `frontend/src/features/config/sections/TestsSection.tsx`
- Test: `frontend/src/features/config/config.test.tsx` (extend), `frontend/src/features/config/schema.test.ts`

## Interfaces

- **Consumes:** the generated types `components["schemas"]["ConfigRequest"]` and `ConfigResponse` with the fields added by CFG-01 (`goModulePath`, `nugetPackageId`, `kotlinGroupId`, `kotlinArtifactId`, `docsSiteBasePath`, `generateTests`); `useFeature(key)` and `<Feature flag>` from FLAG-01 (`frontend/src/lib/features/`); `Panel` and `CheckGroup` (existing).
- **Produces:**
- `schema.ts` exports:
  - `OUTPUT_KINDS = ["SDK", "CLI", "MCP", "DOCS", "POSTMAN", "MOCK", "REACT_QUERY", "DOCS_SITE"] as const`
  - `SDK_LANGUAGES = ["typescript", "python", "java", "go", "csharp", "kotlin"] as const`
  - `OUTPUT_FLAGS: Record<OutputKind, FeatureKey | null>`: `POSTMAN→"OUTPUT_POSTMAN"`, `MOCK→"OUTPUT_MOCK"`, `REACT_QUERY→"OUTPUT_REACT_QUERY"`, `DOCS_SITE→"OUTPUT_DOCS_SITE"`, the rest `null`.
  - `LANGUAGE_FLAGS`: `go→"SDK_GO"`, `csharp→"SDK_CSHARP"`, `kotlin→"SDK_KOTLIN"`, the rest `null`.
  - `configSchema` gains `goModulePath`, `nugetPackageId`, `kotlinGroupId`, `kotlinArtifactId`, `docsSiteBasePath`, `generateTests` (boolean). All text fields use the existing `text` rule (trim, ≤ 255).
  - `toValues` and `toRequest` map the six new fields. `toRequest` sends `generateTests` as sent and blank text as `null`.
- **Cross-field rules** (`configSchema.superRefine`, same field names and messages as the server):
  - `go` in languages → `goModulePath` required: `Enter the Go module path for Go.`
  - `csharp` → `nugetPackageId` required: `Enter the NuGet package ID for C#.`
  - `kotlin` → `kotlinGroupId` and `kotlinArtifactId` required: `Enter the Maven group ID for Kotlin.` and `Enter the artifact ID for Kotlin.`
  - `REACT_QUERY` in outputs without `typescript` → path `outputs`: `React Query hooks need the TypeScript SDK.`
  - `docsSiteBasePath` non-blank and not starting with `/` → `Start the base path with a slash.`
- **Visibility:** an option (output or language) is listed only when its flag is on, or when it is already selected in the form (so a saved value is never hidden). `TestsSection` and `DocsSiteSection` render only when `SDK_TESTS` is on, respectively when `DOCS_SITE` is selected.

## Tasks

### Task 1: Schema rules

- [ ] **Step 1: Write the failing test**

```ts
// frontend/src/features/config/schema.test.ts
it("requires a Go module path when Go is chosen", () => {
  const r = configSchema.safeParse({ ...base, outputs: ["SDK"], sdkLanguages: ["go"], goModulePath: "" });
  expect(messages(r)).toContain("Enter the Go module path for Go.");
});
it("rejects React Query without TypeScript", () => {
  const r = configSchema.safeParse({ ...base, outputs: ["REACT_QUERY"], sdkLanguages: ["python"] });
  expect(messagesAt(r, "outputs")).toContain("React Query hooks need the TypeScript SDK.");
});
it("requires both Kotlin coordinates", () => {
  const r = configSchema.safeParse({ ...base, outputs: ["SDK"], sdkLanguages: ["kotlin"], kotlinGroupId: "com.acme" });
  expect(messages(r)).toContain("Enter the artifact ID for Kotlin.");
});
it("docs base path must start with a slash", () => {
  const r = configSchema.safeParse({ ...base, docsSiteBasePath: "docs" });
  expect(messages(r)).toContain("Start the base path with a slash.");
});
it("toRequest sends blank package fields as null", () => {
  expect(toRequest({ ...base, goModulePath: "" }).goModulePath).toBeNull();
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && nvm use 22.23.2 && pnpm vitest run src/features/config/schema.test.ts`

- [ ] **Step 3: Implement** the constants, the six fields, the `superRefine` rules and `toValues`/`toRequest` as in Interfaces. Keep the v1 rules untouched.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/config/schema.test.ts`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): config schema rules for v2 outputs and languages"`

### Task 2: Flag-gated outputs and languages

- [ ] **Step 1: Write the failing test**

```tsx
// frontend/src/features/config/config.test.tsx (extend)
it("hides the Postman output while OUTPUT_POSTMAN is off", () => {
  renderConfigForm({ features: [] });
  expect(screen.queryByLabelText("Postman")).toBeNull();
});
it("shows the Postman output when OUTPUT_POSTMAN is on", () => {
  renderConfigForm({ features: ["OUTPUT_POSTMAN"] });
  expect(screen.getByLabelText("Postman")).toBeInTheDocument();
});
it("keeps a selected but now-disabled output visible", () => {
  renderConfigForm({ features: [], config: { outputs: ["POSTMAN"] } });
  expect(screen.getByLabelText("Postman")).toBeChecked();
});
it("lists Go only with SDK_GO", () => { /* same pattern on LanguagesSection */ });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/config/config.test.tsx`

- [ ] **Step 3: Implement**
  - `OUTPUT_LABELS` and `LANGUAGE_LABELS` gain `Postman`, `Mock server`, `React Query hooks`, `Docs site`, `Go`, `C#`, `Kotlin`.
  - `OutputsSection` and `LanguagesSection` build their `choices` from the constants and filter them against the flags. Read each flag once per render with FLAG-01's `useFeature(key)`, looping over a fixed list of flag keys so the hook call order never changes. Keep an option when it is already in `field.value`.
  - `ConfigForm` passes the flag set down; no new props on the sections beyond what they read from `useFormContext`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/config`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): show v2 outputs and languages behind their flags"`

### Task 3: Package fields, docs base path and tests toggle

- [ ] **Step 1: Write the failing test**

```tsx
it("shows Go, NuGet and Kotlin fields only for their language", () => {
  renderConfigForm({ features: ["SDK_GO", "SDK_CSHARP", "SDK_KOTLIN"], values: { sdkLanguages: ["go"], outputs: ["SDK"] } });
  expect(screen.getByLabelText("Go module path")).toBeInTheDocument();
  expect(screen.queryByLabelText("NuGet package ID")).toBeNull();
});
it("shows the docs base path only when DOCS_SITE is selected", () => { /* ... */ });
it("hides the generate-tests toggle while SDK_TESTS is off", () => { /* ... */ });
it("sends generateTests as the toggle value", () => { /* request body contains generateTests: false */ });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && pnpm vitest run src/features/config/config.test.tsx`

- [ ] **Step 3: Implement**
  - `PackagesSection`: add `FormField`s for `goModulePath` ("Go module path"), `nugetPackageId` ("NuGet package ID"), `kotlinGroupId` ("Kotlin group ID"), `kotlinArtifactId` ("Kotlin artifact ID"), each rendered only when its language is in `sdkLanguages`, using the same `FormField` and `Input` components as the existing package fields.
  - `DocsSiteSection.tsx`: a `FormField` for `docsSiteBasePath` ("Docs base path", description "Path the docs site is served under on GitHub Pages, such as /my-api/."), shown only when `outputs` includes `DOCS_SITE`.
  - `TestsSection.tsx`: a checkbox "Generate SDK tests" bound to `generateTests`, wrapped in `<Feature flag="SDK_TESTS">`, shown when any SDK language is selected.
  - `ConfigForm` mounts `DocsSiteSection` and `TestsSection` inside the outputs column. Keep the route file (`routes/_app/projects/$id/config.tsx`) unchanged, under 150 lines.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && pnpm vitest run src/features/config && pnpm lint`

- [ ] **Step 5: Commit**: `git commit -m "feat(web): package fields, docs base path and tests toggle in config"`

---

## Done when

- [ ] All tasks above are committed on `ticket/cfg-02`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines), the frontend lint and the v1 suite.
- [ ] With every v2 flag off, the config form looks and saves exactly as in v1.
- [ ] The feature is off by default behind each flag above and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: the form fields, the zod rules and the flag gating.
