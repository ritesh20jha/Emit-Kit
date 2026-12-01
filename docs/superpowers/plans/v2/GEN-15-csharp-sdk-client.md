# GEN-15 · C# SDK: project, client, exceptions

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `CSharpSdkGenerator` (`CSHARP_SDK`) emits the .NET 8 project, the client with `HttpClient` and `System.Text.Json`, `ApiException`, the options record, the request transport and the user-owned `Custom/` stub, byte-stable and matching goldens; it is registered in the worker like the v1 generators.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-15`

**Spec:** v2 §6.1 (C# row) · **Flag:** `SDK_CSHARP` (enforced by CFG-01; the generator has no flag check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create (module): `backend/generators/csharp-sdk/build.gradle.kts`, `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/{CSharpSdkGenerator,CSharpClientView,CSharpNames,package-info}.java`
- Create (templates): `backend/generators/csharp-sdk/src/main/resources/templates/csharp-sdk/{project.csproj,client.cs,client-options.cs,api-exception.cs,transport.cs,custom-client.cs,README.md}.mustache` (the last is the generated SDK's README)
- Create (template docs, not rendered, GEN-30 format): `backend/generators/csharp-sdk/src/main/resources/templates/csharp-sdk/README.md`
- Create (test): `backend/generators/csharp-sdk/src/test/java/dev/emitkit/gen/csharpsdk/{CSharpSdkGeneratorTest,CSharpTemplateReadmeTest}.java`; goldens under `src/test/resources/golden/{fixture}/`; `backend/worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorRegistryCSharpTest.java`
- Modify: `backend/settings.gradle.kts` (add `"generators:csharp-sdk"`), `backend/worker-app/build.gradle.kts` (add the dependency), `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (add `new CSharpSdkGenerator()`; GEN-13 and GEN-17 edit the same list, so whichever merges later keeps the others)
- Modify (additive only): `backend/spec-engine/src/main/java/dev/emitkit/spec/naming/Language.java` (add `CSHARP`), `ReservedWords.java` (C# keywords and the `case CSHARP` of `of`), `NameStrategy.java` (`CSHARP` in the `member` and `file` switches; `@` prefix in `escape`), `backend/spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java`. Adding an enum value breaks every exhaustive `switch (language)`, so all three switches are edited in this PR and the v1 cases stay byte-identical.

## Interfaces

- **Consumes:** `Generator` (GEN-30 default `templateName()` → `"csharp-sdk"`, `templateContractVersion()` → 1; no override), `GeneratorContext` (with `templateOverrides()`), `GeneratorId.CSHARP_SDK` and `PackageNames.nugetPackageId()` (CFG-01), `Templates.forGenerator("csharp-sdk", ctx.templateOverrides())` (GEN-30, built per `generate` call), `TemplateReadme` (GEN-30 testFixtures), `GeneratedFile`, `FileKind`, `GoldenFiles`, `FixtureSpecs`, `Operation.securityRequirements()`, `SecurityScheme`, `NameStrategy.forLanguage(Language.CSHARP)`.
- **Produces:**
- `CSharpSdkGenerator implements Generator` (`dev.emitkit.gen.csharpsdk`), id `CSHARP_SDK`, files under `{outputDir}sdk/csharp/` (its own `sdkRoot(outputDir)`, the same normalisation as `JavaSdkGenerator`'s):

  | Path | Kind | Content |
  |---|---|---|
  | `{PackageId}.csproj` | GENERATED | `Microsoft.NET.Sdk`, `net8.0`, `Nullable` and `ImplicitUsings` enabled, `PackageId`, `AssemblyName`, `RootNamespace`, `Version` = `ctx.version()`, no `PackageReference` (System.Text.Json ships with net8.0, so the offline restore needs nothing) |
  | `{Client}.cs` | GENERATED | `public sealed class {Client}` |
  | `ClientOptions.cs` | GENERATED | `public sealed record ClientOptions` |
  | `ApiException.cs` | GENERATED | `public class ApiException : Exception` |
  | `Internal/Transport.cs` | GENERATED | `internal static class Transport`: the JSON options and `Format` |
  | `Custom/CustomClient.cs` | CUSTOM_STUB | `namespace {Namespace}.Custom;` with an empty `internal static class CustomExtensions` |
  | `README.md` | GENERATED | install (`dotnet add package {PackageId}`) and a client example |

- **Namespace** `{Namespace}` = `CSharpNames.namespaceOf(packageId)`: each `.`-separated segment with every character outside `[A-Za-z0-9_]` replaced by `_`, a `_` prefix when it starts with a digit, and an `@` prefix when it is a C# keyword (`Acme.Pets-Sdk` → `Acme.Pets_Sdk`; CFG-01 allows `-` after the first segment). The `.csproj` file name and `PackageId` stay the raw package ID. Every generated `.cs` file uses `namespace {Namespace};` (or `{Namespace}.Models` / `.Resources` in GEN-16).
- **Client name** `{Client}`: `NameStrategy.forLanguage(Language.CSHARP).type(info.title)` with `Client` appended once.
- **`ClientOptions`:**
  ```csharp
  public sealed record ClientOptions {
      public Uri BaseUrl { get; init; } = new("https://api.bookshelf.example.com/v1");  // first absolute http(s) server URL without '{'; otherwise `required` and no initialiser
      public string? BearerToken { get; init; }               // every bearer, oauth2 and openIdConnect scheme
      public string? BasicUsername { get; init; }
      public string? BasicPassword { get; init; }
      public IReadOnlyDictionary<string, string> ApiKeys { get; init; } = new Dictionary<string, string>();  // keyed by scheme name
      public IReadOnlyDictionary<string, string> Headers { get; init; } = new Dictionary<string, string>();  // sent on every request
  }
  ```
- **Client constructor and transport:**
  ```csharp
  public sealed class PetstoreClient {
      public PetstoreClient(ClientOptions options, HttpClient? httpClient = null);   // a null HttpClient is created and owned by the client
      // GEN-16 adds one public property per tag here, e.g. public PetsApi Pets { get; }
      internal Task<TResponse?> SendAsync<TResponse>(HttpMethod method, string path,
          IEnumerable<KeyValuePair<string, string?>> query,
          IEnumerable<KeyValuePair<string, string>> headers,
          IReadOnlyList<IReadOnlyList<string>> security,       // Operation.securityRequirements(), as a literal
          object? body, CancellationToken cancellationToken);
      internal Task SendAsync(HttpMethod method, string path, /* same parameters */ CancellationToken cancellationToken);
  }
  internal static class Transport {
      internal static readonly JsonSerializerOptions Json;   // DefaultIgnoreCondition = WhenWritingNull
      internal static string Format(object value);           // invariant culture: bool "true"/"false", DateTimeOffset "O", DateOnly "yyyy-MM-dd", else Convert.ToString(value, CultureInfo.InvariantCulture)
  }
  ```
  - **URL:** `options.BaseUrl.AbsoluteUri.TrimEnd('/') + path` plus `?` and the query pairs (value not null) as `Uri.EscapeDataString(name)=Uri.EscapeDataString(value)` joined by `&`. Never `new Uri(baseUri, path)`: a path starting with `/` would drop the `/v1` of a base URL such as `https://api.bookshelf.example.com/v1`. `path` arrives already expanded and escaped by GEN-16.
  - **Request:** `body` is serialised with `Transport.Json` and sent as `application/json` when not null; `Accept: application/json`; `options.Headers`, then the call's `headers`.
  - **Security** (the same selection rule as the Go SDK): the first alternative in `security` whose schemes all have a credential is applied and nothing else; an empty alternative is satisfied at once and sends nothing; when none is satisfied no credential is sent. A scheme's credential: bearer, oauth2 and openIdConnect → `Authorization: Bearer {BearerToken}`; `http` basic → `Authorization: Basic ...` when both username and password are set; `apiKey` → `ApiKeys[schemeName]` in the header, query string (appended to the query pairs) or `Cookie` header that the scheme's `in` names.
  - **Response:** a non-success status throws `ApiException` with the body read in full; otherwise a non-empty body is deserialised into `TResponse` (`null` for an empty one).
- **`ApiException`:**
  ```csharp
  public class ApiException : Exception {
      public int StatusCode { get; }
      public string Body { get; }
      public ApiException(int statusCode, string body) : base($"HTTP {statusCode}") { StatusCode = statusCode; Body = body; }
  }
  ```
- **Errors:** a null or blank `nugetPackageId` throws `IllegalStateException("nugetPackageId is required for csharp")`. No I/O.
- **Naming** (additive; the TypeScript, Python and Java results do not change): `Language.CSHARP` type, member and file are PascalCase. The 77 C# keywords are reserved; `escape` prefixes a reserved name with `@`. PascalCase names never match a (lower-case) keyword, so the `@` only fires for the camelCase parameter names that GEN-16 builds (`class` → `@class`).
- **Type-name clashes** (`CSharpNames.safeTypeName(name, taken)`, used by GEN-16): a schema, tag-resource or enum name that equals one the generated code uses (`Task`, `CancellationToken`, `Uri`, `List`, `Dictionary`, `KeyValuePair`, `DateTimeOffset`, `DateOnly`, `HttpMethod`, `HttpClient`, `Exception`, `JsonNode`, `Object`, `String`, `ApiException`, `ClientOptions`, `Transport`, the client name, or an already taken name) gets `Model` appended, repeated until free. `taken` is filled in schema-map order, so the result is stable.

## Tasks

### Task 1: Naming and module registration

- [ ] **Step 1: Write the failing test**

```java
// spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java (add)
@Test void csharpMembersAndTypesArePascalCase() {
  var cs = NameStrategy.forLanguage(CSHARP);
  assertThat(cs.member("pet_id")).isEqualTo("PetId");
  assertThat(cs.type("list-pets")).isEqualTo("ListPets");
}
@Test void csharpEscapesKeywordsWithAt() {
  assertThat(NameStrategy.forLanguage(CSHARP).member("class")).isEqualTo("Class");   // Pascal, never a keyword
  assertThat(NameStrategy.forLanguage(CSHARP).type("2fa")).isEqualTo("_2fa");
}
@Test void existingLanguagesAreUnchangedByCsharp() {
  assertThat(NameStrategy.forLanguage(JAVA).member("pet_id")).isEqualTo("petId");
  assertThat(NameStrategy.forLanguage(PYTHON).file("PetStore")).isEqualTo("pet_store");
}
@ParameterizedTest
@CsvSource({"CSHARP, class, true", "CSHARP, string, true", "CSHARP, Class, false", "CSHARP, Task, false"})
void csharpKeywords(Language language, String name, boolean reserved) {
  assertThat(NameStrategy.forLanguage(language).isReserved(name)).isEqualTo(reserved);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :spec-engine:test --tests 'dev.emitkit.spec.naming.NameStrategyTest'`

- [ ] **Step 3: Implement**: add `CSHARP` to `Language`, the C# keyword set (abstract as base bool break byte case catch char checked class const continue decimal default delegate do double else enum event explicit extern false finally fixed float for foreach goto if implicit in int interface internal is lock long namespace new null object operator out override params private protected public readonly ref return sbyte sealed short sizeof stackalloc static string struct switch this throw true try typeof uint ulong unchecked unsafe ushort using virtual void volatile while) to `ReservedWords`, `case CSHARP -> PascalCase.join(parts)` in `member`, `case CSHARP -> type(raw)` in `file`, and the `@` prefix in `escape` for C# (the digit prefix `_` stays). Add `generators:csharp-sdk` to `settings.gradle.kts` and create the module (`build.gradle.kts` as in GEN-13).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :spec-engine:test :generators:csharp-sdk:compileJava`

- [ ] **Step 5: Commit**: `git commit -m "feat(spec): csharp naming strategy and csharp-sdk module"`

### Task 2: Project file, client, transport, exceptions

- [ ] **Step 1: Write the failing test**

```java
// generators/csharp-sdk/src/test/java/dev/emitkit/gen/csharpsdk/CSharpSdkGeneratorTest.java
private static final String ROOT = ".emitkit/sdk/csharp/";

@ParameterizedTest
@ValueSource(strings = {"petstore", "auth-schemes", "polymorphism", "enums", "pagination",
    "no-operation-ids", "reserved-words", "deep-nesting", "multi-tag", "bookshelf"})
void matchesGolden(String fixture) {
  GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
}
@Test void outputIsByteStable() { /* two runs equal */ }
@Test void idIsCSHARP_SDK() { assertThat(generator.id()).isEqualTo(GeneratorId.CSHARP_SDK); }
@Test void csprojTargetsNet8AndCarriesThePackageId() {
  assertThat(content("petstore", ROOT + "Acme.PetsSdk.csproj"))
      .contains("<TargetFramework>net8.0</TargetFramework>", "<PackageId>Acme.PetsSdk</PackageId>",
          "<Nullable>enable</Nullable>", "<Version>1.0.0</Version>")
      .doesNotContain("PackageReference");
}
@Test void namespaceIsThePackageId() {
  assertThat(content("petstore", ROOT + "PetstoreClient.cs")).contains("namespace Acme.PetsSdk;");
}
@Test void namespaceReplacesCharactersThatAreNotIdentifiers() {
  assertThat(CSharpNames.namespaceOf("Acme.Pets-Sdk")).isEqualTo("Acme.Pets_Sdk");
  assertThat(CSharpNames.namespaceOf("Acme.2fa")).isEqualTo("Acme._2fa");
  assertThat(CSharpNames.namespaceOf("Acme.event")).isEqualTo("Acme.@event");
}
@Test void baseUrlKeepsItsPathAndDefaultsToTheFirstServer() {
  assertThat(content("bookshelf", ROOT + "ClientOptions.cs")).contains("new(\"https://api.bookshelf.example.com/v1\")");
  assertThat(content("bookshelf", ROOT + "BookshelfApiClient.cs")).contains("TrimEnd('/') + path");
}
@Test void everySchemeHasACredentialPath_apiKeysAreKeyedBySchemeName() {
  assertThat(content("auth-schemes", ROOT + "ClientOptions.cs")).contains("BearerToken", "BasicUsername", "ApiKeys");
}
@Test void securityIsSelectedPerOperation() {
  assertThat(content("auth-schemes", ROOT + "AuthSchemesClient.cs")).contains("IReadOnlyList<IReadOnlyList<string>> security");
}
@Test void clientIsTitleCasedAndSuffixedOnce() {
  assertThat(content("petstore", ROOT + "PetstoreClient.cs")).contains("public sealed class PetstoreClient");
}
@Test void apiExceptionCarriesStatusAndBody() {
  assertThat(content("petstore", ROOT + "ApiException.cs"))
      .contains("public int StatusCode { get; }", "public string Body { get; }");
}
@Test void customStubIsMarked() { /* Custom/CustomClient.cs has kind CUSTOM_STUB, as JavaSdkGeneratorTest checks custom/package-info.java */ }
@Test void missingPackageIdFailsWithAClearMessage() { /* IllegalStateException, message "nugetPackageId is required for csharp" */ }
@Test void typeNameClashGetsModelSuffix() {
  assertThat(CSharpNames.safeTypeName("Task", Set.of())).isEqualTo("TaskModel");
  assertThat(CSharpNames.safeTypeName("Pet", Set.of("Pet"))).isEqualTo("PetModel");
}
// ctx(): new GeneratorContext(".emitkit/", "1.0.0", new PackageNames(null, "pets", null, null, null, null, "Acme.PetsSdk", null, null), List.of("csharp"), Optional.empty())
// CSharpTemplateReadmeTest: the same three checks as GoTemplateReadmeTest (GEN-13) for "csharp-sdk".
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 3: Implement** `CSharpSdkGenerator`, `CSharpClientView` (namespace, client name, default server URL literal, security literal) and `CSharpNames`. Templates follow the Interfaces; build C# literals such as the `security` argument in the view and keep `{{` out of template text (Mustache reads it as a tag). The client's `SendAsync` is the only place that calls `HttpClient`. Golden files: run with `-Dgolden.update=true`, then read every golden file in the diff. Compile the output for `petstore`, `auth-schemes` and `reserved-words` before committing: copy `sdk/csharp/` to a temp dir and run `dotnet build -nologo` with a local .NET 8 SDK (GEN-20 repeats it for every fixture in the toolchain image).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): csharp sdk: project, client, exceptions"`

### Task 3: Worker registration

- [ ] **Step 1: Write the failing test**

```java
// worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorRegistryCSharpTest.java (new)
@Test void csharpGeneratorIsRegistered() {
  assertThat(new GeneratorRegistry().require(GeneratorId.CSHARP_SDK)).isInstanceOf(CSharpSdkGenerator.class);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.GeneratorRegistryCSharpTest'`

- [ ] **Step 3: Implement**: add `implementation(project(":generators:csharp-sdk"))` to `worker-app/build.gradle.kts` and `new CSharpSdkGenerator()` to `GeneratorRegistry`'s default list.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.GeneratorRegistryCSharpTest' :worker-app:compileJava`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): register csharp sdk generator"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-15`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_CSHARP` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: the file list, `ClientOptions` fields, the `SendAsync` signatures (including `security`), `Transport.Json` and `Transport.Format`, `ApiException` members, `CSharpNames.namespaceOf` / `safeTypeName`, and the namespace rule for GEN-16. Note that `SyntaxCheckStep.languagesOf` for `sdk/csharp/` is GEN-19's, not this ticket's.
