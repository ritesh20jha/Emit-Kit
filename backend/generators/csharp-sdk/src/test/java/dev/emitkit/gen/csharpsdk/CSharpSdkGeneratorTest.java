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
import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.Info;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.SecurityScheme.Kind;
import dev.emitkit.spec.model.Server;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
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

  @Test
  void requiredPropertyIsRequiredAndOptionalIsNullable() {
    assertThat(content("petstore", ROOT + "Models/Pet.cs"))
        .contains("public sealed record Pet\n{")
        .contains("public required string Name { get; init; }")
        .contains("public string? Tag { get; init; }");
  }

  @Test
  void stringEnumIsAWireValueStructWithAConverter() {
    assertThat(content("enums", ROOT + "Models/Color.cs"))
        .contains(
            "public readonly record struct Color(string Value)",
            "public static readonly Color Red = new(\"red\");",
            "public sealed class Converter : JsonConverter<Color>");
  }

  @Test
  void wireValuesThatAreNotIdentifiersSurvive() {
    assertThat(content("bookshelf", ROOT + "Models/Genre.cs"))
        .contains("NonFiction = new(\"non-fiction\")");
  }

  @Test
  void integerEnumHasNoTypeAndIsALong() {
    assertThat(relativePaths("enums")).doesNotContain("Models/Priority.cs");
    assertThat(content("enums", ROOT + "Models/Item.cs")).contains("long? Priority");
  }

  @Test
  void dateTimeMapsToDateTimeOffsetAndDateToDateOnly() {
    assertThat(content("bookshelf", ROOT + "Models/Author.cs")).contains("DateOnly? Born");
    assertThat(allModels("bookshelf")).contains("DateTimeOffset");
  }

  @Test
  void schemaNamedLikeABclTypeIsRenamedAndAnAliasGetsNoFile() {
    assertThat(relativePaths("reserved-words"))
        .contains("Models/ObjectModel.cs")
        .doesNotContain("Models/String.cs", "Models/StringModel.cs");
    assertThat(content("reserved-words", ROOT + "Models/ObjectModel.cs"))
        .contains("public string? Value { get; init; }");
  }

  @Test
  void schemaNamedStringWhenItIsAnObjectIsRenamed() {
    assertThat(relativePaths(generate(Map.of("String", object(Map.of("a", string(false)))))))
        .contains("Models/StringModel.cs");
  }

  @Test
  void bclAndSdkTypeNamesAreRenamed() {
    assertThat(
            relativePaths(
                generate(
                    Map.of(
                        "File", object(Map.of("a", string(false))),
                        "List", object(Map.of("a", string(false))),
                        "JsonNode", object(Map.of("a", string(false))),
                        "Converter", stringEnum("a"),
                        "Value", stringEnum("a"),
                        "ToString", object(Map.of("a", string(false))),
                        "Clone", object(Map.of("a", string(false)))))))
        .contains(
            "Models/File.cs",
            "Models/ListModel.cs",
            "Models/JsonNodeModel.cs",
            "Models/ConverterModel.cs",
            "Models/ValueModel.cs",
            "Models/ToStringModel.cs",
            "Models/CloneModel.cs");
  }

  @Test
  void propertyNamedLikeItsRecordGetsASuffix() {
    assertThat(
            content(
                generate(Map.of("Pet", object(Map.of("pet", string(false))))),
                ROOT + "Models/Pet.cs"))
        .contains("public string? Pet_ { get; init; }");
  }

  @Test
  void collidingMembersBothSurvive() {
    Map<String, Schema> pet = new LinkedHashMap<>();
    pet.put("a-b", string(false));
    pet.put("a_b", string(false));
    List<GeneratedFile> files =
        generate(Map.of("Pet", object(pet), "Color", stringEnum("red", "Red")));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains(
            "[JsonPropertyName(\"a-b\")] public string? AB { get; init; }",
            "[JsonPropertyName(\"a_b\")] public string? AB_ { get; init; }");
    assertThat(content(files, ROOT + "Models/Color.cs"))
        .contains("Red = new(\"red\");", "Red_ = new(\"Red\");");
  }

  @Test
  void inlineEnumAndObjectGetFilesNamedAfterTheirOwner() {
    List<GeneratedFile> files =
        generate(
            Map.of(
                "PetKind",
                object(Map.of("x", string(false))),
                "Pet",
                object(
                    Map.of(
                        "kind", stringEnum("a", "b"),
                        "address", object(Map.of("street", string(false))),
                        "tags", new ArraySchema(stringEnum("c"), false, null)))));
    assertThat(relativePaths(files))
        .contains("Models/PetKindModel.cs", "Models/PetAddress.cs", "Models/PetTags.cs");
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains(
            "public PetKindModel? Kind { get; init; }",
            "public PetAddress? Address { get; init; }",
            "public List<PetTags>? Tags { get; init; }");
  }

  @Test
  void requiredAndNullablePropertyIsNeverIgnoredAndNotRequired() {
    assertThat(
            content(
                generate(Map.of("Pet", object(Map.of("name", string(true)), "name"))),
                ROOT + "Models/Pet.cs"))
        .contains(
            "[JsonIgnore(Condition = JsonIgnoreCondition.Never)] public string? Name { get; init; }")
        .doesNotContain("required string?");
  }

  @Test
  void nullableViaARefIsNullable() {
    Schema owner = new ObjectSchema(Map.of("nickname", string(false)), Set.of(), null, true, null);
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Owner",
                owner,
                "Pet",
                object(Map.of("owner", new RefSchema("Owner", false, null)), "owner")));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains(
            "[JsonIgnore(Condition = JsonIgnoreCondition.Never)] public Owner? Owner { get; init; }");
  }

  @Test
  void mapAliasIsInlinedAndGetsNoFile() {
    Schema labels = new ObjectSchema(Map.of(), Set.of(), string(false), false, null);
    List<GeneratedFile> files =
        generate(Map.of("Labels", labels, "Pet", object(Map.of("labels", ref("Labels")))));
    assertThat(relativePaths(files)).doesNotContain("Models/Labels.cs");
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("public Dictionary<string, string>? Labels { get; init; }");
  }

  @Test
  void selfReferentialAliasRendersTheInnerReferenceAsJsonNode() {
    Schema tree = new ArraySchema(ref("Tree"), false, null);
    List<GeneratedFile> files =
        generate(Map.of("Tree", tree, "Node", object(Map.of("children", ref("Tree")))));
    assertThat(relativePaths(files)).doesNotContain("Models/Tree.cs");
    assertThat(content(files, ROOT + "Models/Node.cs"))
        .contains("public List<JsonNode>? Children { get; init; }");
  }

  @Test
  void booleanAndNumericEnumRefsAreScalars() {
    Schema flag = new EnumSchema(PrimitiveType.BOOLEAN, List.of("true", "false"), false, null);
    Schema level = new EnumSchema(PrimitiveType.INTEGER, List.of("1", "2"), false, null);
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Flag", flag,
                "Level", level,
                "Pet", object(Map.of("on", ref("Flag"), "level", ref("Level")))));
    assertThat(relativePaths(files)).doesNotContain("Models/Flag.cs", "Models/Level.cs");
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("public bool? On { get; init; }", "public long? Level { get; init; }");
  }

  @Test
  void reservedMemberNamesGetASuffix() {
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Pet",
                object(
                    Map.of(
                        "class", string(false),
                        "equals", string(false),
                        "EqualityContract", string(false),
                        "clone", string(false))),
                "Mode",
                stringEnum("value", "Converter", "ToString")));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains(
            "public string? Class { get; init; }",
            "public string? Equals_ { get; init; }",
            "public string? EqualityContract_ { get; init; }",
            "public string? Clone_ { get; init; }");
    assertThat(content(files, ROOT + "Models/Mode.cs"))
        .contains(
            "Value_ = new(\"value\");",
            "Converter_ = new(\"Converter\");",
            "ToString_ = new(\"ToString\");");
  }

  @Test
  void aPropertylessObjectIsJsonNodeAndGetsNoFile() {
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Empty", object(Map.of()),
                "Pet", object(Map.of("empty", ref("Empty"), "meta", object(Map.of())))));
    assertThat(relativePaths(files)).doesNotContain("Models/Empty.cs");
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("public JsonNode? Empty { get; init; }", "public JsonNode? Meta { get; init; }");
  }

  @Test
  void nullableItemsKeepTheirNullability() {
    List<GeneratedFile> files =
        generate(Map.of("Pet", object(Map.of("tags", new ArraySchema(string(true), false, null)))));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("public List<string?>? Tags { get; init; }");
  }

  @Test
  void allOfBecomesOneRecordWithTheMergedProperties() {
    assertThat(content("polymorphism", ROOT + "Models/Kitten.cs"))
        .contains("public string? Name { get; init; }", "public long? AgeMonths { get; init; }");
    // A nullable allOf with one ref part is parsed as that ref, so it needs no file of its own.
    assertThat(content("polymorphism", ROOT + "Models/Cat.cs"))
        .contains("public Owner? Owner { get; init; }");
  }

  @Test
  void aPolymorphicUnionIsReferredToByItsName() {
    assertThat(content("bookshelf", ROOT + "Models/BookInput.cs"))
        .contains("public BookFormat? Format { get; init; }")
        .doesNotContain("using System.Text.Json.Nodes;");
  }

  @Test
  void anAllOfThatOnlyWrapsARefIsTheRef() {
    // The description-only part adds nothing, so the allOf is the ref itself: no copy, no JsonNode.
    Schema description = new ObjectSchema(Map.of(), Set.of(), null, false, "the owner");
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Color",
                stringEnum("red"),
                "Owner",
                object(Map.of("nickname", string(false))),
                "Pet",
                object(
                    Map.of(
                        "color", new AllOfSchema(List.of(ref("Color"), description), false, null),
                        "owner",
                            new AllOfSchema(List.of(ref("Owner"), description), false, null)))));
    assertThat(relativePaths(files)).doesNotContain("Models/PetOwner.cs");
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("public Color? Color { get; init; }", "public Owner? Owner { get; init; }");
  }

  @Test
  void anAllOfWithARefAndOnlyRequiredNamesStaysARecord() {
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Owner",
                object(Map.of("nickname", string(false))),
                "Pet",
                object(
                    Map.of(
                        "owner",
                        new AllOfSchema(
                            List.of(ref("Owner"), object(Map.of(), "nickname")), false, null)))));
    assertThat(content(files, ROOT + "Models/PetOwner.cs"))
        .contains("public required string Nickname { get; init; }");
  }

  @Test
  void aTopLevelAllOfWrappingANullableRefIsAnAliasThatIsNullable() {
    Schema description = new ObjectSchema(Map.of(), Set.of(), null, false, "wrapped");
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Owner", object(Map.of("nickname", string(false))),
                "Wrapped", new AllOfSchema(List.of(ref("Owner"), description), true, null),
                "Pet", object(Map.of("w", ref("Wrapped")), "w")));
    assertThat(relativePaths(files)).doesNotContain("Models/Wrapped.cs");
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains(
            "[JsonIgnore(Condition = JsonIgnoreCondition.Never)] public Owner? W { get; init; }");
  }

  @Test
  void aSchemaThatRefersToItselfThroughAWrappingAllOfTerminates() {
    Schema description = new ObjectSchema(Map.of(), Set.of(), null, false, "the parent");
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Category",
                object(
                    Map.of(
                        "name", string(false),
                        "parent",
                            new AllOfSchema(List.of(ref("Category"), description), false, null),
                        "children",
                            new ArraySchema(
                                new AllOfSchema(List.of(ref("Category"), description), false, null),
                                false,
                                null)))));
    assertThat(content(files, ROOT + "Models/Category.cs"))
        .contains(
            "public Category? Parent { get; init; }",
            "public List<Category>? Children { get; init; }");
  }

  @Test
  void aMergedRecordThatRefersToItselfTerminatesAndNamesItsOwnType() {
    Schema depth =
        object(Map.of("depth", new PrimitiveSchema(PrimitiveType.INTEGER, "int32", false, null)));
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Node",
                object(
                    Map.of("parent", new AllOfSchema(List.of(ref("Node"), depth), false, null)))));
    assertThat(content(files, ROOT + "Models/Node.cs"))
        .contains("public NodeParent? Parent { get; init; }");
    assertThat(content(files, ROOT + "Models/NodeParent.cs"))
        .contains("public NodeParent? Parent { get; init; }", "public int? Depth { get; init; }");
  }

  @Test
  void anAllOfThatRefersBackToItselfWithNothingElseTerminates() {
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Loop",
                new AllOfSchema(List.of(ref("Loop")), false, null),
                "Pet",
                object(Map.of("loop", ref("Loop")))));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("public JsonNode? Loop { get; init; }");
  }

  @Test
  void aSelfMergingAllOfTerminatesAndKeepsItsOwnMembers() {
    Schema self =
        new AllOfSchema(List.of(ref("Self"), object(Map.of("x", string(false)))), false, null);
    List<GeneratedFile> files = generate(Map.of("Self", self));
    assertThat(content(files, ROOT + "Models/Self.cs")).contains("public string? X { get; init; }");
  }

  @Test
  void enumValuesAndTypeNamesKeepOnlyIdentifierCharacters() {
    List<GeneratedFile> files =
        generate(
            Map.of(
                "Unit", stringEnum("m", "m²"),
                "m²", object(Map.of("a", string(false)))));
    assertThat(relativePaths(files)).contains("Models/M.cs");
    assertThat(content(files, ROOT + "Models/Unit.cs"))
        .contains(
            "public static readonly Unit M = new(\"m\");",
            "public static readonly Unit M_ = new(\"m²\");");
  }

  @Test
  void anAliasOfAnInlineTypeIsExpandedOnce() {
    Schema items =
        object(
            Map.of("id", new PrimitiveSchema(PrimitiveType.INTEGER, "int64", false, null)), "id");
    List<GeneratedFile> files =
        generate(
            Map.of(
                "PetList",
                new ArraySchema(items, false, null),
                "Pet",
                object(Map.of("a", ref("PetList"), "b", ref("PetList")))));
    assertThat(relativePaths(files))
        .filteredOn(path -> path.startsWith("Models/"))
        .containsExactlyInAnyOrder("Models/Pet.cs", "Models/PetListItem.cs");
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains(
            "public List<PetListItem>? A { get; init; }",
            "public List<PetListItem>? B { get; init; }");
  }

  @Test
  void aMapAliasOfAnInlineObjectIsNamedAfterTheAliasWithValue() {
    Schema labels =
        new ObjectSchema(Map.of(), Set.of(), object(Map.of("x", string(false))), false, null);
    List<GeneratedFile> files =
        generate(Map.of("Labels", labels, "Pet", object(Map.of("labels", ref("Labels")))));
    assertThat(relativePaths(files)).contains("Models/LabelsValue.cs");
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("public Dictionary<string, LabelsValue>? Labels { get; init; }");
  }

  @Test
  void clientNameIsBuiltWithTheTypeNameRules() {
    ApiModel model =
        new ApiModel(
            new Info("m²", "1.0.0", null, null),
            List.of(),
            Map.of(),
            List.of(),
            List.of(),
            Map.of());
    assertThat(relativePaths(generator.generate(model, ctx()))).contains("MClient.cs");
  }

  @Test
  void discriminatedUnionHasAnOrderIndependentConverter() {
    assertThat(content("polymorphism", ROOT + "Models/Pet.cs"))
        .contains(
            "[JsonConverter(typeof(PetConverter))]",
            "public abstract record Pet",
            "class PetConverter : JsonConverter<Pet>",
            "JsonDocument",
            "\"petType\"",
            "case \"cat\":",
            "unknown Pet type")
        .doesNotContain("JsonPolymorphic");
  }

  @Test
  void variantIsASealedRecordOfTheBase() {
    assertThat(content("polymorphism", ROOT + "Models/Cat.cs")).contains("sealed record Cat : Pet");
  }

  @Test
  void undiscriminatedUnionIsJsonNode() {
    assertThat(relativePaths("polymorphism")).doesNotContain("Models/Shape.cs");
  }

  @Test
  void aVariantWithoutTheDiscriminatorLeavesTheUnionJsonNode() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet", union("petType", Map.of(), ref("Cat"), ref("Dog")),
                "Cat", object(Map.of("lives", integer()), "lives"),
                "Dog", petVariant()));
    assertThat(relativePaths(files)).doesNotContain("Models/Pet.cs");
    assertThat(content(files, ROOT + "Models/Cat.cs")).doesNotContain(": Pet");
  }

  @Test
  void aVariantSharedByTwoUnionsBelongsToTheFirst() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet", union("petType", Map.of(), ref("Cat"), ref("Dog")),
                "Animal", union("petType", Map.of(), ref("Cat")),
                "Cat", petVariant(),
                "Dog", petVariant()));
    assertThat(relativePaths(files)).doesNotContain("Models/Animal.cs");
    assertThat(content(files, ROOT + "Models/Cat.cs"))
        .contains("sealed record Cat : Pet")
        .doesNotContain(": Animal");
  }

  @Test
  void aRepeatedOptionIsOneCase() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet", union("petType", Map.of(), ref("Cat"), ref("Cat"), ref("Dog")),
                "Cat", petVariant(),
                "Dog", petVariant()));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .containsOnlyOnce("case \"Cat\":")
        .containsOnlyOnce("case \"Dog\":");
  }

  @Test
  void everyMappingKeyOfAVariantIsACase() {
    var mapping = new LinkedHashMap<String, String>();
    mapping.put("kitty", "Cat");
    mapping.put("cat", "Cat");
    mapping.put("dog", "Dog");
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet", union("petType", mapping, ref("Cat"), ref("Dog")),
                "Cat", petVariant(),
                "Dog", petVariant()));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("case \"kitty\":", "case \"cat\":", "case \"dog\":")
        .doesNotContain("case \"Cat\":");
  }

  @Test
  void aOneValueEnumDiscriminatorIsTheCaseWithoutAMapping() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet", union("petType", Map.of(), ref("Cat"), ref("Dog")),
                "Cat", enumVariant("feline"),
                "Dog", enumVariant("canine")));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("case \"feline\":", "case \"canine\":")
        .doesNotContain("case \"Cat\":");
  }

  @Test
  void withoutAMappingOrAOneValueEnumTheCaseIsTheSchemaName() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet", union("petType", Map.of(), ref("Cat"), ref("Dog")),
                "Cat", object(Map.of("petType", stringEnum("a", "b")), "petType"),
                "Dog", petVariant()));
    assertThat(content(files, ROOT + "Models/Pet.cs")).contains("case \"Cat\":", "case \"Dog\":");
  }

  @Test
  void aCaseValueUsedByAnEarlierCaseIsSkipped() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet", union("petType", Map.of(), ref("Cat"), ref("Dog")),
                "Cat", enumVariant("cat"),
                "Dog", enumVariant("cat")));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .containsOnlyOnce("case \"cat\":")
        .doesNotContain("typeof(Dog)");
  }

  @Test
  void aSchemaNamedLikeTheConverterGetsASuffixedConverter() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet", union("petType", Map.of(), ref("Cat"), ref("Dog")),
                "PetConverter", petVariant(),
                "Cat", petVariant(),
                "Dog", petVariant()));
    assertThat(relativePaths(files)).contains("Models/PetConverter.cs");
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains(
            "[JsonConverter(typeof(PetConverterModel))]",
            "class PetConverterModel : JsonConverter<Pet>");
  }

  @Test
  void aUnionWithAnInlineOptionIsJsonNode() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet", union("petType", Map.of(), ref("Cat"), string(false)),
                "Cat", petVariant()));
    assertThat(relativePaths(files)).doesNotContain("Models/Pet.cs");
    assertThat(content(files, ROOT + "Models/Cat.cs")).doesNotContain(": Pet");
  }

  @Test
  void anInlineUnionIsJsonNodeAndGetsNoFile() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Owner",
                object(Map.of("pet", union("petType", Map.of(), ref("Cat"), ref("Dog")))),
                "Cat",
                petVariant(),
                "Dog",
                petVariant()));
    assertThat(relativePaths(files)).doesNotContain("Models/OwnerPet.cs");
    assertThat(content(files, ROOT + "Models/Owner.cs")).contains("public JsonNode? Pet");
  }

  @Test
  void aWrappedOptionIsStillAVariant() {
    Schema description = new ObjectSchema(Map.of(), Set.of(), null, false, "a cat");
    List<GeneratedFile> files =
        generate(
            ordered(
                "Pet",
                union(
                    "petType",
                    Map.of(),
                    new AllOfSchema(List.of(ref("Cat"), description), false, null),
                    ref("Dog")),
                "Cat",
                petVariant(),
                "Dog",
                petVariant()));
    assertThat(relativePaths(files)).contains("Models/Pet.cs");
    assertThat(content(files, ROOT + "Models/Cat.cs")).contains("sealed record Cat : Pet");
    assertThat(content(files, ROOT + "Models/Pet.cs")).contains("typeof(Cat)", "case \"Cat\":");
  }

  @Test
  void aDiscriminatorWrappedAroundAOneValueEnumIsItsValue() {
    Schema description = new ObjectSchema(Map.of(), Set.of(), null, false, "the kind");
    List<GeneratedFile> files =
        generate(
            ordered(
                "PetKind",
                stringEnum("feline"),
                "Pet",
                union("petType", Map.of(), ref("Cat"), ref("Dog")),
                "Cat",
                object(
                    Map.of(
                        "petType",
                        new AllOfSchema(List.of(ref("PetKind"), description), false, null)),
                    "petType"),
                "Dog",
                petVariant()));
    assertThat(content(files, ROOT + "Models/Pet.cs"))
        .contains("case \"feline\":")
        .doesNotContain("case \"Cat\":");
  }

  @Test
  void operationIsAnAsyncMethodWithCancellation() {
    assertThat(content("petstore", ROOT + "Resources/PetsApi.cs"))
        .contains(
            "public Task<Pet?> GetPetByIdAsync(long petId, CancellationToken cancellationToken = default)");
  }

  @Test
  void optionalParametersFollowRequiredOnes() {
    assertThat(content("petstore", ROOT + "Resources/PetsApi.cs"))
        .contains(
            "public Task<List<Pet>?> ListPetsAsync(int? limit = null, CancellationToken cancellationToken = default)",
            "public Task CreatePetAsync(Pet body, CancellationToken cancellationToken = default)");
  }

  @Test
  void pathParamIsFormattedAndEscaped() {
    assertThat(content("petstore", ROOT + "Resources/PetsApi.cs"))
        .contains("Uri.EscapeDataString(Transport.Format(petId))");
  }

  @Test
  void keywordParameterIsAtEscaped() {
    assertThat(content("reserved-words", ROOT + "Resources/UserApi.cs")).contains("string @in");
  }

  @Test
  void clientExposesOnePropertyPerFirstTag() {
    assertThat(content("multi-tag", ROOT + "MultiTagClient.cs"))
        .contains("public PetsApi Pets { get; }", "public StoreApi Store { get; }");
  }

  @Test
  void securityRequirementsAreSentWithEachCall() {
    assertThat(content("auth-schemes", ROOT + "Resources/DefaultApi.cs"))
        .contains("new string[][] { new[] {");
  }

  @Test
  void shapesOperationReturnsTheJsonNodeAlias() {
    assertThat(content("polymorphism", ROOT + "Resources/DefaultApi.cs"))
        .contains("Task<JsonNode?> ListShapesAsync(");
  }

  @Test
  void transportFormatsListsAndObjectsAsJson() {
    assertThat(content("petstore", ROOT + "Internal/Transport.cs"))
        .contains("IFormattable", "IList", "SerializeToElement(value, value.GetType(), Json)");
  }

  @Test
  void mergedTagGroupsShareOneResourceFile() {
    List<GeneratedFile> files =
        generate(
            Map.of(),
            operation("getA", "GET", "/a", "user", List.of(), null, null),
            operation("getB", "GET", "/b", "User", List.of(), null, null));
    assertThat(relativePaths(files))
        .filteredOn(p -> p.startsWith("Resources/"))
        .containsExactly("Resources/UserApi.cs");
    assertThat(content(files, ROOT + "Resources/UserApi.cs")).contains("GetAAsync(", "GetBAsync(");
    assertThat(content(files, ROOT + "PetsClient.cs")).contains("public UserApi User { get; }");
  }

  @Test
  void collidingOperationIdsGetDistinctMethodNames() {
    assertThat(
            content(
                generate(
                    Map.of(),
                    operation("get-pet", "GET", "/a", "pets", List.of(), null, null),
                    operation("getPet", "GET", "/b", "pets", List.of(), null, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains("public Task GetPetAsync(", "public Task GetPetAsync_(");
  }

  @Test
  void headerParametersThatOpenApiIgnoresAreNotSent() {
    List<Parameter> headers =
        List.of(
            param("Accept", ParamLocation.HEADER, false, string(false)),
            param("content-type", ParamLocation.HEADER, false, string(false)),
            param("Authorization", ParamLocation.HEADER, false, string(false)),
            param("X-Keep", ParamLocation.HEADER, true, string(false)));
    assertThat(
            content(
                generate(Map.of(), operation("getIt", "GET", "/a", "pets", headers, null, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains("\"X-Keep\"")
        .doesNotContain("\"Accept\"", "\"content-type\"", "\"Authorization\"");
  }

  @Test
  void duplicateParametersKeepTheFirst() {
    List<Parameter> query =
        List.of(
            param("limit", ParamLocation.QUERY, false, integer("int32")),
            param("limit", ParamLocation.QUERY, false, string(false)));
    assertThat(
            content(
                generate(Map.of(), operation("list", "GET", "/a", "pets", query, null, null)),
                ROOT + "Resources/PetsApi.cs"))
        .containsOnlyOnce("int? limit = null")
        .doesNotContain("string? limit");
  }

  @Test
  void reservedAndKeywordParameterNamesAreRenamed() {
    List<Parameter> params =
        List.of(
            param("body", ParamLocation.QUERY, false, string(false)),
            param("cancellationToken", ParamLocation.QUERY, false, string(false)),
            param("in", ParamLocation.PATH, true, string(false)));
    assertThat(
            content(
                generate(
                    Map.of(),
                    operation("getItem", "GET", "/items/{in}", "pets", params, null, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains("string? body_ = null", "string? cancellationToken_ = null", "string @in");
  }

  @Test
  void optionalHeaderIsSentOnlyWhenSet() {
    List<Parameter> headers =
        List.of(param("X-Retry", ParamLocation.HEADER, false, integer("int32")));
    assertThat(
            content(
                generate(Map.of(), operation("call", "GET", "/a", "pets", headers, null, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains(
            "if (xRetry is not null)", "headers.Add(new(\"X-Retry\", Transport.Format(xRetry)));");
  }

  @Test
  void cookiesShareOneCookieHeader() {
    List<Parameter> cookies =
        List.of(
            param("session", ParamLocation.COOKIE, true, string(false)),
            param("theme", ParamLocation.COOKIE, false, string(false)));
    assertThat(
            content(
                generate(Map.of(), operation("call", "GET", "/a", "pets", cookies, null, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains(
            "cookies.Add(\"session=\" + Uri.EscapeDataString(session));",
            "if (theme is not null)",
            "headers.Add(new(\"Cookie\", string.Join(\"; \", cookies)));")
        .containsOnlyOnce("\"Cookie\"");
  }

  @Test
  void optionalBodyComesFirstAmongTheOptionalParameters() {
    List<Parameter> query = List.of(param("limit", ParamLocation.QUERY, false, integer("int32")));
    RequestBody body = new RequestBody(false, "application/json", ref("Pet"));
    assertThat(
            content(
                generate(
                    Map.of("Pet", object(Map.of("name", string(false)), "name")),
                    operation("createPet", "POST", "/pets", "pets", query, body, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains(
            "public Task CreatePetAsync(Pet? body = null, int? limit = null, CancellationToken cancellationToken = default)");
  }

  @Test
  void aJsonContentTypeWithASuffixIsAJsonBodyAndIsSentAsTheContentType() {
    RequestBody body = new RequestBody(true, "application/merge+json", ref("Pet"));
    assertThat(
            content(
                generate(
                    Map.of("Pet", object(Map.of("name", string(false)), "name")),
                    operation("patchPet", "PATCH", "/pets", "pets", List.of(), body, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains(
            "public Task PatchPetAsync(Pet body, CancellationToken cancellationToken = default)",
            "headers.Add(new(\"Content-Type\", \"application/merge+json\"));");
  }

  @Test
  void aNonJsonBodyHasNoBodyParameter() {
    RequestBody body = new RequestBody(true, "text/plain", string(false));
    assertThat(
            content(
                generate(
                    Map.of(), operation("note", "POST", "/notes", "pets", List.of(), body, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains("public Task NoteAsync(CancellationToken cancellationToken = default)")
        .doesNotContain("body");
  }

  @Test
  void aValueTypeResponseIsSentAsANullableTypeArgument() {
    Response response = new Response("200", "ok", integer("int64"));
    assertThat(
            content(
                generate(
                    Map.of(),
                    operation("count", "GET", "/count", "pets", List.of(), null, response)),
                ROOT + "Resources/PetsApi.cs"))
        .contains("public Task<long?> CountAsync(", "_client.SendAsync<long?>(HttpMethod.Get");
  }

  @Test
  void tagsThatClashWithTheClientAreSuffixedWithApi() {
    List<GeneratedFile> files =
        generate(
            Map.of(),
            operation("a", "GET", "/a", "Uri", List.of(), null, null),
            operation("b", "GET", "/b", "Transport", List.of(), null, null),
            operation("c", "GET", "/c", "PetsClient", List.of(), null, null));
    assertThat(content(files, ROOT + "PetsClient.cs"))
        .contains(
            "public UriApi UriApi { get; }",
            "public TransportApi TransportApi { get; }",
            "public PetsClientApi PetsClientApi { get; }");
    assertThat(relativePaths(files)).contains("Resources/UriApi.cs", "Resources/TransportApi.cs");
  }

  @Test
  void modelNamedLikeAnImplicitUsingIsUsedFromItsOwnNamespace() {
    Response response = new Response("200", "ok", ref("File"));
    RequestBody body = new RequestBody(false, "application/json", ref("Action"));
    String resource =
        content(
            generate(
                Map.of(
                    "File", object(Map.of("a", string(false))),
                    "Action", object(Map.of("b", string(false)))),
                operation("getFile", "POST", "/file", "files", List.of(), body, response)),
            ROOT + "Resources/FilesApi.cs");
    assertThat(resource)
        .contains(
            "public Task<File?> GetFileAsync(Action? body = null, CancellationToken cancellationToken = default)",
            "using global::Acme.PetsSdk.Models;");
    assertThat(resource.indexOf("namespace Acme.PetsSdk.Resources;"))
        .isLessThan(resource.indexOf("using global::Acme.PetsSdk.Models;"));
  }

  @Test
  void pathLiteralIsEscapedForAnInterpolatedString() {
    List<Parameter> params = List.of(param("id", ParamLocation.PATH, true, string(false)));
    assertThat(
            content(
                generate(
                    Map.of(),
                    operation("get", "GET", "/a \"b\" x}y/{id}", "pets", params, null, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains("$\"/a \\\"b\\\" x}}y/{Uri.EscapeDataString(id)}\"");
  }

  @Test
  void undeclaredPathPlaceholderFailsWithAClearMessage() {
    assertThatThrownBy(() ->
            generate(
                Map.of(), operation("get", "GET", "/pets/{petId}", "pets", List.of(), null, null)))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("petId");
  }

  @Test
  void inlineRequestResponseAndParameterTypesBecomeModelFiles() {
    Schema requestBody = object(Map.of("name", string(false)), "name");
    Schema responseBody = object(Map.of("id", integer("int64")), "id");
    Schema kind = new EnumSchema(PrimitiveType.STRING, List.of("a", "b"), false, null);
    List<Parameter> query = List.of(param("kind", ParamLocation.QUERY, false, kind));
    RequestBody body = new RequestBody(true, "application/json", requestBody);
    Response response = new Response("200", "ok", responseBody);
    List<GeneratedFile> files =
        generate(Map.of(), operation("createPet", "POST", "/pets", "pets", query, body, response));
    assertThat(relativePaths(files))
        .contains(
            "Models/CreatePetRequest.cs", "Models/CreatePetResponse.cs", "Models/CreatePetKind.cs");
    assertThat(content(files, ROOT + "Resources/PetsApi.cs"))
        .contains(
            "public Task<CreatePetResponse?> CreatePetAsync(CreatePetRequest body, CreatePetKind? kind = null, CancellationToken cancellationToken = default)");
  }

  @Test
  void anApiWithNoOperationsHasNoResources() {
    List<GeneratedFile> files =
        generate(Map.of("Pet", object(Map.of("name", string(false)), "name")));
    assertThat(relativePaths(files)).noneMatch(p -> p.startsWith("Resources/"));
    assertThat(content(files, ROOT + "PetsClient.cs")).doesNotContain("Resources");
  }

  @Test
  void schemaNamesThatDifferOnlyInCaseGetDistinctTypes() {
    List<GeneratedFile> files =
        generate(
            ordered(
                "Metadata", object(Map.of("a", string(false))),
                "MetaData", object(Map.of("b", string(false)))));
    assertThat(relativePaths(files)).contains("Models/Metadata.cs", "Models/MetaDataModel.cs");
    assertThat(content(files, ROOT + "Models/MetaDataModel.cs"))
        .contains("public sealed record MetaDataModel");
  }

  @Test
  void tagNamesThatDifferOnlyInCaseShareOneResourceClass() {
    List<GeneratedFile> files =
        generate(
            Map.of(),
            operation("listHooks", "GET", "/a", "Webhooks", List.of(), null, null),
            operation("getHook", "GET", "/b", "WebHooks", List.of(), null, null));
    assertThat(relativePaths(files))
        .filteredOn(p -> p.startsWith("Resources/"))
        .containsExactly("Resources/WebhooksApi.cs");
    assertThat(content(files, ROOT + "Resources/WebhooksApi.cs"))
        .contains("ListHooksAsync(", "GetHookAsync(");
    assertThat(content(files, ROOT + "PetsClient.cs"))
        .contains("public WebhooksApi Webhooks { get; }")
        .doesNotContain("WebHooks");
  }

  @Test
  void anInlineTypeOfABaseIsNamedByTheBaseNotByAnOperationThatExtendsIt() {
    Schema page = object(Map.of("meta", object(Map.of("total", integer("int32")))));
    Schema response =
        new AllOfSchema(
            List.of(
                ref("Page"), object(Map.of("data", new ArraySchema(string(false), false, null)))),
            false,
            null);
    List<GeneratedFile> files =
        generate(
            Map.of("Page", page),
            operation(
                "listUsers",
                "GET",
                "/users",
                "users",
                List.of(),
                null,
                new Response("200", "ok", response)));
    assertThat(relativePaths(files))
        .contains("Models/PageMeta.cs")
        .doesNotContain("Models/ListUsersResponseMeta.cs");
    assertThat(content(files, ROOT + "Models/Page.cs"))
        .contains("public PageMeta? Meta { get; init; }");
  }

  @Test
  void aBaseIsNamedItsOwnInlineTypesEvenWhenAChildComesFirst() {
    Schema base = object(Map.of("meta", object(Map.of("total", integer("int32")))));
    Schema child =
        new AllOfSchema(List.of(ref("Base"), object(Map.of("extra", string(false)))), false, null);
    List<GeneratedFile> files = generate(ordered("Child", child, "Base", base));
    assertThat(relativePaths(files))
        .contains("Models/BaseMeta.cs")
        .doesNotContain("Models/ChildMeta.cs");
    assertThat(content(files, ROOT + "Models/Child.cs"))
        .contains("public BaseMeta? Meta { get; init; }");
  }

  @Test
  void requiredNullableQueryAndHeaderAreNullableAndNullablePathIsNot() {
    Schema nullableId = new PrimitiveSchema(PrimitiveType.INTEGER, "int64", true, null);
    Schema nullableText = new PrimitiveSchema(PrimitiveType.STRING, null, true, null);
    Schema nullableInt = new PrimitiveSchema(PrimitiveType.INTEGER, "int32", true, null);
    List<Parameter> params =
        List.of(
            param("id", ParamLocation.PATH, true, nullableId),
            param("q", ParamLocation.QUERY, true, nullableText),
            param("X-Id", ParamLocation.HEADER, true, nullableInt));
    assertThat(
            content(
                generate(
                    Map.of(),
                    operation("getItem", "GET", "/items/{id}", "pets", params, null, null)),
                ROOT + "Resources/PetsApi.cs"))
        .contains(
            "public Task GetItemAsync(long id, string? q, int? xId, CancellationToken cancellationToken = default)",
            "[new(\"q\", q)]",
            "if (xId is not null)");
  }

  /**
   * A hand-built operation whose tag and parameters the tests choose; the response has no schema
   * when null.
   */
  private static Operation operation(
      String id,
      String method,
      String path,
      String tag,
      List<Parameter> parameters,
      RequestBody body,
      Response response) {
    Map<String, Response> responses =
        response == null
            ? Map.of("204", new Response("204", null, null))
            : Map.of(response.status(), response);
    return new Operation(
        id, false, method, path, tag, null, null, parameters, body, responses, List.of(), false);
  }

  private static Parameter param(String name, ParamLocation in, boolean required, Schema schema) {
    return new Parameter(name, in, required, schema, null);
  }

  private static Schema integer(String format) {
    return new PrimitiveSchema(PrimitiveType.INTEGER, format, false, null);
  }

  private List<GeneratedFile> generate(Map<String, Schema> schemas, Operation... operations) {
    return generator.generate(
        new ApiModel(
            new Info("Pets", "1.0.0", null, null),
            List.of(),
            Map.of(),
            List.of(),
            List.of(operations),
            schemas),
        ctx());
  }

  /** The schemas in the order given, which a discriminated union reads as document order. */
  private static Map<String, Schema> ordered(Object... nameAndSchema) {
    var schemas = new LinkedHashMap<String, Schema>();
    for (int i = 0; i < nameAndSchema.length; i += 2) {
      schemas.put((String) nameAndSchema[i], (Schema) nameAndSchema[i + 1]);
    }
    return schemas;
  }

  private static Schema union(
      String discriminator, Map<String, String> mapping, Schema... options) {
    return new OneOfSchema(List.of(options), discriminator, false, null, mapping);
  }

  private static Schema integer() {
    return new PrimitiveSchema(PrimitiveType.INTEGER, null, false, null);
  }

  /** A variant whose discriminator is a string with no enum, so its case is its schema name. */
  private static Schema petVariant() {
    return object(Map.of("petType", string(false)), "petType");
  }

  /** A variant whose discriminator is a one-value enum. */
  private static Schema enumVariant(String value) {
    return object(Map.of("petType", stringEnum(value)), "petType");
  }

  private List<GeneratedFile> generate(Map<String, Schema> schemas) {
    return generator.generate(
        new ApiModel(
            new Info("Pets", "1.0.0", null, null),
            List.of(),
            Map.of(),
            List.of(),
            List.of(),
            schemas),
        ctx());
  }

  private static String allModels(List<GeneratedFile> files) {
    return files.stream()
        .filter(f -> f.path().startsWith(ROOT + "Models/"))
        .map(GeneratedFile::content)
        .collect(Collectors.joining("\n"));
  }

  private static List<String> relativePaths(List<GeneratedFile> files) {
    return files.stream()
        .map(GeneratedFile::path)
        .filter(path -> path.startsWith(ROOT))
        .map(path -> path.substring(ROOT.length()))
        .toList();
  }

  private List<String> relativePaths(String fixture) {
    return relativePaths(generate(fixture, ctx()));
  }

  private String allModels(String fixture) {
    return allModels(generate(fixture, ctx()));
  }

  private static Schema string(boolean nullable) {
    return new PrimitiveSchema(PrimitiveType.STRING, null, nullable, null);
  }

  private static Schema object(Map<String, Schema> properties, String... required) {
    return new ObjectSchema(properties, Set.of(required), null, false, null);
  }

  private static Schema stringEnum(String... values) {
    return new EnumSchema(PrimitiveType.STRING, List.of(values), false, null);
  }

  private static Schema ref(String name) {
    return new RefSchema(name, false, null);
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
