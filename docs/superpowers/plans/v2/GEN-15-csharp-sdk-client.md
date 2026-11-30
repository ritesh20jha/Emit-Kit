# GEN-15 · C# SDK: project, client, exceptions

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `CSharpSdkGenerator` (`CSHARP_SDK`) emits the .NET 8 project, the client with `HttpClient` and `System.Text.Json`, `ApiException`, the options record, the request transport and the user-owned `Custom/` stub, byte-stable and matching goldens; it is registered in the worker like the v1 generators.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/gen-15`

**Spec:** v2 §6.1 (C# row) · **Flag:** `SDK_CSHARP` (enforced by CFG-01; the generator has no flag check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create (module): `backend/generators/csharp-sdk/build.gradle.kts`, `backend/generators/csharp-sdk/src/main/java/dev/emitkit/gen/csharpsdk/{CSharpSdkGenerator,CSharpClientView,package-info}.java`
- Create (templates): `backend/generators/csharp-sdk/src/main/resources/templates/csharp-sdk/{project.csproj,client.cs,client-options.cs,api-exception.cs,transport.cs,custom-client.cs,README.md}.mustache`
- Create (test): `backend/generators/csharp-sdk/src/test/java/dev/emitkit/gen/csharpsdk/CSharpSdkGeneratorTest.java`; goldens under `src/test/resources/golden/{fixture}/`
- Modify: `backend/settings.gradle.kts` (add `"generators:csharp-sdk"`), `backend/worker-app/build.gradle.kts` (add the dependency), `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (add `new CSharpSdkGenerator()`)
- Modify: `backend/spec-engine/src/main/java/dev/emitkit/spec/naming/Language.java` (add `CSHARP`), `ReservedWords.java` (C# keywords), `NameStrategy.java` (C# cases; escape with `@`), `backend/spec-engine/src/test/java/dev/emitkit/spec/naming/NameStrategyTest.java`

## Interfaces

- **Consumes:** `Generator`, `GeneratorContext`, `GeneratorId.CSHARP_SDK`, `PackageNames.nugetPackageId()` (CFG-01), `GeneratorContext.version()`, `TemplateResolver` (GEN-30, same shape as `Templates`), `GeneratedFile`, `FileKind`, `GoldenFiles`, `FixtureSpecs`, `NameStrategy.forLanguage(Language.CSHARP)`.
- **Produces:**
- `CSharpSdkGenerator implements Generator`, id `CSHARP_SDK`, files under `{outputDir}sdk/csharp/`:

  | Path | Kind | Content |
  |---|---|---|
  | `{PackageId}.csproj` | GENERATED | `Microsoft.NET.Sdk`, `net8.0`, `Nullable` and `ImplicitUsings` enabled, `PackageId`, `Version` = `ctx.version()` |
  | `{Api}Client.cs` | GENERATED | `public sealed class {Api}Client` |
  | `ClientOptions.cs` | GENERATED | `public sealed record ClientOptions` |
  | `ApiException.cs` | GENERATED | `public class ApiException : Exception` |
  | `Internal/Transport.cs` | GENERATED | `internal` JSON and request helpers, see below |
  | `Custom/CustomClient.cs` | CUSTOM_STUB | `namespace {PackageId}.Custom;` with an empty `internal static class CustomExtensions` |
  | `README.md` | GENERATED | GEN-30 README format |

- **Namespace:** `{PackageId}` verbatim (the NuGet package ID is also the root namespace).
- **Client name:** `NameStrategy.forLanguage(Language.CSHARP).type(info.title)` with `Client` appended once.
- **`ClientOptions`:**
  ```csharp
  public sealed record ClientOptions {
      public Uri BaseUrl { get; init; }                       // default: first server URL
      public string? BearerToken { get; init; }               // Authorization: Bearer
      public string? BasicUsername { get; init; }
      public string? BasicPassword { get; init; }
      public IReadOnlyDictionary<string, string> ApiKeys { get; init; }  // keyed by scheme name
      public IReadOnlyDictionary<string, string> Headers { get; init; }  // sent on every request
  }
  ```
  Basic credentials are sent when both username and password are set. An API key is sent in the header, query string or cookie that its scheme names.
- **Client constructor and transport:**
  ```csharp
  public sealed class PetstoreClient {
      public PetstoreClient(ClientOptions options, HttpClient? httpClient = null);
      // GEN-16 adds one public property per tag here, e.g. public PetsApi Pets { get; }
      internal Task<TResponse?> SendAsync<TResponse>(HttpMethod method, string path,
          IEnumerable<KeyValuePair<string, string?>> query,
          IEnumerable<KeyValuePair<string, string>> headers,
          object? body, CancellationToken cancellationToken);
      internal Task SendAsync(HttpMethod method, string path,
          IEnumerable<KeyValuePair<string, string?>> query,
          IEnumerable<KeyValuePair<string, string>> headers,
          object? body, CancellationToken cancellationToken);
  }
  ```
  Both overloads serialise `body` with `System.Text.Json` (camelCase is not applied; property names come from the models), send through the `HttpClient`, throw `ApiException` for any non-success status, and deserialise the body into `TResponse` when it is non-empty.
- **`ApiException`:**
  ```csharp
  public class ApiException : Exception {
      public int StatusCode { get; }
      public string Body { get; }
      public ApiException(int statusCode, string body) : base($"HTTP {statusCode}") { }
  }
  ```
- **Errors:** a null `nugetPackageId` throws `IllegalStateException("nugetPackageId is required for csharp")`. No I/O.
- **Naming:** `Language.CSHARP`: type, member and file are PascalCase. C# keywords are reserved; `escape` prefixes them with `@` (for example a camelCase parameter named `class` is emitted as `@class`).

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
@ParameterizedTest
@CsvSource({"CSHARP, class, true", "CSHARP, string, true", "CSHARP, Class, false", "CSHARP, Task, false"})
void csharpKeywords(Language language, String name, boolean reserved) {
  assertThat(NameStrategy.forLanguage(language).isReserved(name)).isEqualTo(reserved);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :spec-engine:test --tests 'dev.emitkit.spec.naming.NameStrategyTest'`

- [ ] **Step 3: Implement**: add `CSHARP` to `Language`, the C# keyword set (abstract as base bool break byte case catch char checked class const continue decimal default delegate do double else enum event explicit extern false finally fixed float for foreach goto if implicit in int interface internal is lock long namespace new null object operator out override params private protected public readonly ref return sbyte sealed short sizeof stackalloc static string struct switch this throw true try typeof uint ulong unchecked unsafe ushort using virtual void volatile while) to `ReservedWords`, `case CSHARP` in `member`, `type` and `file` (Pascal), and an `@` prefix in `escape` for C#. Add `generators:csharp-sdk` to `settings.gradle.kts` and create the module (`build.gradle.kts` as in GEN-13).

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
      .contains("<TargetFramework>net8.0</TargetFramework>")
      .contains("<PackageId>Acme.PetsSdk</PackageId>")
      .contains("<Nullable>enable</Nullable>");
}
@Test void namespaceIsThePackageId() {
  assertThat(content("petstore", ROOT + "PetstoreClient.cs")).contains("namespace Acme.PetsSdk;");
}
@Test void clientIsTitleCasedAndSuffixedOnce() {
  assertThat(content("petstore", ROOT + "PetstoreClient.cs")).contains("public sealed class PetstoreClient");
}
@Test void apiExceptionCarriesStatusAndBody() {
  assertThat(content("petstore", ROOT + "ApiException.cs"))
      .contains("public int StatusCode { get; }", "public string Body { get; }");
}
@Test void customStubIsMarked() { /* Custom/CustomClient.cs is CUSTOM_STUB */ }
@Test void missingPackageIdFailsWithAClearMessage() { /* IllegalStateException, "nugetPackageId is required" */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 3: Implement** `CSharpSdkGenerator` and `CSharpClientView` (namespace, client name, server URL, security schemes, tags). Templates follow the Interfaces. `Transport` is the only place that calls `HttpClient`; it builds the query string with `Uri.EscapeDataString` and sets headers and cookies from `ClientOptions`. Golden files: run with `-Dgolden.update=true`, then read every golden file in the diff.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:csharp-sdk:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): csharp sdk: project, client, exceptions"`

### Task 3: Worker registration

- [ ] **Step 1: Write the failing test**

```java
// worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorSelectionV2Test.java (add to GEN-13's list)
@Test void csharpGeneratorIsRegistered() {
  assertThat(new GeneratorRegistry().get(GeneratorId.CSHARP_SDK)).isInstanceOf(CSharpSdkGenerator.class);
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.GeneratorSelectionV2Test'`

- [ ] **Step 3: Implement**: add `implementation(project(":generators:csharp-sdk"))` to `worker-app/build.gradle.kts` and `new CSharpSdkGenerator()` to `GeneratorRegistry`'s default list.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests 'dev.emitkit.worker.steps.*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): register csharp sdk generator"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-15`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `SDK_CSHARP` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces**: the file list, `ClientOptions` fields, the `Transport` `SendAsync` signatures, `ApiException` members, and the namespace rule for GEN-16.
