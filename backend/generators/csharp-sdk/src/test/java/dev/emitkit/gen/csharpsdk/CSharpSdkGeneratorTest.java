package dev.emitkit.gen.csharpsdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.core.golden.GoldenFiles;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Info;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import dev.emitkit.spec.model.Server;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CSharpSdkGeneratorTest {

  private static final String ROOT = ".emitkit/sdk/csharp/";

  private final CSharpSdkGenerator generator = new CSharpSdkGenerator();

  @ParameterizedTest
  @ValueSource(
      strings = {
        "petstore",
        "auth-schemes",
        "polymorphism",
        "enums",
        "pagination",
        "no-operation-ids",
        "reserved-words",
        "deep-nesting",
        "multi-tag",
        "bookshelf"
      })
  void matchesGolden(String fixture) {
    GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
  }

  @Test
  void outputIsByteStable() {
    ApiModel model = FixtureSpecs.load("bookshelf");
    assertThat(generator.generate(model, ctx())).isEqualTo(generator.generate(model, ctx()));
  }

  @Test
  void idIsCSHARP_SDK() {
    assertThat(generator.id()).isEqualTo(GeneratorId.CSHARP_SDK);
  }

  @Test
  void csprojTargetsNet8AndCarriesThePackageId() {
    assertThat(content("petstore", ROOT + "Acme.PetsSdk.csproj"))
        .contains(
            "<TargetFramework>net8.0</TargetFramework>",
            "<PackageId>Acme.PetsSdk</PackageId>",
            "<Nullable>enable</Nullable>",
            "<Version>1.0.0</Version>")
        .doesNotContain("PackageReference");
  }

  @Test
  void namespaceIsThePackageId() {
    assertThat(content("petstore", ROOT + "PetstoreClient.cs")).contains("namespace Acme.PetsSdk;");
  }

  @Test
  void namespaceReplacesCharactersThatAreNotIdentifiers() {
    assertThat(CSharpNames.namespaceOf("Acme.Pets-Sdk")).isEqualTo("Acme.Pets_Sdk");
    assertThat(CSharpNames.namespaceOf("Acme.2fa")).isEqualTo("Acme._2fa");
    assertThat(CSharpNames.namespaceOf("Acme.event")).isEqualTo("Acme.@event");
  }

  @Test
  void baseUrlKeepsItsPathAndDefaultsToTheFirstServer() {
    assertThat(content("bookshelf", ROOT + "ClientOptions.cs"))
        .contains("new(\"https://api.bookshelf.example.com/v1\")");
    assertThat(content("bookshelf", ROOT + "BookshelfApiClient.cs"))
        .contains("TrimEnd('/') + path");
  }

  @Test
  void serverWithTemplateVariablesHasNoDefaultBaseUrl() {
    ApiModel base = FixtureSpecs.load("petstore");
    ApiModel templated =
        new ApiModel(
            base.info(),
            List.of(new Server("https://{host}/v1", null)),
            base.securitySchemes(),
            base.tags(),
            base.operations(),
            base.schemas());
    assertThat(content(generator.generate(templated, ctx()), ROOT + "ClientOptions.cs"))
        .contains("public required Uri BaseUrl { get; init; }")
        .doesNotContain("new(\"");
  }

  @Test
  void everySchemeHasACredentialPath_apiKeysAreKeyedBySchemeName() {
    assertThat(content("auth-schemes", ROOT + "ClientOptions.cs"))
        .contains("BearerToken", "BasicUsername", "ApiKeys");
    assertThat(content("auth-schemes", ROOT + "AuthSchemesClient.cs"))
        .contains(
            "case \"headerKey\":",
            "SetHeader(request, \"X-API-Key\", _options.ApiKeys[\"headerKey\"]);",
            "SetQuery(query, \"api_key\", _options.ApiKeys[\"queryKey\"]);",
            "case \"bearerAuth\":",
            "case \"oauth\":");
  }

  @Test
  void securityIsSelectedPerOperation() {
    assertThat(content("auth-schemes", ROOT + "AuthSchemesClient.cs"))
        .contains("IReadOnlyList<IReadOnlyList<string>> security");
  }

  @Test
  void clientIsTitleCasedAndSuffixedOnce() {
    assertThat(content("petstore", ROOT + "PetstoreClient.cs"))
        .contains("public sealed class PetstoreClient");
  }

  @Test
  void apiExceptionCarriesStatusAndBody() {
    assertThat(content("petstore", ROOT + "ApiException.cs"))
        .contains("public int StatusCode { get; }", "public string Body { get; }");
  }

  @Test
  void customStubIsMarked() {
    assertThat(generate("petstore", ctx()))
        .filteredOn(f -> f.path().equals(ROOT + "Custom/CustomClient.cs"))
        .singleElement()
        .extracting(GeneratedFile::kind)
        .isEqualTo(FileKind.CUSTOM_STUB);
  }

  @Test
  void missingPackageIdFailsWithAClearMessage() {
    assertThatThrownBy(
            () -> generator.generate(FixtureSpecs.load("petstore"), ctxWithPackage(null)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("nugetPackageId is required for csharp");
  }

  @Test
  void typeNameClashGetsModelSuffix() {
    assertThat(CSharpNames.safeTypeName("Task", Set.of())).isEqualTo("TaskModel");
    assertThat(CSharpNames.safeTypeName("Pet", Set.of("Pet"))).isEqualTo("PetModel");
    assertThat(CSharpNames.safeTypeName("Pet", Set.of("Pet", "PetModel")))
        .isEqualTo("PetModelModel");
  }

  @Test
  void unicodeLineSeparatorsInSpecTextNeverReachTheOutputRaw() {
    ApiModel base = FixtureSpecs.load("auth-schemes");
    ApiModel hostile =
        new ApiModel(
            new Info("Pets\u2028Sdk\u0085Api", "1.0.0", null, null),
            base.servers(),
            Map.of(
                "a\u0085b",
                new SecurityScheme("a\u0085b", Kind.API_KEY, "header", "X\u2028Key", null)),
            base.tags(),
            base.operations(),
            base.schemas());
    List<GeneratedFile> files = generator.generate(hostile, ctx());
    for (GeneratedFile file : files) {
      assertThat(file.content()).as(file.path()).doesNotContain("\u0085", "\u2028", "\u2029");
    }
    assertThat(content(files, ROOT + "PetsSdkApiClient.cs"))
        .contains(
            "// PetsSdkApiClient is a client for Pets Sdk Api.",
            "case \"a\\u0085b\":",
            "SetHeader(request, \"X\\u2028Key\", _options.ApiKeys[\"a\\u0085b\"]);");
  }

  @Test
  void clientOptionsRedactsCredentialsInToString() {
    assertThat(content("petstore", ROOT + "ClientOptions.cs"))
        .contains(
            "private bool PrintMembers(StringBuilder builder)",
            "Redact(BearerToken)",
            "Redact(BasicUsername)",
            "Redact(BasicPassword)")
        .doesNotContain("Append(BearerToken)", "Append(BasicPassword)");
  }

  @Test
  void titleThatNamesTheBclHttpClientQualifiesItsUse() {
    ApiModel base = FixtureSpecs.load("petstore");
    ApiModel titled =
        new ApiModel(
            new Info("HTTP", "1.0.0", null, null),
            base.servers(),
            base.securitySchemes(),
            base.tags(),
            base.operations(),
            base.schemas());
    List<GeneratedFile> files = generator.generate(titled, ctx());
    assertThat(content(files, ROOT + "HttpClient.cs"))
        .contains(
            "public sealed class HttpClient : IDisposable",
            "private readonly global::System.Net.Http.HttpClient _httpClient;",
            "global::System.Net.Http.HttpClient? httpClient = null",
            "new global::System.Net.Http.HttpClient()");
  }

  @Test
  void readmeUsageUsesTheDefaultBaseUrlWhenThereIsOne() {
    assertThat(content("bookshelf", ROOT + "README.md"))
        .contains("using var client = new BookshelfApiClient(new ClientOptions());")
        .doesNotContain("api.example.com");
    assertThat(content("auth-schemes", ROOT + "README.md"))
        .contains(
            "BaseUrl = new Uri(\"https://api.example.com/v1\"), // replace with your API's base URL");
  }

  @Test
  void securityLiteralListsEachAlternativeAsAStringArray() {
    assertThat(CSharpClientView.securityLiteral(List.of())).isEqualTo("Array.Empty<string[]>()");
    assertThat(CSharpClientView.securityLiteral(List.of(List.of(), List.of("a", "b\"c"))))
        .isEqualTo("new string[][] { Array.Empty<string>(), new[] { \"a\", \"b\\\"c\" } }");
  }

  @Test
  void csharpLiteralEscapesQuotesBackslashesAndControlCharacters() {
    assertThat(CSharpNames.literal("a\\b\"c\nd\u0001")).isEqualTo("\"a\\\\b\\\"c\\nd\\u0001\"");
  }

  private static GeneratorContext ctx() {
    return ctxWithPackage("Acme.PetsSdk");
  }

  private static GeneratorContext ctxWithPackage(String packageId) {
    return new GeneratorContext(
        ".emitkit/",
        "1.0.0",
        new PackageNames(null, "pets", null, null, null, null, packageId, null, null),
        List.of("csharp"),
        Optional.empty());
  }

  private List<GeneratedFile> generate(String fixture, GeneratorContext ctx) {
    return generator.generate(FixtureSpecs.load(fixture), ctx);
  }

  private String content(String fixture, String path) {
    return content(generate(fixture, ctx()), path);
  }

  private static String content(List<GeneratedFile> files, String path) {
    return files.stream().filter(f -> f.path().equals(path)).findFirst().orElseThrow().content();
  }
}
