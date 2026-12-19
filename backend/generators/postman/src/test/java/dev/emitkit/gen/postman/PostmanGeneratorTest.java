package dev.emitkit.gen.postman;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.ExampleSynthesizer;
import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.core.golden.GoldenFiles;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.parse.SpecParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PostmanGeneratorTest {

  private static final String ROOT = ".emitkit/postman/";
  private static final String SCHEMA_V21 =
      "https://schema.getpostman.com/json/collection/v2.1.0/collection.json";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final PostmanGenerator generator = new PostmanGenerator();

  @ParameterizedTest
  @ValueSource(strings = {"petstore", "auth-schemes", "multi-tag"})
  void matchesGolden(String fixture) {
    GoldenFiles.assertMatches(fixture, generator.generate(FixtureSpecs.load(fixture), ctx()));
  }

  @Test
  void outputIsByteStable() {
    ApiModel model = FixtureSpecs.load("petstore");
    assertThat(generator.generate(model, ctx())).isEqualTo(generator.generate(model, ctx()));
  }

  @Test
  void idIsPOSTMAN() {
    assertThat(generator.id()).isEqualTo(GeneratorId.POSTMAN);
  }

  @Test
  void emitsCollectionAndEnvironment() {
    List<GeneratedFile> files = generator.generate(FixtureSpecs.load("petstore"), ctx());
    assertThat(files)
        .extracting(GeneratedFile::path)
        .containsExactly(ROOT + "collection.json", ROOT + "environment.json");
    assertThat(files).extracting(GeneratedFile::kind).containsOnly(FileKind.GENERATED);
  }

  @Test
  void infoSchemaIsV21() {
    JsonNode info = collection(FixtureSpecs.load("petstore")).get("info");
    assertThat(info.get("schema").asString()).isEqualTo(SCHEMA_V21);
    assertThat(info.get("name").asString()).isEqualTo("Petstore");
  }

  @Test
  void folderPerTag_declaredOrderFirst() {
    // multi-tag declares pets, store, admin; its operations first appear as pets, admin, store.
    assertThat(folderNames(collection(FixtureSpecs.load("multi-tag"))))
        .containsExactly("pets", "store", "admin");
  }

  @Test
  void undeclaredTagsFollowDeclaredInFirstSeenOrder() {
    ApiModel model = parse(FLAT_SPEC_WITH_UNDECLARED_TAGS);
    assertThat(folderNames(collection(model))).containsExactly("pets", "zoo", "alpha", "default");
  }

  @Test
  void requestBodyIsExampleJson() {
    ApiModel model = FixtureSpecs.load("petstore");
    Operation op = operation(model, "createPet");
    String expected =
        ExampleSynthesizer.toJson(
            new ExampleSynthesizer(model.schemas()).requestExample(op).orElseThrow());

    JsonNode request = request(collection(model), "createPet");
    JsonNode body = request.get("body");
    assertThat(body.get("mode").asString()).isEqualTo("raw");
    assertThat(body.get("raw").asString()).isEqualTo(expected);
    assertThat(body.get("options").get("raw").get("language").asString()).isEqualTo("json");
    assertThat(headerValue(request, "Content-Type")).isEqualTo("application/json");
  }

  @Test
  void pathParamBecomesColonVariable() {
    JsonNode url = request(collection(FixtureSpecs.load("petstore")), "getPetById").get("url");
    assertThat(url.get("raw").asString()).isEqualTo("{{baseUrl}}/pets/:petId");
    assertThat(url.get("host").get(0).asString()).isEqualTo("{{baseUrl}}");
    assertThat(strings(url.get("path"))).containsExactly("pets", ":petId");
    JsonNode variable = url.get("variable").get(0);
    assertThat(variable.get("key").asString()).isEqualTo("petId");
    assertThat(variable.get("value").asString()).isEqualTo("1");
  }

  @Test
  void optionalQueryParamIsDisabled() {
    JsonNode url = request(collection(parse(ITEMS_SPEC)), "listItems").get("url");
    JsonNode page = url.get("query").get(0);
    JsonNode limit = url.get("query").get(1);
    assertThat(page.get("key").asString()).isEqualTo("page");
    assertThat(page.has("disabled")).isFalse();
    assertThat(limit.get("key").asString()).isEqualTo("limit");
    assertThat(limit.get("disabled").asBoolean()).isTrue();
    // Only enabled query params reach the raw URL.
    assertThat(url.get("raw").asString()).isEqualTo("{{baseUrl}}/items?page=1");
  }

  @Test
  void noSecurity_isNoauth() {
    JsonNode request = request(collection(FixtureSpecs.load("auth-schemes")), "getPublic");
    assertThat(request.get("auth").get("type").asString()).isEqualTo("noauth");
  }

  @Test
  void tagWithNoOperations_getsNoFolder() {
    ApiModel model = parse(TAG_WITHOUT_OPERATIONS_SPEC);
    assertThat(folderNames(collection(model))).containsExactly("pets");
  }

  @Test
  void parameterExample_beatsSynthesizedValue() {
    JsonNode request = request(collection(parse(EXAMPLE_PARAM_SPEC)), "getItem");
    assertThat(request.get("url").get("variable").get(0).get("value").asString()).isEqualTo("25");
    assertThat(request.get("url").get("query").get(0).get("value").asString()).isEqualTo("25");
    // limit is optional, so it is disabled and stays out of the raw URL.
    assertThat(request.get("url").get("raw").asString()).isEqualTo("{{baseUrl}}/items/:id");
  }

  @Test
  void formBodies_useUrlencodedAndFormdataModes() {
    JsonNode collection = collection(parse(FORM_SPEC));

    JsonNode login = request(collection, "login");
    assertThat(headerValue(login, "Content-Type")).isEqualTo("application/x-www-form-urlencoded");
    JsonNode urlencoded = login.get("body");
    assertThat(urlencoded.get("mode").asString()).isEqualTo("urlencoded");
    assertThat(entries(urlencoded.get("urlencoded"))).containsExactly("user=string", "pin=1");

    JsonNode upload = request(collection, "upload");
    JsonNode formdata = upload.get("body");
    assertThat(formdata.get("mode").asString()).isEqualTo("formdata");
    assertThat(formdata.get("formdata").get(0).get("key").asString()).isEqualTo("file");
    assertThat(formdata.get("formdata").get(0).get("value").asString()).isEqualTo("string");
    assertThat(formdata.get("formdata").get(0).get("type").asString()).isEqualTo("text");
  }

  @Test
  void otherBodyTypeIsRawText() {
    JsonNode body = request(collection(parse(TEXT_SPEC)), "saveNote").get("body");
    assertThat(body.get("mode").asString()).isEqualTo("raw");
    assertThat(body.get("raw").asString()).isEqualTo("string");
    assertThat(body.has("options")).isFalse();
  }

  @Test
  void headerAndCookieParamsBecomeHeaders() {
    JsonNode request = request(collection(parse(HEADER_SPEC)), "getThing");
    assertThat(headerKeys(request)).containsExactly("X-Request-Id", "Cookie", "Content-Type");
    assertThat(headerValue(request, "X-Request-Id")).isEqualTo("string");
    assertThat(headerValue(request, "Cookie")).isEqualTo("session=string; theme=string");
  }

  @Test
  void baseUrlIsFirstServer_orLocalhost() {
    assertThat(
            environment(FixtureSpecs.load("petstore")).get("values").get(0).get("value").asString())
        .isEqualTo("http://localhost");
    assertThat(environment(parse(SERVERS_SPEC)).get("values").get(0).get("value").asString())
        .isEqualTo("https://api.example.com/v1");
  }

  @Test
  void environmentIdIsSlugOfTitle() {
    JsonNode environment = environment(FixtureSpecs.load("petstore"));
    assertThat(environment.get("id").asString()).isEqualTo("emitkit-petstore");
    assertThat(environment.get("name").asString()).isEqualTo("Petstore (EmitKit)");
    assertThat(environment.get("_postman_variable_scope").asString()).isEqualTo("environment");
    JsonNode baseUrl = environment.get("values").get(0);
    assertThat(baseUrl.get("key").asString()).isEqualTo("baseUrl");
    assertThat(baseUrl.get("type").asString()).isEqualTo("default");
    assertThat(baseUrl.get("enabled").asBoolean()).isTrue();
  }

  private static final String FLAT_SPEC_WITH_UNDECLARED_TAGS =
      """
      openapi: 3.0.3
      info: {title: Flat, version: 1.0.0}
      tags:
        - name: pets
      paths:
        /zoo:
          get: {operationId: zooOp, tags: [zoo], responses: {'200': {description: ok}}}
        /pets:
          get: {operationId: petsOp, tags: [pets], responses: {'200': {description: ok}}}
        /alpha:
          get: {operationId: alphaOp, tags: [alpha], responses: {'200': {description: ok}}}
        /plain:
          get: {operationId: plainOp, responses: {'200': {description: ok}}}
      """;

  private static final String ITEMS_SPEC =
      """
      openapi: 3.0.3
      info: {title: Items, version: 1.0.0}
      paths:
        /items:
          get:
            operationId: listItems
            parameters:
              - {name: page, in: query, required: true, schema: {type: integer}}
              - {name: limit, in: query, schema: {type: integer}}
            responses:
              '200': {description: ok}
      """;

  private static final String TAG_WITHOUT_OPERATIONS_SPEC =
      """
      openapi: 3.0.3
      info: {title: Tags, version: 1.0.0}
      tags:
        - name: pets
        - name: unused
      paths:
        /pets:
          get: {operationId: listPets, tags: [pets], responses: {'200': {description: ok}}}
      """;

  private static final String EXAMPLE_PARAM_SPEC =
      """
      openapi: 3.0.3
      info: {title: Examples, version: 1.0.0}
      paths:
        /items/{id}:
          get:
            operationId: getItem
            parameters:
              - {name: id, in: path, required: true, schema: {type: integer}, example: 25}
              - {name: limit, in: query, schema: {type: integer}, example: 25}
            responses:
              '200': {description: ok}
      """;

  private static final String FORM_SPEC =
      """
      openapi: 3.0.3
      info: {title: Forms, version: 1.0.0}
      paths:
        /login:
          post:
            operationId: login
            requestBody:
              required: true
              content:
                application/x-www-form-urlencoded:
                  schema:
                    type: object
                    properties:
                      user: {type: string}
                      pin: {type: integer}
            responses:
              '200': {description: ok}
        /upload:
          post:
            operationId: upload
            requestBody:
              required: true
              content:
                multipart/form-data:
                  schema:
                    type: object
                    properties:
                      file: {type: string}
            responses:
              '200': {description: ok}
      """;

  private static final String TEXT_SPEC =
      """
      openapi: 3.0.3
      info: {title: Text, version: 1.0.0}
      paths:
        /notes:
          post:
            operationId: saveNote
            requestBody:
              required: true
              content:
                text/plain:
                  schema: {type: string}
            responses:
              '200': {description: ok}
      """;

  private static final String HEADER_SPEC =
      """
      openapi: 3.0.3
      info: {title: Headers, version: 1.0.0}
      paths:
        /things:
          post:
            operationId: getThing
            parameters:
              - {name: X-Request-Id, in: header, required: true, schema: {type: string}}
              - {name: session, in: cookie, schema: {type: string}}
              - {name: theme, in: cookie, schema: {type: string}}
            requestBody:
              required: true
              content:
                application/json:
                  schema: {type: object, properties: {name: {type: string}}}
            responses:
              '200': {description: ok}
      """;

  private static final String SERVERS_SPEC =
      """
      openapi: 3.0.3
      info: {title: Servers, version: 1.0.0}
      servers:
        - url: https://api.example.com/v1/
        - url: https://other.example.com
      paths:
        /ping:
          get: {operationId: ping, responses: {'200': {description: ok}}}
      """;

  private static GeneratorContext ctx() {
    return new GeneratorContext(
        ".emitkit/",
        "1.2.3",
        new PackageNames(null, "pets", null, null, null),
        List.of(),
        Optional.empty());
  }

  private static ApiModel parse(String yaml) {
    var result = new SpecParser().parse(yaml);
    assertThat(result.errors()).isEmpty();
    return result.model();
  }

  private JsonNode collection(ApiModel model) {
    return json(model, "collection.json");
  }

  private JsonNode environment(ApiModel model) {
    return json(model, "environment.json");
  }

  private JsonNode json(ApiModel model, String file) {
    String path = ROOT + file;
    String content =
        generator.generate(model, ctx()).stream()
            .filter(f -> f.path().equals(path))
            .findFirst()
            .orElseThrow()
            .content();
    return JSON.readTree(content);
  }

  private static Operation operation(ApiModel model, String operationId) {
    return model.operations().stream()
        .filter(op -> op.operationId().equals(operationId))
        .findFirst()
        .orElseThrow();
  }

  /** The request of the item named {@code name}, searched through every folder. */
  private static JsonNode request(JsonNode collection, String name) {
    for (JsonNode folder : collection.get("item")) {
      for (JsonNode item : folder.get("item")) {
        if (item.get("name").asString().equals(name)) {
          return item.get("request");
        }
      }
    }
    throw new AssertionError("no request named " + name);
  }

  private static List<String> folderNames(JsonNode collection) {
    List<String> names = new ArrayList<>();
    collection.get("item").forEach(folder -> names.add(folder.get("name").asString()));
    return names;
  }

  private static List<String> strings(JsonNode array) {
    List<String> out = new ArrayList<>();
    array.forEach(node -> out.add(node.asString()));
    return out;
  }

  /** The {@code key=value} text of each entry of a key/value array. */
  private static List<String> entries(JsonNode array) {
    List<String> out = new ArrayList<>();
    array.forEach(node -> out.add(node.get("key").asString() + "=" + node.get("value").asString()));
    return out;
  }

  private static List<String> headerKeys(JsonNode request) {
    List<String> keys = new ArrayList<>();
    request.get("header").forEach(node -> keys.add(node.get("key").asString()));
    return keys;
  }

  private static String headerValue(JsonNode request, String key) {
    for (JsonNode node : request.get("header")) {
      if (node.get("key").asString().equals(key)) {
        return node.get("value").asString();
      }
    }
    throw new AssertionError("no header " + key);
  }
}
