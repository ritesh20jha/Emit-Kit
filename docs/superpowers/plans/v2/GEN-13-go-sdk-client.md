# GEN-13 · Go SDK: module, client, errors

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `GoSdkGenerator` (`GO_SDK`) emits the Go module, the client with functional options, the `*APIError` type, the user-owned `custom/` stub and the SDK README, byte-stable and matching golden files. It is registered in the worker like the v1 generators, and the syntax-check step sends its files to the Go toolchain.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~700 changed lines (hard limit 1000; golden files are not counted) · **Branch:** `ticket/gen-13`

**Spec:** v2 §6.1 (Go row), §6.3 (template README) · **Flag:** `SDK_GO` (enforced by CFG-01 at config save; the generator itself has no flag check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create (module): `backend/generators/go-sdk/build.gradle.kts`, `backend/generators/go-sdk/src/main/java/dev/emitkit/gen/gosdk/{GoSdkGenerator,GoClientView,GoSecurity,package-info}.java`
- Create (templates): `backend/generators/go-sdk/src/main/resources/templates/go-sdk/{go.mod,client.go,errors.go,custom-doc.go,README.md}.mustache` (the last is the generated SDK's README)
- Create (template docs, not rendered, GEN-30 format): `backend/generators/go-sdk/src/main/resources/templates/go-sdk/README.md` (no `.mustache` suffix, so it is a different file from the one above)
- Create (test): `backend/generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/{GoSdkGeneratorTest,GoTemplateReadmeTest}.java`; goldens under `backend/generators/go-sdk/src/test/resources/golden/{fixture}/`
- Modify: `backend/settings.gradle.kts` (add `"generators:go-sdk"` to `include`, after `"generators:java-sdk"`)
- Modify: `backend/worker-app/build.gradle.kts` (add `implementation(project(":generators:go-sdk"))`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (add `new GoSdkGenerator()` to the no-argument constructor's list)
- Create (test): `backend/worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorRegistryGoTest.java`
- Modify: `backend/spec-engine/src/main/java/dev/emitkit/spec/naming/{Language,ReservedWords,NameStrategy}.java`, `backend/spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java`

## Interfaces

- **Consumes:** `Generator` (with GEN-30's default `templateName()` → `"go-sdk"` and `templateContractVersion()` → `1`; no override needed), `GeneratorContext`, `GeneratorId.GO_SDK` and `PackageNames.goModulePath()` (CFG-01), `Templates.forGenerator("go-sdk", ctx.templateOverrides())` (GEN-30; built per `generate` call, not held in a static field, because overrides come with the context), `TemplateReadme` (GEN-30 testFixtures), `GeneratedFile`, `FileKind`, `GoldenFiles`, `FixtureSpecs` (core test fixtures), `Operation.securityRequirements()` and `SecurityScheme` (spec-engine).
- **Produces:**
- `GoSdkGenerator implements Generator` (`dev.emitkit.gen.gosdk`), id `GO_SDK`, files under `{outputDir}sdk/go/` (its own `sdkRoot(outputDir)`, a copy of `JavaSdkGenerator`'s package-private helper with `sdk/go/`):

  | Path | Kind | Content |
  |---|---|---|
  | `go.mod` | GENERATED | `module {goModulePath}`, blank line, `go 1.23` (the toolchain image's Go, GEN-19), no `require` |
  | `client.go` | GENERATED | `Option`, `RequestEditor`, `{Client}`, `New{Client}`, the `With…` options, `request`, `do` |
  | `errors.go` | GENERATED | `APIError` |
  | `custom/doc.go` | CUSTOM_STUB | `package custom` with a doc comment saying the folder is user-owned |
  | `README.md` | GENERATED | install (`go get {goModulePath}`), a client example, the option list |

- **Package name:** derived from `goModulePath` in this order:
  a. Split the path on `/`. If the last element matches `v[0-9]+` and an earlier element exists, use the earlier element (`github.com/acme/pets-sdk/v2` → `pets-sdk`).
  b. Strip a trailing `.vN` from the chosen element (gopkg.in style: `gopkg.in/yaml.v3` → `yaml`).
  c. Lower-case it and remove every character outside `[a-z0-9]`.
  d. If the result is empty or starts with a digit, prefix `sdk` (`example.com/2fa` → `sdk2fa`).
  e. If it is a Go keyword (`NameStrategy.forLanguage(Language.GO).isReserved`), `main`, or a Go predeclared identifier, append `sdk` (`example.com/type` → `typesdk`, `example.com/main` → `mainsdk`, `example.com/string` → `stringsdk`).
  `github.com/acme/pets-sdk` → `petssdk`. Every generated `.go` file outside `custom/` uses it.
- **Client name** `{Client}`: `NameStrategy.forLanguage(Language.GO).type(info.title)`, with `Client` appended unless the name already ends with it. `Petstore` → `PetstoreClient`, `Multi Tag` → `MultiTagClient`.
- **`client.go`** (imports exactly the packages the rendered file uses; an unused import is a compile error under `go vet`):
  ```go
  type Option func(*{Client})
  type RequestEditor func(ctx context.Context, req *http.Request) error

  type {Client} struct {
      baseURL     string                                // no trailing slash
      httpClient  *http.Client
      header      http.Header                           // from WithHeader
      editors     []RequestEditor
      credentials map[string]func(req *http.Request)    // scheme name → applies it
      // GEN-14 adds one exported field per resource, set in New{Client}
  }

  func New{Client}(opts ...Option) *{Client}
  func WithBaseURL(baseURL string) Option        // strips one trailing '/'
  func WithHTTPClient(hc *http.Client) Option
  func WithHeader(key, value string) Option      // sent on every request
  func WithRequestEditor(fn RequestEditor) Option
  func With{Scheme}(...) Option                  // one per security scheme, see below

  // request is what GEN-14's resource methods build. path is already expanded and escaped.
  type request struct {
      method   string
      path     string
      query    url.Values
      header   http.Header
      cookies  []*http.Cookie
      security [][]string   // Operation.securityRequirements(), as a Go literal
      body     any          // nil: no body
  }
  func (c *{Client}) do(ctx context.Context, r request, out any) error
  ```
- **Default base URL:** the first server URL when it is absolute `http(s)` and has no `{` template variable (bookshelf; petstore has no servers); otherwise `""`. `do` with an empty base URL returns `errors.New("{package}: base URL is required; use WithBaseURL")` without sending anything.
- **Security options** (`GoSecurity` builds them), one per scheme in the document that the SDK can send, sorted by scheme name. A scheme it cannot send (an `http` scheme other than bearer or basic, or an `apiKey` with no name or an `in` other than header, query or cookie) gets no option, and no credential is sent for it. Each option is named `With` + `NameStrategy.type(schemeName)`. Names are compared case-insensitively with the fixed options (`WithBaseURL`, `WithHTTPClient`, `WithHeader`, `WithRequestEditor`) and with the options already chosen. On a clash the name gets `Auth`, then `Auth2`, `Auth3` and so on. Schemes are processed in sorted order, so the result is stable:
  - `http` `bearer`, `oauth2`, `openIdConnect` → `(token string)`, sets `Authorization: Bearer <token>` (the v1 Java rule).
  - `http` `basic` → `(username, password string)`, `req.SetBasicAuth`.
  - `apiKey` → `(value string)` in the scheme's `in`: header `Set`, query `Set` (the credential overrides a user-supplied parameter of the same name) on `req.URL.RawQuery` via `url.Values`, cookie `req.AddCookie`.
  - Each option stores its function in `credentials[schemeName]`. It does not touch requests directly.
- **`do` behaviour:** builds the URL as `baseURL + r.path` plus `r.query.Encode()` when non-empty; marshals `r.body` to JSON when non-nil and sets `Content-Type: application/json`; sets `Accept: application/json`. Headers apply in this order, and each step replaces the values of the keys it sets (per key, case-insensitive: `Del` then `Add` of the source values, so multi-value headers still work): the defaults, then `c.header`, then `r.header`. Credentials and editors come after. `r.cookies` are added with `AddCookie`. **Security:** takes the first alternative in `r.security` whose schemes all have a credential (an empty alternative is satisfied at once and sends nothing) and applies only those; when none is satisfied it sends no credential. Then runs every `editor` in order and stops on the first error. A non-2xx status returns `*APIError` with the body read in full (capped at 1 MiB). A 2xx response decodes into `out` when `out` is non-nil and the body is non-empty. The response body is always closed.
- **`errors.go`:**
  ```go
  type APIError struct {
      StatusCode int
      Status     string       // resp.Status, such as "404 Not Found"
      Body       []byte
      Header     http.Header
  }
  func (e *APIError) Error() string   // "{package}: " + Status
  ```
- **Naming** (`NameStrategy.forLanguage(Language.GO)`; additive, the TypeScript, Python and Java results do not change):
  - `type` and `member` are PascalCase, so every type and field is exported and `encoding/json` can see it. A result that does not start with an upper-case letter (a digit, or a letter without case) gets the prefix `X` instead of the shared `_`: `2fa` → `X2fa`. Go keywords are all lower-case, so a PascalCase name never needs the `_` suffix.
  - `file` is snake_case (`SnakeCase.join(words, "_")`) and nothing more: GEN-14 names its files `models.go` and `{file(tag)}_service.go`, so the `_test` and GOOS/GOARCH file-name suffix rules can never match a generated file.
  - `ReservedWords.of(GO)` is the 25 Go keywords (`break case chan const continue default defer else fallthrough for func go goto if import interface map package range return select struct switch type var`). GEN-14 uses it for lower-case parameter names.
- **Errors:** a null or blank `goModulePath` throws `IllegalStateException("goModulePath is required for go")`. CFG-01 rejects that config at save, so this only guards direct callers. The generator is pure; it does no I/O.
- **Worker:** only the registry. GEN-19 (merged) maps `sdk/go/` to `go` in `SyntaxCheckStep`, so the Go output is gofmt- and `go vet`-checked when `SDK_GO` is on.

## Tasks

### Task 1: Go naming in spec-engine

- [ ] **Step 1: Write the failing test**

```java
// spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java (add; static import Language.GO)
@Test void goMembersAndTypesAreExported() {
  var go = NameStrategy.forLanguage(GO);
  assertThat(go.member("pet_id")).isEqualTo("PetId");
  assertThat(go.type("list-pets")).isEqualTo("ListPets");
  assertThat(go.member("class")).isEqualTo("Class");
  assertThat(go.member("2fa")).isEqualTo("X2fa");
  assertThat(go.type("2fa")).isEqualTo("X2fa");
}
@Test void goFilesAreSnakeCase() {
  var go = NameStrategy.forLanguage(GO);
  assertThat(go.file("Pet Store")).isEqualTo("pet_store");
  assertThat(go.file("HTTPServer")).isEqualTo("http_server");
}
@Test void existingLanguagesAreUnchanged() {       // the v1 cases of NameStrategyTest stay as they are; this pins one per language
  assertThat(NameStrategy.forLanguage(JAVA).file("pet store")).isEqualTo("PetStore");
  assertThat(NameStrategy.forLanguage(TYPESCRIPT).member("2fa")).isEqualTo("_2fa");
}
@ParameterizedTest
@CsvSource({"type, true", "func, true", "Type, false", "string, false"})
void goReservedWords(String name, boolean reserved) {
  assertThat(NameStrategy.forLanguage(GO).isReserved(name)).isEqualTo(reserved);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :spec-engine:test --tests 'dev.emitkit.spec.naming.NameStrategyTest'`
  Expected: compile error, `Language.GO` does not exist.

- [ ] **Step 3: Implement**: add `GO` to `Language`; add `case GO ->` with the keyword set to `ReservedWords.of`; in `NameStrategy.forLanguage` add `case GO -> PascalCase.join(parts)` to `member`, `case GO -> SnakeCase.join(words(raw), "_")` to `file`, and make `escape` use the `X` prefix for `GO` (a private `exportSafe` helper next to `digitSafe`: the prefix is added when the first character is not an upper-case letter). Keep every `switch` exhaustive and the existing cases byte-identical; `NameStrategyTest`'s existing cases are the regression check. Update the `member` and `file` Javadoc to name Go.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :spec-engine:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(spec): go naming strategy"`

### Task 2: Module, registration, go.mod, client and errors

- [ ] **Step 1: Write the failing test**

```java
// generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/GoSdkGeneratorTest.java
private static final String ROOT = ".emitkit/sdk/go/";
private static final String MODULE = "github.com/acme/pets-sdk";
private final GoSdkGenerator generator = new GoSdkGenerator();

private static GeneratorContext ctx() { return ctxWithModule(MODULE); }
private static GeneratorContext ctxWithModule(String module) {
  return new GeneratorContext(".emitkit/", "1.0.0",
      new PackageNames(null, "pets", null, null, null, module, null, null, null), List.of("go"), Optional.empty());
}

@ParameterizedTest
@ValueSource(strings = {"petstore", "auth-schemes", "polymorphism", "enums", "pagination",
    "no-operation-ids", "reserved-words", "deep-nesting", "multi-tag", "bookshelf"})
void matchesGolden(String fixture) {
  GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
}
@Test void outputIsByteStable() {
  ApiModel model = FixtureSpecs.load("bookshelf");
  assertThat(generator.generate(model, ctx())).isEqualTo(generator.generate(model, ctx()));
}
@Test void idIsGO_SDK() { assertThat(generator.id()).isEqualTo(GeneratorId.GO_SDK); }
@Test void goModDeclaresTheConfiguredModulePathAndGo123() {
  assertThat(content("petstore", ROOT + "go.mod")).isEqualTo("module github.com/acme/pets-sdk\n\ngo 1.23\n");
}
@Test void packageNameIsLastPathElementWithoutSeparators() {
  assertThat(content("petstore", ROOT + "client.go")).startsWith("// Code generated by EmitKit. DO NOT EDIT.\n\npackage petssdk\n");
}
@Test void clientIsTitleCasedAndSuffixedOnce() {
  assertThat(content("petstore", ROOT + "client.go")).contains("type PetstoreClient struct", "func NewPetstoreClient(opts ...Option) *PetstoreClient");
  assertThat(content("multi-tag", ROOT + "client.go")).contains("type MultiTagClient struct");
}
@Test void baseUrlDefaultsToTheFirstAbsoluteServer() {
  assertThat(content("bookshelf", ROOT + "client.go")).contains("baseURL: \"https://api.bookshelf.example.com/v1\"");
}
@Test void everySchemeGetsOneOption_oauthUsesABearerToken() {
  String client = content("auth-schemes", ROOT + "client.go");
  assertThat(client).contains("func WithBearerAuth(token string) Option", "func WithBasicAuth(username, password string) Option",
      "func WithHeaderKey(value string) Option", "func WithQueryKey(value string) Option", "func WithOauth(token string) Option");
}
@Test void packageNameThatIsAGoKeywordGetsASuffix() {
  assertThat(content(ctxWithModule("example.com/type"), "petstore", ROOT + "client.go")).contains("\npackage typesdk\n");
}
@Test void customStubIsMarked() {
  assertThat(files("petstore")).filteredOn(f -> f.path().equals(ROOT + "custom/doc.go"))
      .singleElement().extracting(GeneratedFile::kind).isEqualTo(FileKind.CUSTOM_STUB);
}
@Test void missingModulePathFailsWithAClearMessage() {
  assertThatThrownBy(() -> generator.generate(FixtureSpecs.load("petstore"), ctxWithModule(null)))
      .isInstanceOf(IllegalStateException.class).hasMessage("goModulePath is required for go");
}
// content(fixture, path) / content(ctx, fixture, path) / files(fixture): generate and pick the file, as JavaSdkGeneratorTest does.

// generators/go-sdk/src/test/java/dev/emitkit/gen/gosdk/GoTemplateReadmeTest.java
@Test void readmeDocumentsEveryTemplateVariableAndTheContractVersion() {
  var readme = TemplateReadme.parse(resource("templates/go-sdk/README.md"));
  assertThat(readme.contractVersion()).isEqualTo(new GoSdkGenerator().templateContractVersion());
  for (String template : TemplateReadme.templateNames("go-sdk")) {      // every *.mustache under templates/go-sdk/
    assertThat(readme.documentedVariables())
        .containsAll(TemplateReadme.tagNames(resource("templates/go-sdk/" + template + ".mustache")));
  }
}

// worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorRegistryGoTest.java (new)
@Test void defaultRegistry_hasTheGoGenerator() { assertThat(new GeneratorRegistry().require(GeneratorId.GO_SDK)).isInstanceOf(GoSdkGenerator.class); }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:go-sdk:test`
  Expected: the project `:generators:go-sdk` does not exist yet.

- [ ] **Step 3: Implement**
  - `settings.gradle.kts`: `include` the module. `build.gradle.kts` copies `generators/java-sdk/build.gradle.kts` (`id("emitkit.java-conventions")`, `api(project(":generators:core"))`, `implementation(project(":spec-engine"))` if java-sdk declares it, `testImplementation(testFixtures(project(":generators:core")))`).
  - `GoSdkGenerator.generate`: check `goModulePath`, build a `GoClientView` (package, client name, module path, default base URL, security options, version) and render each template with `Templates.forGenerator(templateName(), ctx.templateOverrides())`. Every `.go` file starts with `// Code generated by EmitKit. DO NOT EDIT.` (the standard marker Go tools recognise), except `custom/doc.go`. Output order is fixed (the table order), so goldens are byte-stable.
  - Templates follow the Interfaces. Mustache reads `{{` as a tag, and Go composite literals such as `[][]string{{"a"}}` contain it: build those literals in the view (`securityLiteral`, `defaultBaseUrlLiteral`, emitted with `{{{ }}}`) and keep `{{` out of the template text. Write them already `gofmt`-clean (tabs for indentation, aligned struct fields as `gofmt` aligns them), so the sandbox's `gofmt -w` changes nothing and the committed output equals the golden.
  - `templates/go-sdk/README.md`: the GEN-30 layout, `Template contract version: 1`, one row per template, one row per context variable (including loop-local ones such as the scheme fields inside `securityOptions`).
  - `worker-app`: add the dependency and `new GoSdkGenerator()` in `GeneratorRegistry` (GEN-15 and GEN-17 add their generators to the same list; whichever merges later keeps the others).
  - Golden files: run once with `-Dgolden.update=true`, then read every golden file in the diff before committing.
  - Check the output compiles before committing, for `petstore`, `auth-schemes` and `reserved-words`: copy the generated `sdk/go/` to a temp dir and run `gofmt -l . && go vet ./...` with a local Go 1.23 (`GOFLAGS=-mod=readonly GOPROXY=off`, as the GEN-19 image sets them). `gofmt -l` must print nothing. GEN-20 later repeats this in the toolchain image for every fixture.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:go-sdk:test :worker-app:test --tests 'dev.emitkit.worker.steps.GeneratorRegistryGoTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): go sdk: module, client, errors"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-13`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite (`:spec-engine:test` and every v1 generator's golden tests unchanged).
- [ ] The feature is off by default behind `SDK_GO` (CFG-01 rejects `go` while it is off) and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** for GEN-14: `GoSdkGenerator`, `Language.GO` and its naming rules, `{Client}`/`Option`/`request`/`do` signatures, the security selection rule, `APIError` fields, and the package-name rule.
