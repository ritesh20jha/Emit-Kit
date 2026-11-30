# GEN-13 · Go SDK: module, client, errors

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `GoSdkGenerator` (`GO_SDK`) emits the Go module, the client with functional options, the `*APIError` type, the user-owned `custom/` stub and the README, byte-stable and matching golden files; it is registered in the worker like the v1 generators.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-13`

**Spec:** v2 §6.1 (Go row), §6.3 (README per template) · **Flag:** `SDK_GO` (enforced by CFG-01 at config save and by the worker's selection; the generator itself has no flag check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create (module): `backend/generators/go-sdk/build.gradle.kts`, `backend/generators/go-sdk/src/main/java/dev/emitkit/gen/gosdk/{GoSdkGenerator,GoClientView,package-info}.java`
- Create (templates): `backend/generators/go-sdk/src/main/resources/templates/go-sdk/{go.mod,client.go,errors.go,custom-doc.go,README.md}.mustache`
- Create (test): `backend/generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/GoSdkGeneratorTest.java`; goldens under `backend/generators/go-sdk/src/test/resources/golden/{fixture}/`
- Modify: `backend/settings.gradle.kts` (add `"generators:go-sdk"` to `include`, after `"generators:java-sdk"`)
- Modify: `backend/worker-app/build.gradle.kts` (add `implementation(project(":generators:go-sdk"))`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (add `new GoSdkGenerator()` to the default list)
- Modify: `backend/spec-engine/src/main/java/dev/emitkit/spec/naming/Language.java` (add `GO`), `ReservedWords.java` (Go set), `NameStrategy.java` (Go cases), `backend/spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java` (Go cases)

## Interfaces

- **Consumes:** `Generator`, `GeneratorContext`, `GeneratorId.GO_SDK`, `PackageNames.goModulePath()` (CFG-01), `Templates` or `TemplateResolver` (GEN-30; use the resolver with the same `forGenerator(name)` / `render(template, context)` shape as `Templates`), `GeneratedFile`, `FileKind`, `GoldenFiles`, `FixtureSpecs` (core test fixtures), `NameStrategy.forLanguage(Language.GO)` (this ticket).
- **Produces:**
- `GoSdkGenerator implements Generator`, id `GO_SDK`, files under `{outputDir}sdk/go/`:

  | Path | Kind | Content |
  |---|---|---|
  | `go.mod` | GENERATED | `module {goModulePath}` then `go 1.23`, no requires |
  | `client.go` | GENERATED | `Client`, `Option`, `New{Client}`, `do` |
  | `errors.go` | GENERATED | `APIError` |
  | `custom/doc.go` | CUSTOM_STUB | `package custom` with a doc comment |
  | `README.md` | GENERATED | GEN-30 README format |

- **Package name:** the last element of `goModulePath`, lowercased, with every character outside `[a-z0-9]` removed; if empty or starting with a digit, `sdk` is prefixed. Example: `github.com/acme/pets-sdk` → `petssdk`. Every generated `.go` file uses it.
- **Client name:** `NameStrategy.forLanguage(Language.GO).type(info.title)` with `Client` appended once. `Petstore` → `PetstoreClient`.
- **`client.go`:**
  ```go
  type Option func(*Client)
  type RequestEditor func(*http.Request) error

  type Client struct {
      baseURL    *url.URL
      httpClient *http.Client
      editors    []RequestEditor
      // one exported field per tag, set by New{Client}; GEN-14 fills the services
  }

  func New{Client}(opts ...Option) *{Client}   // default base URL = first server URL
  func WithBaseURL(raw string) Option
  func WithHTTPClient(hc *http.Client) Option
  func WithHeader(key, value string) Option   // added to every request
  func WithRequestEditor(fn RequestEditor) Option
  func With{Scheme}(...) Option              // one per security scheme, see below

  func (c *Client) do(ctx context.Context, method, path string, query url.Values,
      header http.Header, body any, out any) error
  ```
- **Security options:** one per scheme in `components.securitySchemes`, named `With` + `NameStrategy.type(schemeName)`: `http bearer` → `(token string)` sets `Authorization: Bearer`; `http basic` → `(username, password string)` sets Basic auth; `apiKey` → `(value string)` places the key in the scheme's `in` (header, query or cookie) under its `name`. Each becomes a `RequestEditor` appended to `editors`; `do` runs every editor on every request.
- **`do` behaviour:** marshals `body` to JSON when non-nil (`Content-Type: application/json`), runs the editors, sends the request with `ctx`. A non-2xx status returns `*APIError`. A 2xx response with a body decodes into `out` when `out` is non-nil. Decoding stops at the first error and returns it.
- **`errors.go`:**
  ```go
  type APIError struct {
      StatusCode int
      Status     string
      Body       []byte
      Header     http.Header
  }
  func (e *APIError) Error() string // "<Status>: HTTP <StatusCode>"
  ```
- **Naming:** `NameStrategy.forLanguage(Language.GO)`: `type` and `member` are PascalCase (exported identifiers, so `encoding/json` can see fields); `file` is snake_case. Go keywords escape with a trailing `_`. Reserved Go words are `break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var`.
- **Errors:** a null `goModulePath` throws `IllegalStateException("goModulePath is required for go")`. The generator is pure; it does no I/O.

## Tasks

### Task 1: Go naming in spec-engine

- [ ] **Step 1: Write the failing test**

```java
// spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java (add)
@Test void goMembersAndTypesAreExported() {
  var go = NameStrategy.forLanguage(GO);
  assertThat(go.member("pet_id")).isEqualTo("PetId");
  assertThat(go.type("list-pets")).isEqualTo("ListPets");
  assertThat(go.member("class")).isEqualTo("Class"); // lowercase keyword cannot clash
}
@Test void goFilesAreSnakeCase() {
  assertThat(NameStrategy.forLanguage(GO).file("Pet Store")).isEqualTo("pet_store");
}
@ParameterizedTest
@CsvSource({"GO, type, true", "GO, func, true", "GO, Type, false", "GO, string, false"})
void goReservedWords(Language language, String name, boolean reserved) {
  assertThat(NameStrategy.forLanguage(language).isReserved(name)).isEqualTo(reserved);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :spec-engine:test --tests 'dev.emitkit.spec.naming.NameStrategyTest'`

- [ ] **Step 3: Implement**: add `GO` to `Language`; add the Go word set to `ReservedWords.of`; in `NameStrategy.forLanguage`, add `case GO` to `member` and `type` (both `PascalCase`), `case GO -> SnakeCase.join(words(raw), "_")` to `file`. The `switch` expressions must stay exhaustive.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :spec-engine:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(spec): go naming strategy"`

### Task 2: Module, registration, go.mod, client and errors

- [ ] **Step 1: Write the failing test**

```java
// generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/GoSdkGeneratorTest.java
private static final String ROOT = ".emitkit/sdk/go/";
private static final String MODULE = "github.com/acme/pets-sdk";

@ParameterizedTest
@ValueSource(strings = {"petstore", "auth-schemes", "polymorphism", "enums", "pagination",
    "no-operation-ids", "reserved-words", "deep-nesting", "multi-tag", "bookshelf"})
void matchesGolden(String fixture) {
  GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
}
@Test void outputIsByteStable() { /* same model twice → equal lists */ }
@Test void idIsGO_SDK() { assertThat(generator.id()).isEqualTo(GeneratorId.GO_SDK); }
@Test void goModDeclaresTheConfiguredModulePathAndGo123() {
  assertThat(content("petstore", ROOT + "go.mod"))
      .isEqualTo("module github.com/acme/pets-sdk\n\ngo 1.23\n");
}
@Test void packageNameIsLastPathElementWithoutSeparators() {
  // "pets-sdk" → "petssdk" in every file
  assertThat(content("petstore", ROOT + "client.go")).startsWith("package petssdk\n");
}
@Test void clientIsTitleCasedAndSuffixedOnce() {
  assertThat(content("petstore", ROOT + "client.go")).contains("type PetstoreClient struct");
}
@Test void customStubIsMarked() {
  assertThat(files("petstore")).filteredOn(f -> f.path().endsWith("custom/doc.go"))
      .singleElement().extracting(GeneratedFile::kind).isEqualTo(FileKind.CUSTOM_STUB);
}
@Test void missingModulePathFailsWithAClearMessage() {
  assertThatThrownBy(() -> generator.generate(FixtureSpecs.load("petstore"), ctxWithModule(null)))
      .isInstanceOf(IllegalStateException.class).hasMessageContaining("goModulePath is required");
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`

- [ ] **Step 3: Implement**
  - `settings.gradle.kts`: `include` the module. `build.gradle.kts` copies the TypeScript module's (`id("emitkit.java-conventions")`, `api(project(":generators:core"))`, `testImplementation(testFixtures(project(":generators:core")))`).
  - `GoSdkGenerator`: `id()` returns `GO_SDK`; `generate` builds a `GoClientView` (package name, client name, module path, server URL, security schemes, tag list) and renders each template. The same `sdkRoot(outputDir)` helper pattern as `TypeScriptSdkGenerator` gives `{outputDir}sdk/go/`.
  - Templates: `go.mod.mustache` is one line plus the `go` directive; `client.go.mustache` and `errors.go.mustache` follow the Interfaces; `custom-doc.go.mustache` is `package custom` plus a doc comment saying the file is user-owned; `README.md.mustache` follows the GEN-30 README format.
  - `worker-app`: add the dependency, and add `new GoSdkGenerator()` to `GeneratorRegistry`'s default list.
  - Golden files: run with `-Dgolden.update=true` once, then read every golden file in the diff before committing.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:go-sdk:test :worker-app:compileJava`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): go sdk: module, client, errors"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-13`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_GO` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: `GoSdkGenerator`, `Language.GO`, the `Client`/`Option`/`do` signatures, `APIError` fields, and the package-name rule for GEN-14.
