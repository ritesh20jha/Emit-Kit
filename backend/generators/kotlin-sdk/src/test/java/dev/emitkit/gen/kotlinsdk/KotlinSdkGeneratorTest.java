package dev.emitkit.gen.kotlinsdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.Templates;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class KotlinSdkGeneratorTest {

  private static final String ROOT = ".emitkit/sdk/kotlin/";
  private static final String SRC = ROOT + "src/main/kotlin/com/acme/petskt/";

  private final KotlinSdkGenerator generator = new KotlinSdkGenerator();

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
  void idIsKOTLIN_SDK() {
    assertThat(generator.id()).isEqualTo(GeneratorId.KOTLIN_SDK);
  }

  @Test
  void buildFileCarriesGroupAndVersion() {
    assertThat(content("petstore", ROOT + "build.gradle.kts"))
        .contains(
            "group = \"com.acme\"",
            "version = \"1.0.0\"",
            "kotlin(\"jvm\") version \"2.1.0\"",
            "ktor-client-core:3.0.3");
  }

  @Test
  void editorconfigDisablesTheRulesKtlintCannotAutocorrect() {
    assertThat(content("petstore", ROOT + ".editorconfig"))
        .contains(
            "max_line_length = off",
            "ktlint_standard_filename = disabled",
            "ktlint_standard_property-naming = disabled",
            "ktlint_standard_enum-entry-name-case = disabled",
            "ktlint_standard_class-naming = disabled",
            "ktlint_standard_function-naming = disabled");
  }

  @Test
  void settingsNamesTheArtifact() {
    assertThat(content("petstore", ROOT + "settings.gradle.kts"))
        .contains("rootProject.name = \"pets-kt\"");
  }

  @Test
  void packageIsGroupPlusSanitisedArtifact() {
    assertThat(content("petstore", SRC + "PetstoreClient.kt"))
        .startsWith("package com.acme.petskt\n");
  }

  @Test
  void clientIsTitleCasedAndSuffixedOnce() {
    assertThat(content("petstore", SRC + "PetstoreClient.kt"))
        .contains("class PetstoreClient(", "    config: ClientConfig,", ") {");
  }

  @Test
  void configDslSetsBaseUrlAndAuth() {
    assertThat(content("auth-schemes", SRC + "ClientConfig.kt"))
        .contains("var bearerToken: String? = null", "val apiKeys: MutableMap<String, String>");
    assertThat(content("bookshelf", SRC + "ClientConfig.kt"))
        .contains("var baseUrl: String = \"https://api.bookshelf.example.com/v1\"");
  }

  @Test
  void sendTakesTheSecurityRequirementsAndRequiresABaseUrl() {
    assertThat(content("petstore", SRC + "Transport.kt"))
        .contains(
            "security: List<List<String>>",
            "baseUrl is required",
            "trimEnd('/')",
            "expectSuccess = false");
  }

  @Test
  void clientIsClosableAndClosesOnlyTheHttpClientItCreated() {
    assertThat(content("petstore", SRC + "PetstoreClient.kt"))
        .contains(": AutoCloseable {", "if (ownsHttp) http.close()");
  }

  @Test
  void schemeNamesAreEscapedAsKotlinLiteralsInTransport() {
    String name = "a\"b$c\\d";
    ApiModel base = FixtureSpecs.load("petstore");
    ApiModel model =
        new ApiModel(
            base.info(),
            base.servers(),
            Map.of(name, new SecurityScheme(name, Kind.API_KEY, "header", "X-Key", null)),
            base.tags(),
            base.operations(),
            base.schemas());

    String transport = content(generator.generate(model, ctx()), SRC + "Transport.kt");
    String literal = KotlinNames.literal(name);

    // The when branches carry the label; the condition and the apply expression repeat the literal
    // too.
    assertThat(transport)
        .contains(
            literal + " -> config.apiKeys.containsKey(" + literal + ")",
            literal
                + " -> request.headers.set(\"X-Key\", config.apiKeys.getValue("
                + literal
                + "))")
        .doesNotContain("\"" + name + "\"", name + " -> ");
  }

  @Test
  void requiredPropertyIsNonNullAndOptionalIsNullable() {
    assertThat(content("petstore", SRC + "model/Pet.kt"))
        .contains(
            "@Serializable", "data class Pet(", "val name: String,", "val tag: String? = null");
  }

  @Test
  void enumConstantsCarrySerialNames() {
    assertThat(content("bookshelf", SRC + "model/Genre.kt"))
        .contains(
            "@Serializable",
            "enum class Genre(",
            "private val wire: String,",
            "@SerialName(\"non-fiction\")",
            "NonFiction(\"non-fiction\")");
  }

  @Test
  void integerEnumIsAPrimitiveAlias() {
    assertThat(content("enums", SRC + "model/Priority.kt")).contains("typealias Priority = Long");
  }

  @Test
  void wireNameThatDiffersGetsSerialName() {
    ApiModel model = model(named("Thing", object(named("pet_id", string()), "pet_id")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Thing.kt"))
        .contains("@SerialName(\"pet_id\") val petId: String,");
  }

  @Test
  void wireNameThatMatchesHasNoSerialName() {
    assertThat(content("petstore", SRC + "model/Pet.kt")).doesNotContain("@SerialName");
  }

  @Test
  void schemaNamedLikeAKotlinTypeIsRenamed() {
    assertThat(relativePaths("reserved-words"))
        .contains("model/StringModel.kt", "model/ErrorModel.kt");
    assertThat(content("reserved-words", SRC + "model/StringModel.kt"))
        .contains("typealias StringModel = String");
  }

  @Test
  void keywordPropertyIsBackticked() {
    ApiModel model = model(named("Thing", object(named("class", string()), "class")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Thing.kt"))
        .contains("val `class`: String,")
        .doesNotContain("@SerialName");
  }

  @Test
  void dateTimeIsString() {
    assertThat(content("bookshelf", SRC + "model/Book.kt"))
        .contains("val createdAt: String,")
        .doesNotContain("kotlinx.datetime");
  }

  @Test
  void filesImportExplicitlyAndNeverWithAWildcard() {
    assertThat(allKotlin("bookshelf")).doesNotContainPattern("(?m)^import .*\\.\\*$");
  }

  @Test
  void apiExceptionCarriesStatusAndBody() {
    assertThat(content("petstore", SRC + "ApiException.kt"))
        .contains(
            "open class ApiException(",
            "    val statusCode: Int,",
            "    val body: String,",
            ") : RuntimeException(\"HTTP $statusCode\")");
  }

  @Test
  void noWildcardImportsAnywhere() {
    assertThat(generate("petstore", ctx()))
        .filteredOn(f -> f.path().endsWith(".kt"))
        .allSatisfy(f -> assertThat(f.content()).doesNotContainPattern("(?m)^import .*\\.\\*$"));
  }

  @Test
  void customStubIsMarked() {
    assertThat(generate("petstore", ctx()))
        .filteredOn(f -> f.path().equals(SRC + "custom/CustomExtensions.kt"))
        .singleElement()
        .satisfies(f -> {
          assertThat(f.kind()).isEqualTo(FileKind.CUSTOM_STUB);
          assertThat(f.content()).contains("internal object CustomExtensions");
        });
  }

  @Test
  void packageSegmentsAreSanitised() {
    assertThat(KotlinNames.packageOf("com.acme", "pets-kt")).isEqualTo("com.acme.petskt");
    assertThat(KotlinNames.packageOf("com.fun", "2pets")).isEqualTo("com.fun_._2pets");
    assertThat(KotlinNames.packageOf("com.acme", "---")).isEqualTo("com.acme.sdk");
  }

  @Test
  void missingGroupIdFailsWithAClearMessage() {
    assertThatThrownBy(
            () -> generator.generate(FixtureSpecs.load("petstore"), ctx(null, "pets-kt")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("kotlinGroupId is required for kotlin");
  }

  @Test
  void missingArtifactIdFailsWithAClearMessage() {
    assertThatThrownBy(
            () -> generator.generate(FixtureSpecs.load("petstore"), ctx("com.acme", " ")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("kotlinArtifactId is required for kotlin");
  }

  @Test
  void titleCommentMarkersNeverReachTheOutputRaw() {
    ApiModel base = FixtureSpecs.load("petstore");
    ApiModel hostile =
        new ApiModel(
            new Info("Pets */ /* Api", "1.0.0", null, null),
            base.servers(),
            base.securitySchemes(),
            base.tags(),
            base.operations(),
            base.schemas());
    // The templates carry block comments of their own, so compare with the clean output: the title
    // must add no comment markers.
    assertThat(commentMarkers(generator.generate(hostile, ctx())))
        .isEqualTo(commentMarkers(generator.generate(base, ctx())));
    assertThat(commentMarkers(generator.generate(base, ctx()))).isPositive();
  }

  private static int commentMarkers(List<GeneratedFile> files) {
    int count = 0;
    for (GeneratedFile file : files) {
      if (file.path().endsWith(".kt")) {
        count += countOf(file.content(), "/*") + countOf(file.content(), "*/");
      }
    }
    return count;
  }

  private static int countOf(String text, String token) {
    return (text.length() - text.replace(token, "").length()) / token.length();
  }

  @Test
  void typeCallsRecordImportsIntoTheCallersSetAndFileInlineTypesOnce() {
    ApiModel model = model(named("Pet", object(named("name", string()), "name")));
    var renderer =
        new KotlinTypeRenderer(
            model, "com.acme.petskt", "PetstoreClient", Templates.forGenerator("kotlin-sdk"));
    var petFile = new TreeSet<String>();
    var responseFile = new TreeSet<String>();

    assertThat(renderer.type(object(named("id", integer()), "id"), "GetPetResponse", responseFile))
        .isEqualTo("GetPetResponse");
    assertThat(renderer.type(ref("Pet"), "Unused", petFile)).isEqualTo("Pet");
    assertThat(renderer.type(new RefSchema("Pet", true, null), "Unused", petFile))
        .isEqualTo("Pet?");
    assertThat(petFile).containsExactly("com.acme.petskt.model.Pet");
    assertThat(responseFile).containsExactly("com.acme.petskt.model.GetPetResponse");
    assertThat(renderer.files())
        .extracting(KotlinTypeRenderer.ModelFile::name)
        .containsExactly("Pet", "GetPetResponse");
    assertThat(renderer.files()).hasSize(2);
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveAllOfPropertyReusesItsOwnName() {
    ApiModel model =
        model(
            named(
                "Node",
                object(named("child", allOf(ref("Node"), object(named("extra", string())))))));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/NodeChild.kt"))
        .contains(
            "data class NodeChild(", "val child: NodeChild? = null,", "val extra: String? = null,");
    assertThat(relativePaths(model)).doesNotContain("model/NodeChildChild.kt");
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveAllOfArrayItemsReuseTheirOwnName() {
    Schema items = allOf(ref("Node"), object(named("label", string())));
    ApiModel model =
        model(
            named(
                "Node",
                object(
                    named(
                        "child", allOf(ref("Node"), object(named("extra", string()))),
                        "children", array(items)))));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/NodeChildren.kt"))
        .contains("data class NodeChildren(", "val children: List<NodeChildren>? = null,");
    assertThat(relativePaths(model))
        .filteredOn(path -> path.startsWith("model/Node"))
        .containsExactlyInAnyOrder("model/Node.kt", "model/NodeChild.kt", "model/NodeChildren.kt");
    assertThat(relativePaths(model)).doesNotContain("model/NodeChildrenChildren.kt");
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void wideRecursionNamesEachRecursiveTypeOnce() {
    Map<String, Schema> properties = new LinkedHashMap<>();
    for (int i = 1; i <= 9; i++) {
      properties.put("c" + i, allOf(ref("Node"), object(named("extra" + i, string()))));
    }
    ApiModel model = model(named("Node", object(properties)));

    var files = generator.generate(model, ctx());
    assertThat(relativePaths(model)).filteredOn(path -> path.startsWith("model/")).hasSize(10);
    assertThat(content(files, SRC + "model/NodeC9.kt"))
        .contains(
            "val c1: NodeC1? = null,", "val c9: NodeC9? = null,", "val extra9: String? = null,");
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursionThroughARefToAWrapperIsFoundAndNamedOnce() {
    ApiModel model =
        model(
            named(
                "Node",
                object(
                    named("child", allOf(ref("OptionalNode"), object(named("extra", string()))))),
                "OptionalNode",
                new AllOfSchema(List.of(ref("Node")), true, null)));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/NodeChild.kt"))
        .contains("data class NodeChild(", "val child: NodeChild? = null,");
    assertThat(relativePaths(model))
        .filteredOn(path -> path.startsWith("model/"))
        .containsExactlyInAnyOrder("model/Node.kt", "model/OptionalNode.kt", "model/NodeChild.kt");
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursionThroughARefToAnAliasIsFoundAndNamedOnce() {
    ApiModel model =
        model(
            named(
                "Node",
                object(named("child", allOf(ref("Alias"), object(named("extra", string()))))),
                "Alias",
                ref("Node")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/NodeChild.kt"))
        .contains("data class NodeChild(", "val child: NodeChild? = null,");
    assertThat(relativePaths(model))
        .filteredOn(path -> path.startsWith("model/"))
        .containsExactlyInAnyOrder("model/Node.kt", "model/Alias.kt", "model/NodeChild.kt");
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void nonRecursiveCompositionPastTheInlineTypeLimitFailsWithAMessage() {
    Map<String, Schema> schemas = new LinkedHashMap<>();
    for (int i = 0; i < 15; i++) {
      schemas.put(
          "L" + i,
          object(
              named(
                  "a", allOf(ref("L" + (i + 1)), object(named("x", string()))),
                  "b", allOf(ref("L" + (i + 1)), object(named("y", string()))))));
    }
    schemas.put("L15", object(named("x", string())));
    ApiModel model = model(schemas);

    assertThatThrownBy(() -> generator.generate(model, ctx()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("10000 inline types");
  }

  @Test
  void wrappedStringEnumIsAnEnumClassNamedAfterTheAlias() {
    ApiModel model = model(named("Shade", allOf(enumOf(PrimitiveType.STRING, "a", "b"))));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Shade.kt"))
        .contains("enum class Shade(");
    assertThat(relativePaths(model)).doesNotContain("model/ShadeModel.kt");
  }

  @Test
  void wrappedUndiscriminatedUnionStaysAJsonElementAliasWithoutAnExtraFile() {
    ApiModel model =
        model(
            named(
                "Pick",
                allOf(new OneOfSchema(List.of(ref("Owner"), string()), null, false, null)),
                "Owner",
                object(named("nickname", string()))));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Pick.kt"))
        .contains("typealias Pick = JsonElement");
    assertThat(relativePaths(model)).doesNotContain("model/PickModel.kt");
  }

  @Test
  void discriminatedUnionIsASealedInterfaceWithClassDiscriminator() {
    assertThat(content("polymorphism", SRC + "model/Pet.kt"))
        .contains(
            "@file:OptIn(ExperimentalSerializationApi::class)",
            "import kotlinx.serialization.json.JsonClassDiscriminator",
            "@JsonClassDiscriminator(\"petType\")",
            "sealed interface Pet")
        .doesNotContain("typealias Pet");
  }

  @Test
  void variantIsSerialNamedImplementsTheInterfaceAndOmitsTheDiscriminator() {
    assertThat(content("polymorphism", SRC + "model/Cat.kt"))
        .contains("@SerialName(\"cat\")", "data class Cat(", ") : Pet")
        .doesNotContain("petType");
  }

  @Test
  void undiscriminatedUnionIsAJsonElementAlias() {
    assertThat(content("polymorphism", SRC + "model/Shape.kt"))
        .contains("typealias Shape = JsonElement");
    assertThat(content("polymorphism", SRC + "model/Circle.kt")).doesNotContain(": Shape");
  }

  @Test
  void valueIsTheOneValueOfTheDiscriminatorWhenThereIsNoMapping() {
    ApiModel model =
        model(
            named(
                "Animal",
                union("kind", Map.of(), ref("Dog")),
                "Dog",
                object(
                    named("kind", enumOf(PrimitiveType.STRING, "dog"), "good", bool()), "kind")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Animal.kt")).contains("sealed interface Animal");
    assertThat(content(files, SRC + "model/Dog.kt"))
        .contains("@SerialName(\"dog\")", "data class Dog(", ") : Animal")
        .doesNotContain("kind");
  }

  @Test
  void valueFallsBackToTheSchemaNameAsWrittenInTheSpec() {
    ApiModel model =
        model(
            named(
                "Bird",
                union("kind", Map.of(), ref("cat_model")),
                "cat_model",
                object(named("kind", string(), "talks", bool()), "kind")));

    var files = generator.generate(model, ctx());
    assertThat(relativePaths(model)).contains("model/CatModel.kt");
    assertThat(content(files, SRC + "model/CatModel.kt"))
        .contains("@SerialName(\"cat_model\")", ") : Bird")
        .doesNotContain("kind");
  }

  @Test
  void twoMappingKeysForOneOptionMakeTheUnionJsonElement() {
    ApiModel model =
        model(
            named(
                "Zoo",
                union("kind", mapping("cat", "Cat", "feline", "Cat"), ref("Cat")),
                "Cat",
                object(named("kind", string()), "kind")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Zoo.kt")).contains("typealias Zoo = JsonElement");
    assertThat(content(files, SRC + "model/Cat.kt")).doesNotContain(": Zoo", "@SerialName");
  }

  @Test
  void twoOptionsWithOneValueMakeTheUnionJsonElement() {
    ApiModel model =
        model(
            named(
                "Pick",
                union("kind", Map.of(), ref("Dog"), ref("Cat")),
                "Dog",
                object(named("kind", enumOf(PrimitiveType.STRING, "x")), "kind"),
                "Cat",
                object(named("kind", enumOf(PrimitiveType.STRING, "x")), "kind")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Pick.kt"))
        .contains("typealias Pick = JsonElement");
  }

  @Test
  void optionSharedByCompatibleUnionsImplementsBoth() {
    ApiModel model =
        model(
            named(
                "Pet",
                union("kind", mapping("cat", "Cat"), ref("Cat")),
                "Friend",
                union("kind", mapping("cat", "Cat"), ref("Cat")),
                "Cat",
                object(named("kind", string(), "lives", integer()), "kind", "lives")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Cat.kt"))
        .contains("@SerialName(\"cat\")", ") : Pet,\n    Friend")
        .doesNotContain("kind");
    assertThat(content(files, SRC + "model/Friend.kt")).contains("sealed interface Friend");
  }

  @Test
  void laterUnionWithADifferentDiscriminatorIsJsonElement() {
    ApiModel model =
        model(
            named(
                "Pet",
                union("kind", mapping("cat", "Cat"), ref("Cat")),
                "Friend",
                union("type", mapping("cat", "Cat"), ref("Cat")),
                "Cat",
                object(named("kind", string(), "type", string()), "kind", "type")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Friend.kt")).contains("typealias Friend = JsonElement");
    assertThat(content(files, SRC + "model/Cat.kt"))
        .contains(") : Pet", "val type: String,")
        .doesNotContain("Friend");
  }

  @Test
  void laterUnionWithADifferentValueIsJsonElement() {
    ApiModel model =
        model(
            named(
                "Pet",
                union("kind", mapping("cat", "Cat"), ref("Cat")),
                "Friend",
                union("kind", mapping("feline", "Cat"), ref("Cat")),
                "Cat",
                object(named("kind", string(), "lives", integer()), "kind", "lives")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Friend.kt")).contains("typealias Friend = JsonElement");
    assertThat(content(files, SRC + "model/Cat.kt"))
        .contains("@SerialName(\"cat\")", ") : Pet")
        .doesNotContain("Friend");
  }

  @Test
  void plainOptionOfTwoUnionsLaysOutEachInterfaceOnItsOwnLine() {
    ApiModel model =
        model(
            named(
                "Bird",
                union("kind", Map.of(), ref("Only")),
                "Wrapped",
                allOf(union("kind", Map.of(), ref("Only"))),
                "Only",
                object(named("kind", string()), "kind")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Only.kt"))
        .contains("@SerialName(\"Only\")\nclass Only :\n    Bird,\n    Wrapped\n");
  }

  @Test
  void optionWithoutMappingIsNamedByTheRefItUses() {
    ApiModel model =
        model(
            named(
                "Pet",
                union("kind", Map.of(), ref("CatAlias")),
                "CatAlias",
                ref("Cat"),
                "Cat",
                object(named("kind", string(), "lives", integer()), "kind", "lives")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Cat.kt"))
        .contains("@SerialName(\"CatAlias\")", ") : Pet");
  }

  @Test
  void inlineOptionMakesTheUnionJsonElement() {
    ApiModel model =
        model(
            named(
                "Mixed",
                union("kind", Map.of(), object(named("kind", string()), "kind"), ref("Cat")),
                "Cat",
                object(named("kind", string(), "lives", integer()), "kind", "lives")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Mixed.kt")).contains("typealias Mixed = JsonElement");
    assertThat(content(files, SRC + "model/Cat.kt")).doesNotContain(": Mixed");
  }

  @Test
  void repeatedOptionCountsOnce() {
    ApiModel model =
        model(
            named(
                "Pet",
                union("kind", mapping("cat", "Cat"), ref("Cat"), ref("Cat")),
                "Cat",
                object(named("kind", string(), "lives", integer()), "kind", "lives")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Pet.kt")).contains("sealed interface Pet");
    assertThat(content(files, SRC + "model/Cat.kt")).containsOnlyOnce(") : Pet");
  }

  @Test
  void optionLeftWithNoPropertiesIsAPlainClass() {
    ApiModel model =
        model(
            named(
                "Pet",
                union("kind", Map.of(), ref("Only")),
                "Only",
                object(named("kind", string()), "kind")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Only.kt"))
        .contains("@SerialName(\"Only\")\nclass Only : Pet")
        .doesNotContain("data class");
  }

  @Test
  void allOfThatMergesAnOptionKeepsTheDiscriminator() {
    ApiModel model =
        model(
            named(
                "Pet",
                union("kind", mapping("cat", "Cat"), ref("Cat")),
                "Cat",
                object(named("kind", string(), "lives", integer()), "kind", "lives"),
                "Kitten",
                allOf(ref("Cat"), object(named("age", integer())))));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Kitten.kt"))
        .contains("val kind: String,")
        .doesNotContain(": Pet");
    assertThat(content(files, SRC + "model/Cat.kt")).doesNotContain("kind");
  }

  @Test
  void optionReachedThroughAnAliasOrAWrapperGetsTheSupertype() {
    ApiModel model =
        model(
            named(
                "Pet",
                union(
                    "kind",
                    mapping("cat", "CatAlias", "dog", "DogWrap"),
                    ref("CatAlias"),
                    ref("DogWrap")),
                "CatAlias",
                ref("Cat"),
                "DogWrap",
                allOf(ref("Dog")),
                "Cat",
                object(named("kind", string(), "lives", integer()), "kind", "lives"),
                "Dog",
                object(named("kind", string(), "good", bool()), "kind")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Cat.kt")).contains("@SerialName(\"cat\")", ") : Pet");
    assertThat(content(files, SRC + "model/Dog.kt")).contains("@SerialName(\"dog\")", ") : Pet");
    assertThat(content(files, SRC + "model/CatAlias.kt")).contains("typealias CatAlias = Cat");
    assertThat(content(files, SRC + "model/DogWrap.kt")).contains("typealias DogWrap = Dog");
  }

  @Test
  void unionWithoutOptionsIsJsonElement() {
    ApiModel model = model(named("Empty", union("kind", Map.of())));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Empty.kt"))
        .contains("typealias Empty = JsonElement");
  }

  @Test
  void wrappedDiscriminatedUnionIsASealedInterfaceNamedAfterTheWrapper() {
    ApiModel model =
        model(
            named(
                "Pick",
                allOf(union("kind", Map.of(), ref("Cat"))),
                "Cat",
                object(named("kind", string(), "lives", integer()), "kind", "lives")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Pick.kt")).contains("sealed interface Pick");
    assertThat(content(files, SRC + "model/Cat.kt")).contains(") : Pick");
    assertThat(relativePaths(model)).doesNotContain("model/PickModel.kt");
  }

  @Test
  void singlePartAllOfKeepsItsPartsType() {
    ApiModel model =
        model(
            named(
                "Label", allOf(string()),
                "Bag", allOf(new ObjectSchema(Map.of(), Set.of(), string(), false, null))));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Label.kt")).contains("typealias Label = String");
    assertThat(content(files, SRC + "model/Bag.kt"))
        .contains("typealias Bag = Map<String, String>");
  }

  @Test
  void nestedRefOnlyWrapperIsTheRefWithoutACopy() {
    Schema owner = allOf(allOf(ref("Owner")));
    ApiModel model =
        model(
            named(
                "Owner", object(named("nickname", string())),
                "Holder", object(named("owner", owner))));

    assertThat(relativePaths(model)).doesNotContain("model/HolderOwner.kt");
    assertThat(content(generator.generate(model, ctx()), SRC + "model/Holder.kt"))
        .contains("val owner: Owner? = null,");
  }

  @Test
  void duplicateEnumValuesGiveOneEntry() {
    ApiModel model = model(named("Letter", enumOf(PrimitiveType.STRING, "a", "a")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Letter.kt"))
        .containsOnlyOnce("@SerialName(\"a\")");
  }

  @Test
  void collidingSchemaNamesGetAModelSuffix() {
    ApiModel model = model(named("Pet", object(named()), "pet", object(named())));

    assertThat(relativePaths(model)).contains("model/Pet.kt", "model/PetModel.kt");
  }

  @Test
  void schemaNamedLikeTheClientIsRenamed() {
    ApiModel model = model(named("ThingsClient", object(named())));

    assertThat(relativePaths(model)).contains("model/ThingsClientModel.kt");
  }

  @Test
  void schemaNamedLikeAnImportedSerializationNameIsRenamed() {
    ApiModel model = model(named("ContentType", object(named()), "OptIn", object(named())));

    assertThat(relativePaths(model)).contains("model/ContentTypeModel.kt", "model/OptInModel.kt");
  }

  @Test
  void schemaNamedLikeAnApiClassIsRenamed() {
    ApiModel model = model(List.of(operation("pet", "getPet")), named("PetApi", object(named())));

    assertThat(relativePaths(model)).contains("model/PetApiModel.kt");
  }

  @Test
  void schemaNamesThatDifferOnlyInCaseGetAModelSuffix() {
    ApiModel model = model(named("PetStore", object(named()), "Petstore", object(named())));

    assertThat(relativePaths(model)).contains("model/PetStore.kt", "model/PetstoreModel.kt");
  }

  @Test
  void schemaNamedLikeTheClientInAnotherCaseIsRenamed() {
    ApiModel model = model(named("thingsclient", object(named())));

    assertThat(relativePaths(model)).contains("model/ThingsclientModel.kt");
  }

  @Test
  void namesDropTheCharactersKotlinRejects() {
    ApiModel model =
        new ApiModel(
            new Info("Things m\u00b2", "1.0.0", null, null),
            List.of(),
            Map.of(),
            List.of(),
            List.of(),
            named(
                "Size\u00b2",
                object(named("m\u00b2", string(), "\u00b2", string()), "m\u00b2", "\u00b2"),
                "\u00b23d",
                object(named())));

    var files = generator.generate(model, ctx());
    assertThat(files)
        .extracting(GeneratedFile::path)
        .contains(SRC + "ThingsMClient.kt", SRC + "model/Size.kt", SRC + "model/_3d.kt");
    assertThat(content(files, SRC + "model/Size.kt"))
        .contains("val m: String,", "@SerialName(\"\u00b2\") val `value`: String,");
  }

  @Test
  void collidingMembersGetAnUnderscore() {
    ApiModel model =
        model(named("Thing", object(named("+1", string(), "-1", string()), "+1", "-1")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Thing.kt"))
        .contains("@SerialName(\"+1\") val _1: String,", "@SerialName(\"-1\") val _1_: String,");
  }

  @Test
  void collidingEnumEntriesGetAnUnderscore() {
    ApiModel model = model(named("Colour", enumOf(PrimitiveType.STRING, "Red", "red")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Colour.kt"))
        .contains("Red(\"Red\"),", "Red_(\"red\"),");
  }

  @Test
  void enumEntryNamedCompanionIsRenamed() {
    ApiModel model = model(named("Word", enumOf(PrimitiveType.STRING, "companion")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Word.kt"))
        .contains("Companion_(\"companion\")")
        .doesNotContain("Companion(\"companion\")");
  }

  @Test
  void inlineObjectGetsItsOwnFile() {
    assertThat(content("bookshelf", SRC + "model/BookCopies.kt"))
        .contains("data class BookCopies(", "val total: Long,", "val available: Long,");
    assertThat(content("bookshelf", SRC + "model/Book.kt")).contains("val copies: BookCopies,");
  }

  @Test
  void inlineStringEnumGetsItsOwnFile() {
    assertThat(content("bookshelf", SRC + "model/LoanStatus.kt"))
        .contains("enum class LoanStatus", "Active(\"active\")");
    assertThat(content("bookshelf", SRC + "model/Loan.kt")).contains("val status: LoanStatus,");
  }

  @Test
  void arrayAliasHoldsItsInlineEnumAsAnItemFile() {
    ApiModel model = model(named("Tags", array(enumOf(PrimitiveType.STRING, "a", "b"))));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Tags.kt"))
        .contains("typealias Tags = List<TagsItem>");
    assertThat(relativePaths(model)).contains("model/TagsItem.kt");
  }

  @Test
  void mapAliasHoldsItsInlineObjectAsAValueFile() {
    ApiModel model =
        model(
            named(
                "Scores",
                new ObjectSchema(
                    Map.of(),
                    Set.of(),
                    object(named("points", integer()), "points"),
                    false,
                    null)));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Scores.kt"))
        .contains("typealias Scores = Map<String, ScoresValue>");
    assertThat(content(generator.generate(model, ctx()), SRC + "model/ScoresValue.kt"))
        .contains("data class ScoresValue(", "val points: Long,");
  }

  @Test
  void oneRefAllOfIsTheRefItWraps() {
    assertThat(relativePaths("polymorphism")).doesNotContain("model/CatOwner.kt");
    assertThat(content("polymorphism", SRC + "model/Cat.kt")).contains("val owner: Owner? = null,");
    assertThat(content("polymorphism", SRC + "model/OptionalOwner.kt"))
        .contains("typealias OptionalOwner = Owner");
  }

  @Test
  void allOfMergesPartsIntoOneDataClass() {
    assertThat(content("polymorphism", SRC + "model/Kitten.kt"))
        .contains(
            "data class Kitten(", "val name: String? = null,", "val ageMonths: Long? = null,");
  }

  @Test
  void allOfThatOnlyWrapsEachOtherTerminatesAsJsonElementAliases() {
    ApiModel model =
        model(
            named(
                "A", new AllOfSchema(List.of(ref("B")), false, null),
                "B", new AllOfSchema(List.of(ref("A")), false, null)));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/A.kt"))
        .contains("typealias A = JsonElement");
    assertThat(content(generator.generate(model, ctx()), SRC + "model/B.kt"))
        .contains("typealias B = JsonElement");
  }

  @Test
  void allOfThatReferencesItselfMergesWithoutLooping() {
    ApiModel model =
        model(
            named(
                "Loop",
                new AllOfSchema(List.of(ref("Loop"), object(named("x", string()))), false, null)));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Loop.kt"))
        .contains("data class Loop(", "val x: String? = null,");
  }

  @Test
  void selfReferentialAliasRendersTheInnerReferenceAsJsonElement() {
    ApiModel model = model(named("Tree", array(ref("Tree"))));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Tree.kt"))
        .contains("typealias Tree = List<JsonElement>");
  }

  @Test
  void aliasCycleRendersEveryInnerReferenceAsJsonElement() {
    ApiModel model = model(named("Ping", array(ref("Pong")), "Pong", array(ref("Ping"))));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Ping.kt"))
        .contains("typealias Ping = List<JsonElement>");
    assertThat(content(generator.generate(model, ctx()), SRC + "model/Pong.kt"))
        .contains("typealias Pong = List<JsonElement>");
  }

  @Test
  void nullableThroughRefsAndInListItems() {
    ApiModel model =
        model(
            named(
                "Owner",
                object(named("nickname", string())),
                "OptionalOwner",
                new AllOfSchema(List.of(ref("Owner")), true, null),
                "Holder",
                object(
                    named(
                        "owner", ref("OptionalOwner"),
                        "names", array(nullableString()),
                        "nick", nullableString()),
                    "owner",
                    "names")));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Holder.kt"))
        .contains(
            "val owner: OptionalOwner? = null,",
            "val names: List<String?>,",
            "val nick: String? = null,");
  }

  @Test
  void numericAndBooleanEnumsAreAliasesOfTheirScalars() {
    ApiModel model =
        model(
            named(
                "Level",
                enumOf(PrimitiveType.NUMBER, "1.5", "2.5"),
                "Flag",
                enumOf(PrimitiveType.BOOLEAN, "true"),
                "Thing",
                object(
                    named(
                        "level", enumOf(PrimitiveType.INTEGER, "1", "2"),
                        "flag", enumOf(PrimitiveType.BOOLEAN, "false")))));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Level.kt")).contains("typealias Level = Double");
    assertThat(content(files, SRC + "model/Flag.kt")).contains("typealias Flag = Boolean");
    assertThat(content(files, SRC + "model/Thing.kt"))
        .contains("val level: Long? = null,", "val flag: Boolean? = null,");
    assertThat(relativePaths(model)).doesNotContain("model/ThingLevel.kt", "model/ThingFlag.kt");
  }

  @Test
  void freeFormObjectIsAJsonElementAlias() {
    ApiModel model = model(named("Free", object(named())));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Free.kt"))
        .contains("typealias Free = JsonElement")
        .contains("import kotlinx.serialization.json.JsonElement");
  }

  @Test
  void openObjectIsAMapAlias() {
    ApiModel model =
        model(named("Bag", new ObjectSchema(Map.of(), Set.of(), string(), false, null)));

    assertThat(content(generator.generate(model, ctx()), SRC + "model/Bag.kt"))
        .contains("typealias Bag = Map<String, String>");
  }

  @Test
  void wireNameNeedingEscapesIsWrittenAsAKotlinLiteral() {
    ApiModel model =
        model(
            named(
                "Thing",
                object(named("a$\"b", string()), "a$\"b"),
                "Say",
                enumOf(PrimitiveType.STRING, "say \"hi\" $x")));

    var files = generator.generate(model, ctx());
    assertThat(content(files, SRC + "model/Thing.kt"))
        .contains("@SerialName(\"a\\$\\\"b\") val aB: String,");
    assertThat(content(files, SRC + "model/Say.kt")).contains("SayHiX(\"say \\\"hi\\\" \\$x\")");
  }

  @Test
  void optionSentAsABodyKeepsTheUnionSealedAndSendsItAsTheUnion() {
    var operations = List.of(postWithBody(ref("Cat")));
    assertSealedPet(operations, petSchemas());
    assertThat(things(operations, petSchemas()))
        .contains("create(body: Cat) {", "client.send<Pet>(");
  }

  @Test
  void optionSentAsAListKeepsTheUnionSealedAndSendsItAsAListOfTheUnion() {
    var operations = List.of(postWithBody(array(ref("Cat"))));
    assertSealedPet(operations, petSchemas());
    assertThat(things(operations, petSchemas()))
        .contains("create(body: List<Cat>) {", "client.send<List<Pet>>(");
  }

  @Test
  void optionalOptionBodyKeepsTheUnionSealed() {
    var operations =
        List.of(postWithRequestBody(new RequestBody(false, "application/json", ref("Cat"))));
    assertSealedPet(operations, petSchemas());
    assertThat(things(operations, petSchemas()))
        .contains("create(body: Cat? = null) {", "client.send<Pet>(");
  }

  @Test
  void multipartBodyThatRefsAnOptionKeepsTheUnionSealed() {
    var operations =
        List.of(postWithRequestBody(new RequestBody(true, "multipart/form-data", ref("Cat"))));
    assertSealedPet(operations, petSchemas());
    assertThat(things(operations, petSchemas())).contains("client.send<Unit>(");
  }

  @Test
  void droppedHeaderParameterKeepsTheUnionSealed() {
    assertSealedPet(
        List.of(
            op(
                "things",
                "find",
                "get",
                "/things",
                List.of(param("Accept", ParamLocation.HEADER, false, ref("Cat"))),
                null,
                Map.of())),
        petSchemas());
  }

  @Test
  void repeatedParameterThatIsDroppedKeepsTheUnionSealed() {
    assertSealedPet(
        List.of(
            op(
                "things",
                "find",
                "get",
                "/things",
                List.of(
                    param("q", ParamLocation.QUERY, false, integer()),
                    param("q", ParamLocation.QUERY, false, ref("Cat"))),
                null,
                Map.of())),
        petSchemas());
  }

  @Test
  void pathParameterThatThePathDoesNotUseKeepsTheUnionSealed() {
    assertSealedPet(
        List.of(
            op(
                "things",
                "find",
                "get",
                "/things",
                List.of(param("id", ParamLocation.PATH, true, ref("Cat"))),
                null,
                Map.of())),
        petSchemas());
  }

  @Test
  void optionInTwoSealedUnionsIsSealedInBothAndSentAsTheFirst() {
    var schemas = petSchemas();
    schemas.put("Animal", union("kind", mapping("cat", "Cat"), ref("Cat")));
    var operations = List.of(postWithBody(ref("Cat")));
    var files = generator.generate(model(operations, schemas), ctx());
    assertThat(content(files, SRC + "model/Pet.kt")).contains("sealed interface Pet");
    assertThat(content(files, SRC + "model/Animal.kt")).contains("sealed interface Animal");
    assertThat(content(files, SRC + "model/Cat.kt")).contains("Animal");
    assertThat(things(operations, schemas)).contains("client.send<Pet>(");
  }

  @Test
  void optionHoldingAnotherOptionInItsBodyStillUnsealsTheUnion() {
    var schemas = petSchemas();
    schemas.put("Pet", union("kind", mapping("cat", "Cat", "dog", "Dog"), ref("Cat"), ref("Dog")));
    schemas.put(
        "Cat",
        object(
            named("kind", string(), "lives", integer(), "friend", ref("Dog")),
            "kind",
            "lives",
            "friend"));
    schemas.put("Dog", object(named("kind", string(), "bark", bool()), "kind", "bark"));
    assertUnsealedPet(List.of(postWithBody(ref("Cat"))), schemas);
  }

  @Test
  void optionThroughAnAliasAsTheBodyKeepsTheUnionSealed() {
    var schemas = petSchemas();
    schemas.put("CatAlias", ref("Cat"));
    var operations = List.of(postWithBody(ref("CatAlias")));
    assertSealedPet(operations, schemas);
    assertThat(things(operations, schemas)).contains("client.send<Pet>(");
  }

  @Test
  void listNestedDeeperThanTheBodyStillUnsealsTheUnion() {
    assertUnsealedPet(List.of(postWithBody(array(array(ref("Cat"))))), petSchemas());
  }

  @Test
  void listOfNullableOptionsIsSentAsAListOfNullableUnions() {
    var operations = List.of(postWithBody(array(new RefSchema("Cat", true, null))));
    assertSealedPet(operations, petSchemas());
    assertThat(things(operations, petSchemas()))
        .contains("create(body: List<Cat?>) {", "client.send<List<Pet?>>(");
  }

  @Test
  void listAliasOfOptionsKeepsTheUnionSealed() {
    var schemas = petSchemas();
    schemas.put("Cats", array(ref("Cat")));
    var operations = List.of(postWithBody(ref("Cats")));
    assertSealedPet(operations, schemas);
    assertThat(things(operations, schemas)).contains("client.send<List<Pet>>(");
  }

  @Test
  void optionAsAPropertyOfTheBodyObjectUnsealsTheUnion() {
    assertUnsealedPet(List.of(postWithBody(object(named("cat", ref("Cat")), "cat"))), petSchemas());
  }

  @Test
  void optionInANestedObjectOfTheBodyUnsealsTheUnion() {
    assertUnsealedPet(
        List.of(postWithBody(object(named("box", object(named("cat", ref("Cat")), "cat")), "box"))),
        petSchemas());
  }

  @Test
  void optionAsAParameterUnsealsTheUnion() {
    assertUnsealedPet(List.of(getWithParameter(ref("Cat"))), petSchemas());
  }

  @Test
  void optionUsedOnlyInAResponseKeepsTheUnionSealed() {
    assertSealedPet(List.of(getWithResponse(ref("Cat"))), petSchemas());
  }

  @Test
  void bodyTypedAsTheUnionKeepsItSealed() {
    assertSealedPet(List.of(postWithBody(ref("Pet"))), petSchemas());
  }

  @Test
  void bodyMergingTheOptionThroughAllOfKeepsTheUnionSealed() {
    var schemas = petSchemas();
    schemas.put("Kitten", allOf(ref("Cat"), object(named("age", integer()))));
    var operations = List.of(postWithBody(ref("Kitten")));
    assertSealedPet(operations, schemas);
    assertThat(
            content(generator.generate(model(operations, schemas), ctx()), SRC + "model/Kitten.kt"))
        .contains("val kind: String,");
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveBodyThatReachesNoDirectOptionTerminatesAndKeepsTheUnionSealed() {
    var schemas = petSchemas();
    schemas.put("Node", object(named("next", ref("Node"), "pet", ref("Pet")), "pet"));
    assertSealedPet(List.of(postWithBody(ref("Node"))), schemas);
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveBodyThatReachesAnOptionDirectlyTerminatesAndUnsealsTheUnion() {
    var schemas = petSchemas();
    schemas.put("Loop", object(named("next", ref("Loop"), "cat", ref("Cat")), "cat"));
    assertUnsealedPet(List.of(postWithBody(ref("Loop"))), schemas);
  }

  @Test
  void optionAsAMapValueUnsealsTheUnion() {
    assertUnsealedPet(
        List.of(postWithBody(new ObjectSchema(Map.of(), Set.of(), ref("Cat"), false, null))),
        petSchemas());
  }

  @Test
  void optionInheritedThroughAMultiPartAllOfUnsealsTheUnion() {
    var schemas = petSchemas();
    schemas.put("Owner", object(named("cat", ref("Cat")), "cat"));
    assertUnsealedPet(
        List.of(postWithBody(allOf(ref("Owner"), object(named("age", integer()))))), schemas);
  }

  @Test
  void optionInsideAnotherOptionUnsealsTheUnion() {
    var schemas = petSchemas();
    schemas.put("Pet", union("kind", mapping("cat", "Cat", "dog", "Dog"), ref("Cat"), ref("Dog")));
    schemas.put("Dog", object(named("kind", string(), "friend", ref("Cat")), "kind"));
    assertUnsealedPet(List.of(postWithBody(ref("Pet"))), schemas);
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveCompositeBodyInASpecWithNoUnionsTerminates() {
    var schemas = named("Node", compositeNode());
    var files = generator.generate(model(List.of(postWithBody(ref("Node"))), schemas), ctx());
    assertThat(content(files, SRC + "model/Node.kt")).contains("class Node");
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveCompositeBodyInASpecWithAUnionKeepsTheUnionSealed() {
    var schemas = petSchemas();
    schemas.put("Node", compositeNode());
    assertSealedPet(List.of(postWithBody(ref("Node"))), schemas);
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveCompositeBodyThatReachesAnOptionDirectlyUnsealsTheUnion() {
    var schemas = petSchemas();
    schemas.put(
        "Node",
        object(
            named("child", allOf(ref("Node"), object(named("role", string()))), "cat", ref("Cat")),
            "cat"));
    assertUnsealedPet(List.of(postWithBody(ref("Node"))), schemas);
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveCompositeInAnArrayBodyTerminates() {
    var schemas = petSchemas();
    schemas.put("Node", compositeNode());
    assertSealedPet(List.of(postWithBody(array(ref("Node")))), schemas);
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveCompositeInAMapValueBodyTerminates() {
    var schemas = petSchemas();
    schemas.put("Node", compositeNode());
    assertSealedPet(
        List.of(postWithBody(new ObjectSchema(Map.of(), Set.of(), ref("Node"), false, null))),
        schemas);
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void mutuallyRecursiveCompositeBodyTerminatesAndKeepsTheUnionSealed() {
    var schemas = petSchemas();
    schemas.put("A", object(named("b", allOf(ref("B"), object(named("x", string()))))));
    schemas.put("B", object(named("a", allOf(ref("A"), object(named("y", string()))))));
    assertSealedPet(List.of(postWithBody(ref("A"))), schemas);
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void wideRecursiveCompositeBodyTerminatesAndKeepsTheUnionSealed() {
    var schemas = petSchemas();
    var wide = new LinkedHashMap<String, Schema>();
    for (int i = 1; i <= 9; i++) {
      wide.put("p" + i, allOf(ref("Wide"), object(named("x" + i, string()))));
    }
    schemas.put("Wide", object(wide));
    assertSealedPet(List.of(postWithBody(ref("Wide"))), schemas);
  }

  // Resources and client properties

  private static final String PETS = SRC + "resources/PetsApi.kt";

  @Test
  void operationIsASuspendFunction() {
    assertThat(content("petstore", PETS))
        .contains(
            "suspend fun getPetById(petId: Long): Pet",
            "suspend fun listPets(limit: Int? = null): List<Pet> {");
  }

  @Test
  void requiredBodyIsPositionalAndNoResponseHasNoReturnType() {
    assertThat(content("petstore", PETS)).contains("suspend fun createPet(body: Pet) {");
  }

  @Test
  void resourceClassIsInternallyConstructedWithTheClient() {
    assertThat(content("petstore", PETS))
        .startsWith("package com.acme.petskt.resources\n")
        .contains(
            "class PetsApi internal constructor(",
            "    private val client: PetstoreClient,",
            ") {");
  }

  @Test
  void pathParamIsPathEncoded() {
    assertThat(content("petstore", PETS))
        .contains(
            "\"/pets/${petId.toString().encodeURLPathPart()}\"",
            "import io.ktor.http.encodeURLPathPart");
  }

  @Test
  void pathTextIsEscapedAsAKotlinTemplate() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "get",
                    "get",
                    "/a $b/\"x\"/{id}",
                    List.of(param("id", ParamLocation.PATH, true, integer())),
                    null,
                    Map.of())),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("\"/a \\$b/\\\"x\\\"/${id.toString().encodeURLPathPart()}\"");
  }

  @Test
  void placeholderWithoutAParameterFailsGeneration() {
    ApiModel model =
        model(
            List.of(op("pets", "get", "get", "/x/{missing}", List.of(), null, Map.of())), Map.of());

    assertThatThrownBy(() -> generator.generate(model, ctx()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("missing");
  }

  @Test
  void enumParameterSendsItsWireValue() {
    assertThat(content("enums", SRC + "resources/DefaultApi.kt"))
        .contains("\"color\" to color?.toString()", "color: Color? = null");
  }

  @Test
  void listParameterIsSentAsCommaSeparatedValues() {
    assertThat(content("params", SRC + "resources/SearchApi.kt"))
        .contains("\"tags\" to tags.joinToString(\",\")", "tags: List<String>,");
  }

  @Test
  void objectParameterIsSentAsItsWireText() {
    assertThat(content("params", SRC + "resources/SearchApi.kt"))
        .contains(
            "\"filter\" to filter?.let { wireText(it) }",
            "\"/filters/${wireText(filter).encodeURLPathPart()}\"",
            "import com.acme.petskt.wireText")
        .doesNotContain("sdkJson", "import kotlinx.serialization.encodeToString");
  }

  @Test
  void listWithNullableItemsIsSentAsWireText() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "fetchItems",
                    "get",
                    "/x",
                    List.of(param("ids", ParamLocation.QUERY, true, array(nullableString()))),
                    null,
                    Map.of())),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("\"ids\" to wireText(ids)", "ids: List<String?>");
  }

  @Test
  void nestedArrayIsSentAsWireTextWhenOptional() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "fetchGrid",
                    "get",
                    "/x",
                    List.of(param("grid", ParamLocation.QUERY, false, array(array(integer())))),
                    null,
                    Map.of())),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("\"grid\" to grid?.let { wireText(it) }", "grid: List<List<Long>>? = null");
  }

  @Test
  void pathParameterOfAUnionIsSentAsItsWireText() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "fetchById",
                    "get",
                    "/x/{id}",
                    List.of(
                        param(
                            "id",
                            ParamLocation.PATH,
                            true,
                            union(null, Map.of(), string(), integer()))),
                    null,
                    Map.of())),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("\"/x/${wireText(id).encodeURLPathPart()}\"");
  }

  @Test
  @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
  void recursiveAliasParameterTerminatesAndIsSentAsWireText() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "fetchTree",
                    "get",
                    "/x",
                    List.of(param("tree", ParamLocation.QUERY, true, ref("Tree"))),
                    null,
                    Map.of())),
            named("Tree", array(ref("Tree"))));

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("\"tree\" to wireText(tree)");
  }

  @Test
  void pathParameterThatThePathDoesNotUseIsIgnored() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "fetchPlain",
                    "get",
                    "/x",
                    List.of(param("id", ParamLocation.PATH, true, integer())),
                    null,
                    Map.of())),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("suspend fun fetchPlain() {", "\"/x\",")
        .doesNotContain("id: Int");
  }

  @Test
  void traceOperationIsSentWithAParsedMethod() {
    ApiModel model =
        model(
            List.of(op("pets", "traceItems", "trace", "/x", List.of(), null, Map.of())), Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("HttpMethod.parse(\"TRACE\")");
  }

  @Test
  void lintSensitiveFunctionNamesAreKeptAndTheEditorconfigAllowsThem() {
    ApiModel model =
        model(
            List.of(
                op("pets", "getUser", "get", "/a", List.of(), null, Map.of()),
                op("pets", "getUser_", "get", "/b", List.of(), null, Map.of()),
                op("pets", "toString_", "get", "/c", List.of(), null, Map.of()),
                op("pets", "_2fa", "get", "/d", List.of(), null, Map.of())),
            Map.of());
    var files = generator.generate(model, ctx());

    // memberName drops the underscore of getUser_, so it clashes with getUser and gets a suffix.
    assertThat(content(files, SRC + "resources/PetsApi.kt"))
        .contains(
            "suspend fun getUser() {",
            "suspend fun getUser_() {",
            "suspend fun toString_() {",
            "suspend fun _2fa() {");
    assertThat(content(files, ROOT + ".editorconfig"))
        .contains("ktlint_standard_function-naming = disabled");
  }

  @Test
  void nullOptionalValuesAreLeftOut() {
    assertThat(content("petstore", PETS)).contains("\"limit\" to limit?.toString()");
  }

  @Test
  void droppedHeaderNamesAreNotSent() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "get",
                    "get",
                    "/x",
                    List.of(
                        param("Accept", ParamLocation.HEADER, false, string()),
                        param("content-type", ParamLocation.HEADER, false, string()),
                        param("Authorization", ParamLocation.HEADER, false, string())),
                    null,
                    Map.of())),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .doesNotContain("Accept", "content-type", "Authorization", "headers");
  }

  @Test
  void repeatedParameterKeepsItsFirstDeclaration() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "get",
                    "get",
                    "/x",
                    List.of(
                        param("q", ParamLocation.QUERY, false, string()),
                        param("q", ParamLocation.QUERY, true, integer())),
                    null,
                    Map.of())),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("q: String? = null")
        .doesNotContain("Long", "q_");
  }

  @Test
  void headerAndCookieParametersShareOneCookieHeader() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "get",
                    "get",
                    "/x",
                    List.of(
                        param("X-Trace", ParamLocation.HEADER, false, string()),
                        param("session", ParamLocation.COOKIE, true, string()),
                        param("theme", ParamLocation.COOKIE, false, integer())),
                    null,
                    Map.of())),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains(
            "\"X-Trace\" to xTrace,",
            "\"Cookie\" to cookieHeader(\"session\" to session, \"theme\" to theme?.toString()),",
            "import com.acme.petskt.cookieHeader");
  }

  @Test
  void parametersNamedLikeTheBodyOrTheClientAreRenamed() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "post",
                    "post",
                    "/x",
                    List.of(
                        param("body", ParamLocation.QUERY, true, string()),
                        param("client", ParamLocation.QUERY, false, string())),
                    new RequestBody(true, "application/json", ref("Pet")),
                    Map.of())),
            named("Pet", object(named("name", string()), "name")));

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("body_: String,", "body: Pet,", "client_: String? = null,");
  }

  @Test
  void jsonBodyIsSentWithItsContentTypeOnlyWhenItIsNotPlainJson() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "post",
                    "post",
                    "/plain",
                    List.of(),
                    new RequestBody(true, "application/json; charset=utf-8", ref("Pet")),
                    Map.of()),
                op(
                    "pets",
                    "post",
                    "post",
                    "/problem",
                    List.of(),
                    new RequestBody(true, "application/problem+json", ref("Pet")),
                    Map.of())),
            named("Pet", object(named("name", string()), "name")));

    String api = content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt");
    assertThat(api)
        .contains(
            "import io.ktor.http.ContentType", "ContentType.parse(\"application/problem+json\")")
        .containsOnlyOnce("ContentType.parse(");
  }

  @Test
  void nonJsonBodyHasNoBodyParameter() {
    ApiModel model =
        model(
            List.of(
                op(
                    "files",
                    "put",
                    "put",
                    "/upload",
                    List.of(),
                    new RequestBody(true, "text/plain", string()),
                    Map.of())),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/FilesApi.kt"))
        .contains("suspend fun put() {", "send<Unit>(")
        .doesNotContain("body:");
  }

  @Test
  void optionalBodyIsANullableParameterWithADefault() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "post",
                    "post",
                    "/x",
                    List.of(),
                    new RequestBody(false, "application/json", ref("Pet")),
                    Map.of())),
            named("Pet", object(named("name", string()), "name")));

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("suspend fun post(body: Pet? = null) {");
  }

  @Test
  void nullableResponseIsANullableReturnType() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "fetch",
                    "get",
                    "/x",
                    List.of(),
                    null,
                    Map.of("200", new Response("200", null, new RefSchema("Pet", true, null))))),
            named("Pet", object(named("name", string()), "name")));

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("suspend fun fetch(): Pet? {", "client.send<Unit>(", "return response.decode()");
  }

  @Test
  void securityLiteralKeepsEmptyAlternatives() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "get",
                    "get",
                    "/x",
                    List.of(),
                    null,
                    Map.of(),
                    List.of(List.of(), List.of("a", "b")))),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("listOf(emptyList(), listOf(\"a\", \"b\"))");
  }

  @Test
  void operationsWithoutRequirementsSendAnEmptyList() {
    assertThat(content("auth-schemes", SRC + "resources/DefaultApi.kt"))
        .contains(
            "listOf(listOf(\"bearerAuth\"))", "listOf(listOf(\"headerKey\"))", "emptyList(),");
  }

  @Test
  void inlineTypesAreNamedAfterTheOperation() {
    ApiModel model =
        model(
            List.of(
                op(
                    "pets",
                    "listThings",
                    "get",
                    "/x",
                    List.of(
                        param(
                            "status",
                            ParamLocation.QUERY,
                            false,
                            enumOf(PrimitiveType.STRING, "open", "closed"))),
                    null,
                    Map.of(
                        "200", new Response("200", null, object(named("id", integer()), "id"))))),
            Map.of());
    var files = generator.generate(model, ctx());

    assertThat(content(files, SRC + "resources/PetsApi.kt"))
        .contains(
            "import com.acme.petskt.model.ListThingsResponse",
            "import com.acme.petskt.model.ListThingsStatus",
            "status: ListThingsStatus? = null",
            ": ListThingsResponse {");
    assertThat(relativePaths(model))
        .contains("model/ListThingsResponse.kt", "model/ListThingsStatus.kt");
  }

  @Test
  void resourceFilesImportOnlyWhatTheyUse() {
    assertThat(content("petstore", PETS)).contains("import com.acme.petskt.model.Pet");
    assertThat(content("auth-schemes", SRC + "resources/DefaultApi.kt"))
        .doesNotContain("com.acme.petskt.model.", "import com.acme.petskt.cookieHeader");
  }

  @Test
  void operationsAreSortedByOperationId() {
    String api = content("petstore", PETS);
    assertThat(api.indexOf("fun createPet"))
        .isLessThan(api.indexOf("fun getPetById"))
        .isLessThan(api.indexOf("fun listPets"));
  }

  @Test
  void duplicateMethodNamesAreMadeUnique() {
    ApiModel model = model(List.of(operation("pets", "find"), operation("pets", "find")), Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("suspend fun find() {", "suspend fun find_() {");
  }

  @Test
  void tagsGroupIntoOneResourcePerTagAndUntaggedOperationsGoToDefaultApi() {
    assertThat(relativePaths("multi-tag"))
        .contains("resources/PetsApi.kt", "resources/StoreApi.kt", "resources/AdminApi.kt");
    assertThat(relativePaths("auth-schemes")).contains("resources/DefaultApi.kt");
  }

  @Test
  void tagsThatDifferOnlyInCaseShareOneResource() {
    ApiModel model =
        model(List.of(operation("pets", "listA"), operation("Pets", "listB")), Map.of());

    assertThat(relativePaths(model)).containsOnlyOnce("resources/PetsApi.kt");
    assertThat(content(generator.generate(model, ctx()), SRC + "resources/PetsApi.kt"))
        .contains("fun listA()", "fun listB()");
  }

  @Test
  void clientExposesOnePropertyPerFirstTag() {
    assertThat(content("multi-tag", SRC + "MultiTagClient.kt"))
        .contains(
            "val pets: PetsApi = PetsApi(this)",
            "val store: StoreApi = StoreApi(this)",
            "import com.acme.petskt.resources.PetsApi");
  }

  @Test
  void emptySuccessResponseMakesTheResultNullableAndDecodesOrNull() {
    ApiModel model =
        model(
            List.of(
                op(
                    "things",
                    "fetch",
                    "get",
                    "/x",
                    List.of(),
                    null,
                    Map.of(
                        "200", new Response("200", null, ref("Pet")),
                        "202", new Response("202", null, null),
                        "204", new Response("204", null, null)))),
            named("Pet", object(named("name", string()), "name")));

    assertThat(things(model))
        .contains("suspend fun fetch(): Pet? {", "return response.decodeOrNull()");
  }

  @Test
  void successResponsesThatAllCarryASchemaKeepTheResultNonNull() {
    ApiModel model =
        model(
            List.of(
                op(
                    "things",
                    "fetch",
                    "get",
                    "/x",
                    List.of(),
                    null,
                    Map.of(
                        "200", new Response("200", null, ref("Pet")),
                        "201", new Response("201", null, ref("Pet"))))),
            named("Pet", object(named("name", string()), "name")));

    assertThat(things(model))
        .contains("suspend fun fetch(): Pet {", "return response.decode()")
        .doesNotContain("decodeOrNull");
  }

  @Test
  void transportDecodesAnEmptyBodyAsNull() {
    assertThat(content("petstore", SRC + "Transport.kt"))
        .contains(
            "internal suspend inline fun <reified T> HttpResponse.decodeOrNull(): T? {",
            "if (text.isBlank()) null else sdkJson.decodeFromString(text)");
  }

  @Test
  void tagNamedLikeTheSdkJsonHelperGetsAnApiSuffixOnTheClientProperty() {
    ApiModel model = model(List.of(operation("sdkJson", "fetch")), Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "ThingsClient.kt"))
        .contains("val sdkJsonApi: SdkJsonApi = SdkJsonApi(this)");
  }

  @Test
  void schemaNamedLikeTheFacadeOfAnAliasFileIsRenamed() {
    ApiModel model =
        model(
            named(
                "Foo", array(string()),
                "FooKt", object(named("x", string()), "x")));

    var paths = generator.generate(model, ctx()).stream().map(GeneratedFile::path).toList();
    assertThat(paths).doesNotContain(SRC + "model/FooKt.kt");
    assertThat(content(generator.generate(model, ctx()), SRC + "model/FooKtModel.kt"))
        .contains("class FooKtModel(", "val x: String");
  }

  @Test
  void clientPropertyNamesThatCollideWithTheClientGetAnApiSuffix() {
    ApiModel model =
        model(
            List.of(operation("config", "a"), operation("http", "b"), operation("close", "c")),
            Map.of());

    assertThat(content(generator.generate(model, ctx()), SRC + "ThingsClient.kt"))
        .contains(
            "val configApi: ConfigApi = ConfigApi(this)",
            "val httpApi: HttpApi = HttpApi(this)",
            "val closeApi: CloseApi = CloseApi(this)");
  }

  @Test
  void noOperationsMeansNoResourcesAndNoClientProperties() {
    ApiModel model = model(Map.of());

    assertThat(relativePaths(model)).noneMatch(path -> path.startsWith("resources/"));
    assertThat(content(generator.generate(model, ctx()), SRC + "ThingsClient.kt"))
        .doesNotContain("Api(this)");
  }

  @Test
  void clientNameForTheTitleHttpDoesNotClashWithKtor() {
    ApiModel base = model(Map.of());
    ApiModel model =
        new ApiModel(
            new Info("HTTP", "1.0.0", null, null),
            base.servers(),
            base.securitySchemes(),
            base.tags(),
            base.operations(),
            base.schemas());

    assertThat(content(generator.generate(model, ctx()), SRC + "HttpApiClient.kt"))
        .contains("class HttpApiClient(", "import io.ktor.client.HttpClient");
  }

  @Test
  void transportCarriesTheContentTypeAndSharesTheCookieEncoding() {
    assertThat(content("petstore", SRC + "Transport.kt"))
        .contains(
            "headers: List<Pair<String, String?>>",
            "contentType: ContentType = ContentType.Application.Json",
            "internal fun cookieHeader(",
            "internal fun cookieValue(");
  }

  @Test
  void wireTextSkipsNullItemsAndSendsPrimitivesWithoutQuotes() {
    assertThat(content("petstore", SRC + "Transport.kt"))
        .contains(
            "internal inline fun <reified T> wireText(value: T): String",
            "is JsonPrimitive -> element.content",
            "filter { it !is JsonNull }",
            "import kotlinx.serialization.json.JsonNull");
  }

  /** A node whose child is an allOf that merges the node again, with a role of its own. */
  private static ObjectSchema compositeNode() {
    return object(named("child", allOf(ref("Node"), object(named("role", string())))));
  }

  /**
   * Pet, a union over Cat by mapping, and Cat, which has the discriminator and a lives property.
   */
  private static Map<String, Schema> petSchemas() {
    return named(
        "Pet",
        union("kind", mapping("cat", "Cat"), ref("Cat")),
        "Cat",
        object(named("kind", string(), "lives", integer()), "kind", "lives"));
  }

  private void assertUnsealedPet(List<Operation> operations, Map<String, Schema> schemas) {
    var files = generator.generate(model(operations, schemas), ctx());
    assertThat(content(files, SRC + "model/Pet.kt")).contains("typealias Pet = JsonElement");
    assertThat(content(files, SRC + "model/Cat.kt"))
        .contains("val kind: String,", "val lives: Long,")
        .doesNotContain("@SerialName", ": Pet");
  }

  private void assertSealedPet(List<Operation> operations, Map<String, Schema> schemas) {
    var files = generator.generate(model(operations, schemas), ctx());
    assertThat(content(files, SRC + "model/Pet.kt")).contains("sealed interface Pet");
    assertThat(content(files, SRC + "model/Cat.kt"))
        .contains("@SerialName(\"cat\")", ") : Pet")
        .doesNotContain("kind");
  }

  private static Operation op(
      String tag,
      String operationId,
      String method,
      String path,
      List<Parameter> parameters,
      RequestBody body,
      Map<String, Response> responses) {
    return op(tag, operationId, method, path, parameters, body, responses, List.of());
  }

  private static Operation op(
      String tag,
      String operationId,
      String method,
      String path,
      List<Parameter> parameters,
      RequestBody body,
      Map<String, Response> responses,
      List<List<String>> requirements) {
    List<String> schemes = requirements.stream().flatMap(List::stream).distinct().toList();
    return new Operation(
        operationId,
        false,
        method,
        path,
        tag,
        null,
        null,
        parameters,
        body,
        responses,
        schemes,
        false,
        requirements);
  }

  private static Parameter param(String name, ParamLocation in, boolean required, Schema schema) {
    return new Parameter(name, in, required, schema, null);
  }

  private static Operation postWithBody(Schema body) {
    return new Operation(
        "create",
        false,
        "post",
        "/things",
        "things",
        null,
        null,
        List.of(),
        new RequestBody(true, "application/json", body),
        Map.of(),
        List.of(),
        false);
  }

  private static Operation postWithRequestBody(RequestBody body) {
    return new Operation(
        "create", false, "post", "/things", "things", null, null, List.of(), body, Map.of(),
        List.of(), false);
  }

  private static Operation getWithParameter(Schema schema) {
    return new Operation(
        "find",
        false,
        "get",
        "/things",
        "things",
        null,
        null,
        List.of(new Parameter("q", ParamLocation.QUERY, false, schema, null)),
        null,
        Map.of(),
        List.of(),
        false);
  }

  private static Operation getWithResponse(Schema schema) {
    return new Operation(
        "list",
        false,
        "get",
        "/things",
        "things",
        null,
        null,
        List.of(),
        null,
        Map.of("200", new Response("200", null, schema)),
        List.of(),
        false);
  }

  private static OneOfSchema union(
      String discriminator, Map<String, String> mapping, Schema... options) {
    return new OneOfSchema(List.of(options), discriminator, false, null, mapping);
  }

  /** A discriminator mapping from alternating keys and schema names, in the order given. */
  private static Map<String, String> mapping(String... keysAndNames) {
    Map<String, String> out = new LinkedHashMap<>();
    for (int i = 0; i < keysAndNames.length; i += 2) {
      out.put(keysAndNames[i], keysAndNames[i + 1]);
    }
    return out;
  }

  private static PrimitiveSchema bool() {
    return new PrimitiveSchema(PrimitiveType.BOOLEAN, null, false, null);
  }

  private static ApiModel model(Map<String, Schema> schemas) {
    return model(List.of(), schemas);
  }

  private static ApiModel model(List<Operation> operations, Map<String, Schema> schemas) {
    return new ApiModel(
        new Info("Things", "1.0.0", null, null),
        List.of(),
        Map.of(),
        List.of(),
        operations,
        schemas);
  }

  private static AllOfSchema allOf(Schema... parts) {
    return new AllOfSchema(List.of(parts), false, null);
  }

  private static Operation operation(String tag, String operationId) {
    return new Operation(
        operationId,
        false,
        "get",
        "/things",
        tag,
        null,
        null,
        List.of(),
        null,
        Map.of(),
        List.of(),
        false);
  }

  /** The entries in the order given: alternating names and schemas. */
  private static Map<String, Schema> named(Object... nameAndSchema) {
    Map<String, Schema> out = new LinkedHashMap<>();
    for (int i = 0; i < nameAndSchema.length; i += 2) {
      out.put((String) nameAndSchema[i], (Schema) nameAndSchema[i + 1]);
    }
    return out;
  }

  private static ObjectSchema object(Map<String, Schema> properties, String... required) {
    return new ObjectSchema(properties, Set.of(required), null, false, null);
  }

  private static PrimitiveSchema string() {
    return new PrimitiveSchema(PrimitiveType.STRING, null, false, null);
  }

  private static PrimitiveSchema nullableString() {
    return new PrimitiveSchema(PrimitiveType.STRING, null, true, null);
  }

  private static PrimitiveSchema integer() {
    return new PrimitiveSchema(PrimitiveType.INTEGER, null, false, null);
  }

  private static EnumSchema enumOf(PrimitiveType type, String... values) {
    return new EnumSchema(type, List.of(values), false, null);
  }

  private static ArraySchema array(Schema items) {
    return new ArraySchema(items, false, null);
  }

  private static RefSchema ref(String name) {
    return new RefSchema(name, false, null);
  }

  private List<String> relativePaths(ApiModel model) {
    return generator.generate(model, ctx()).stream()
        .map(GeneratedFile::path)
        .filter(path -> path.startsWith(SRC))
        .map(path -> path.substring(SRC.length()))
        .toList();
  }

  private List<String> relativePaths(String fixture) {
    return relativePaths(FixtureSpecs.load(fixture));
  }

  private String allKotlin(String fixture) {
    return generate(fixture, ctx()).stream()
        .filter(f -> f.path().endsWith(".kt"))
        .map(GeneratedFile::content)
        .collect(Collectors.joining("\n"));
  }

  private static GeneratorContext ctx() {
    return ctx("com.acme", "pets-kt");
  }

  private static GeneratorContext ctx(String kotlinGroupId, String kotlinArtifactId) {
    return new GeneratorContext(
        ".emitkit/",
        "1.0.0",
        new PackageNames(
            null, "pets", null, null, null, null, null, kotlinGroupId, kotlinArtifactId),
        List.of("kotlin"),
        Optional.empty());
  }

  private List<GeneratedFile> generate(String fixture, GeneratorContext ctx) {
    return generator.generate(FixtureSpecs.load(fixture), ctx);
  }

  /** The resource file of the "things" tag for these operations and schemas. */
  private String things(List<Operation> operations, Map<String, Schema> schemas) {
    return things(model(operations, schemas));
  }

  private String things(ApiModel model) {
    return content(generator.generate(model, ctx()), SRC + "resources/ThingsApi.kt");
  }

  private String content(String fixture, String path) {
    return content(generate(fixture, ctx()), path);
  }

  private static String content(List<GeneratedFile> files, String path) {
    return files.stream().filter(f -> f.path().equals(path)).findFirst().orElseThrow().content();
  }
}
