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
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.parse.SpecParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
    assertThat(headerKeys(request))
        .containsExactly("X-Request-Id", "X-Trace", "Cookie", "Content-Type");
    assertThat(headerValue(request, "X-Request-Id")).isEqualTo("string");
    // Only the required cookie is sent; the optional theme cookie is left out.
    assertThat(headerValue(request, "Cookie")).isEqualTo("session=string");
  }

  @Test
  void optionalHeaderParamIsDisabled_requiredIsNot() {
    JsonNode request = request(collection(parse(HEADER_SPEC)), "getThing");
    assertThat(header(request, "X-Trace").toString())
        .isEqualTo("{\"key\":\"X-Trace\",\"value\":\"string\",\"disabled\":true}");
    assertThat(header(request, "X-Request-Id").has("disabled")).isFalse();
  }

  @Test
  void optionalCookiesAreOmitted_andNoCookieHeaderWhenNothingRemains() {
    JsonNode request = request(collection(parse(COOKIE_SPEC)), "onlyOptional");
    assertThat(headerKeys(request)).isEmpty();
  }

  @Test
  void reservedHeaderParamsAreIgnored() {
    JsonNode request = request(collection(parse(SHADOW_SPEC)), "shadowed");
    assertThat(headerKeys(request)).containsExactly("X-Trace", "Cookie");
  }

  @Test
  void apiKeyCredentialWinsOverParamOfSameLocationAndName() {
    JsonNode request = request(collection(parse(SHADOW_SPEC)), "shadowed");
    // The x-api-key header param matches the header key case-insensitively, so it is dropped.
    assertThat(headerKeys(request)).doesNotContain("x-api-key");
    // The query key matches exactly; API_KEY differs by case, so it stays, disabled.
    JsonNode url = request.get("url");
    assertThat(entries(url.get("query")))
        .containsExactly("API_KEY=string", "api_key={{extraQuery}}");
    assertThat(url.get("query").get(0).get("disabled").asBoolean()).isTrue();
    assertThat(url.get("raw").asString()).isEqualTo("{{baseUrl}}/shadowed?api_key={{extraQuery}}");
    // The cookie param sid is dropped in favour of the extra cookie key of the same name.
    assertThat(headerValue(request, "Cookie")).isEqualTo("sid={{extraCookie}}");
  }

  @Test
  void furtherApiKeysOfTheFirstAlternativeAreSent() {
    ApiModel model = parse(EXTRA_KEYS_SPEC);
    JsonNode request = request(collection(model), "extras");
    assertThat(authType(request)).isEqualTo("apikey");
    assertThat(authAttribute(request, "key")).isEqualTo("X-Primary");
    assertThat(authAttribute(request, "value")).isEqualTo("{{primary}}");

    // The header extra follows the header params and comes before the Cookie header.
    assertThat(headerKeys(request)).containsExactly("X-Trace", "X-Extra", "Cookie");
    assertThat(headerValue(request, "X-Extra")).isEqualTo("{{headerExtra}}");
    assertThat(headerValue(request, "Cookie")).isEqualTo("extra_c={{cookieExtra}}");

    // The query extra follows the query params, is enabled, and is in the raw URL.
    JsonNode url = request.get("url");
    assertThat(entries(url.get("query"))).containsExactly("page=1", "extra_q={{queryExtra}}");
    assertThat(url.get("query").get(1).has("disabled")).isFalse();
    assertThat(url.get("raw").asString())
        .isEqualTo("{{baseUrl}}/extras?page=1&extra_q={{queryExtra}}");

    // The http extra sends nothing, but keeps its environment keys.
    assertThat(headerKeys(request)).doesNotContain("Authorization");
    assertThat(envKeys(environment(model)))
        .containsExactly(
            "baseUrl",
            "primary",
            "headerExtra",
            "queryExtra",
            "cookieExtra",
            "basicExtraUsername",
            "basicExtraPassword");
  }

  @Test
  void cookieAuthKeyIsFirstInCookieHeader_thenExtraCookieKeys() {
    JsonNode request = request(collection(parse(SHADOW_SPEC)), "cookieFirst");
    // The cookie auth key sets no auth block, so it is the cookie entry after the cookie params.
    assertThat(authType(request)).isEqualTo("noauth");
    // The sid param is shadowed by the extra sid cookie key; theme is required and stays.
    assertThat(headerValue(request, "Cookie"))
        .isEqualTo("theme=string; lang={{cookieFirst}}; sid={{extraCookie}}");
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
  void baseUrl_absoluteServerKeepsItsHost_withoutTrailingSlash() {
    assertThat(PostmanCollection.baseUrl(withServer("https://api.example.com/v3/")))
        .isEqualTo("https://api.example.com/v3");
  }

  @Test
  void baseUrl_templatedServerIsKeptVerbatim() {
    assertThat(PostmanCollection.baseUrl(withServer("https://{tenant}.example.com/")))
        .isEqualTo("https://{tenant}.example.com");
  }

  @Test
  void baseUrl_relativeServerIsLocalhostPlusPath() {
    assertThat(PostmanCollection.baseUrl(withServer("/api/v3/")))
        .isEqualTo("http://localhost/api/v3");
    assertThat(PostmanCollection.baseUrl(withServer("api/v3")))
        .isEqualTo("http://localhost/api/v3");
    assertThat(PostmanCollection.baseUrl(withServer("/"))).isEqualTo("http://localhost");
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

  @Test
  void titleWithoutLettersOrDigits_environmentIdIsEmitkitValue() {
    assertThat(environment(parse(PUNCTUATION_TITLE_SPEC)).get("id").asString())
        .isEqualTo("emitkit-value");
  }

  @Test
  void authSchemesFixture_apiKeyBecomesApikeyAuth() {
    JsonNode collection = collection(FixtureSpecs.load("auth-schemes"));

    JsonNode header = request(collection, "getWithHeaderKey");
    assertThat(authType(header)).isEqualTo("apikey");
    assertThat(authAttribute(header, "key")).isEqualTo("X-API-Key");
    assertThat(authAttribute(header, "value")).isEqualTo("{{headerKey}}");
    assertThat(authAttribute(header, "in")).isEqualTo("header");
    assertThat(headerKeys(header)).doesNotContain("X-API-Key");

    JsonNode query = request(collection, "getWithQueryKey");
    assertThat(authType(query)).isEqualTo("apikey");
    assertThat(authAttribute(query, "key")).isEqualTo("api_key");
    assertThat(authAttribute(query, "value")).isEqualTo("{{queryKey}}");
    assertThat(authAttribute(query, "in")).isEqualTo("query");

    JsonNode environment = environment(FixtureSpecs.load("auth-schemes"));
    assertThat(envEntry(environment, "headerKey").get("type").asString()).isEqualTo("secret");
    assertThat(envEntry(environment, "queryKey").get("type").asString()).isEqualTo("secret");
  }

  @Test
  void bearerAndBasicSchemes_mapToTheirAuthTypes() {
    JsonNode collection = collection(FixtureSpecs.load("auth-schemes"));

    JsonNode inherited = request(collection, "getInherited");
    assertThat(authType(inherited)).isEqualTo("bearer");
    assertThat(authAttribute(inherited, "token")).isEqualTo("{{bearerAuthToken}}");

    JsonNode basic = request(collection, "getWithBasic");
    assertThat(authType(basic)).isEqualTo("basic");
    assertThat(authAttribute(basic, "username")).isEqualTo("{{basicAuthUsername}}");
    assertThat(authAttribute(basic, "password")).isEqualTo("{{basicAuthPassword}}");

    JsonNode environment = environment(FixtureSpecs.load("auth-schemes"));
    assertThat(envEntry(environment, "bearerAuthToken").get("type").asString()).isEqualTo("secret");
    assertThat(envEntry(environment, "basicAuthUsername").get("type").asString())
        .isEqualTo("secret");
    assertThat(envEntry(environment, "basicAuthPassword").get("type").asString())
        .isEqualTo("secret");
  }

  @Test
  void oauthScheme_mapsToBearerTokenKey() {
    JsonNode oauth = request(collection(FixtureSpecs.load("auth-schemes")), "getWithOAuth");
    assertThat(authType(oauth)).isEqualTo("bearer");
    assertThat(authAttribute(oauth, "token")).isEqualTo("{{oauthToken}}");
    assertThat(envKeys(environment(FixtureSpecs.load("auth-schemes")))).contains("oauthToken");
  }

  @Test
  void environmentListsEverySchemeInDeclarationOrder() {
    assertThat(envKeys(environment(FixtureSpecs.load("auth-schemes"))))
        .containsExactly(
            "baseUrl",
            "headerKey",
            "queryKey",
            "bearerAuthToken",
            "basicAuthUsername",
            "basicAuthPassword",
            "oauthToken");
  }

  @Test
  void secretsHaveEmptyValues() {
    JsonNode environment = environment(FixtureSpecs.load("auth-schemes"));
    List<JsonNode> secrets = new ArrayList<>();
    environment
        .get("values")
        .forEach(value -> {
          if (value.get("type").asString().equals("secret")) {
            secrets.add(value);
          }
        });
    assertThat(secrets).hasSize(6);
    for (JsonNode secret : secrets) {
      assertThat(secret.get("value").asString()).isEmpty();
      assertThat(secret.get("enabled").asBoolean()).isTrue();
    }
  }

  @Test
  void authAttributesAreArrays() {
    JsonNode collection = collection(FixtureSpecs.load("auth-schemes"));
    for (String name : List.of("getWithHeaderKey", "getWithBasic", "getInherited")) {
      JsonNode auth = request(collection, name).get("auth");
      JsonNode attributes = auth.get(auth.get("type").asString());
      assertThat(attributes.isArray()).isTrue();
      for (JsonNode attribute : attributes) {
        assertThat(attribute.get("type").asString()).isEqualTo("string");
        assertThat(attribute.get("key").asString()).isNotEmpty();
      }
    }
  }

  @Test
  void cookieApiKey_becomesCookieHeaderAndNoauth() {
    JsonNode collection = collection(parse(COOKIE_SPEC));

    JsonNode withTheme = request(collection, "withTheme");
    assertThat(authType(withTheme)).isEqualTo("noauth");
    // The optional theme cookie is left out; only the api key cookie remains.
    assertThat(headerKeys(withTheme)).containsExactly("Cookie");
    assertThat(headerValue(withTheme, "Cookie")).isEqualTo("sid={{cookieKey}}");

    JsonNode bare = request(collection, "bare");
    assertThat(authType(bare)).isEqualTo("noauth");
    assertThat(headerKeys(bare)).containsExactly("Cookie", "Content-Type");
    assertThat(headerValue(bare, "Cookie")).isEqualTo("sid={{cookieKey}}");

    JsonNode environment = environment(parse(COOKIE_SPEC));
    assertThat(envEntry(environment, "cookieKey").get("type").asString()).isEqualTo("secret");
  }

  @Test
  void firstAlternativeOnly_whenSeveralAlternatives() {
    ApiModel model = parse(ALTERNATIVES_SPEC);
    JsonNode collection = collection(model);

    JsonNode alternatives = request(collection, "alternatives");
    assertThat(authType(alternatives)).isEqualTo("bearer");
    assertThat(authAttribute(alternatives, "token")).isEqualTo("{{tokenAuthToken}}");

    // Only the first scheme of the first alternative sets the auth. The further query api key of
    // the AND requirement is sent; the further bearer scheme sends nothing.
    JsonNode pair = request(collection, "pair");
    assertThat(authType(pair)).isEqualTo("apikey");
    assertThat(authAttribute(pair, "value")).isEqualTo("{{keyAuth}}");
    assertThat(headerKeys(pair)).isEmpty();
    assertThat(entries(pair.get("url").get("query"))).containsExactly("api_key={{queryAuth}}");

    // Every declared scheme keeps its environment keys, used or not.
    assertThat(envKeys(environment(model)))
        .containsExactly(
            "baseUrl",
            "tokenAuthToken",
            "keyAuth",
            "queryAuth",
            "unusedAuthUsername",
            "unusedAuthPassword");
  }

  @Test
  void emptyFirstAlternative_isNoauth() {
    JsonNode collection = collection(parse(ALTERNATIVES_SPEC));
    assertThat(authType(request(collection, "optional"))).isEqualTo("noauth");
    assertThat(authType(request(collection, "emptyOnly"))).isEqualTo("noauth");
  }

  @Test
  void httpSchemeIsCaseInsensitive_andOtherHttpSchemesDefaultToBearer() {
    JsonNode collection = collection(parse(HTTP_SCHEMES_SPEC));

    JsonNode upper = request(collection, "upperBearer");
    assertThat(authType(upper)).isEqualTo("bearer");
    assertThat(authAttribute(upper, "token")).isEqualTo("{{upperToken}}");

    JsonNode digest = request(collection, "digest");
    assertThat(authType(digest)).isEqualTo("bearer");
    assertThat(authAttribute(digest, "token")).isEqualTo("{{digestAuthToken}}");

    JsonNode oidc = request(collection, "oidc");
    assertThat(authType(oidc)).isEqualTo("bearer");
    assertThat(authAttribute(oidc, "token")).isEqualTo("{{oidcToken}}");

    assertThat(envKeys(environment(parse(HTTP_SCHEMES_SPEC))))
        .containsExactly("baseUrl", "upperToken", "digestAuthToken", "oidcToken");
  }

  @Test
  void apiKeyWithoutUsableLocation_isNoauthAndAddsNothing() {
    // The parser rejects an apiKey outside header, query and cookie, so the model is rebuilt with
    // the unusable scheme in place of the parsed one.
    ApiModel parsed = parse(UNUSABLE_KEY_SPEC);
    List<SecurityScheme> unusable =
        List.of(
            new SecurityScheme("pathKey", SecurityScheme.Kind.API_KEY, "path", "p", null),
            new SecurityScheme("pathKey", SecurityScheme.Kind.API_KEY, "header", null, null));
    for (SecurityScheme scheme : unusable) {
      ApiModel model =
          new ApiModel(
              parsed.info(),
              parsed.servers(),
              Map.of("pathKey", scheme),
              parsed.tags(),
              parsed.operations(),
              parsed.schemas());
      JsonNode request = request(collection(model), "pathKey");
      assertThat(authType(request)).isEqualTo("noauth");
      assertThat(headerKeys(request)).isEmpty();
      assertThat(envKeys(environment(model))).containsExactly("baseUrl", "pathKey");
    }
  }

  static final String EXTRA_KEYS_SPEC =
      """
      openapi: 3.0.3
      info: {title: Extras, version: 1.0.0}
      components:
        securitySchemes:
          primary: {type: apiKey, in: header, name: X-Primary}
          headerExtra: {type: apiKey, in: header, name: X-Extra}
          queryExtra: {type: apiKey, in: query, name: extra_q}
          cookieExtra: {type: apiKey, in: cookie, name: extra_c}
          basicExtra: {type: http, scheme: basic}
      paths:
        /extras:
          get:
            operationId: extras
            security:
              - primary: []
                headerExtra: []
                queryExtra: []
                cookieExtra: []
                basicExtra: []
            parameters:
              - {name: X-Trace, in: header, required: true, schema: {type: string}}
              - {name: page, in: query, required: true, schema: {type: integer}}
            responses:
              '200': {description: ok}
      """;

  /**
   * Params that clash with the api keys a request sends, and the reserved header names. {@code
   * /shadowed} authenticates with a header key and sends a query key and a cookie key as extras.
   * {@code /cookie-first} has a cookie key as its auth, then a second cookie key as an extra.
   */
  static final String SHADOW_SPEC =
      """
      openapi: 3.0.3
      info: {title: Shadow, version: 1.0.0}
      components:
        securitySchemes:
          primaryHeader: {type: apiKey, in: header, name: X-Api-Key}
          extraQuery: {type: apiKey, in: query, name: api_key}
          extraCookie: {type: apiKey, in: cookie, name: sid}
          cookieFirst: {type: apiKey, in: cookie, name: lang}
      paths:
        /shadowed:
          get:
            operationId: shadowed
            security:
              - primaryHeader: []
                extraQuery: []
                extraCookie: []
            parameters:
              - {name: x-api-key, in: header, required: true, schema: {type: string}}
              - {name: Accept, in: header, required: true, schema: {type: string}}
              - {name: content-type, in: header, required: true, schema: {type: string}}
              - {name: AUTHORIZATION, in: header, required: true, schema: {type: string}}
              - {name: X-Trace, in: header, required: true, schema: {type: string}}
              - {name: api_key, in: query, required: true, schema: {type: string}}
              - {name: API_KEY, in: query, schema: {type: string}}
              - {name: sid, in: cookie, required: true, schema: {type: string}}
            responses:
              '200': {description: ok}
        /cookie-first:
          get:
            operationId: cookieFirst
            security:
              - cookieFirst: []
                extraCookie: []
            parameters:
              - {name: sid, in: cookie, required: true, schema: {type: string}}
              - {name: theme, in: cookie, required: true, schema: {type: string}}
            responses:
              '200': {description: ok}
      """;

  static final String PUNCTUATION_TITLE_SPEC =
      """
      openapi: 3.0.3
      info: {title: '!!!', version: 1.0.0}
      paths:
        /ping:
          get: {operationId: ping, responses: {'200': {description: ok}}}
      """;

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

  static final String FORM_SPEC =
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

  static final String HEADER_SPEC =
      """
      openapi: 3.0.3
      info: {title: Headers, version: 1.0.0}
      paths:
        /things:
          post:
            operationId: getThing
            parameters:
              - {name: X-Request-Id, in: header, required: true, schema: {type: string}}
              - {name: X-Trace, in: header, schema: {type: string}}
              - {name: session, in: cookie, required: true, schema: {type: string}}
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

  static final String COOKIE_SPEC =
      """
      openapi: 3.0.3
      info: {title: Cookies, version: 1.0.0}
      components:
        securitySchemes:
          cookieKey: {type: apiKey, in: cookie, name: sid}
      paths:
        /only-optional:
          get:
            operationId: onlyOptional
            parameters:
              - {name: theme, in: cookie, schema: {type: string}}
            responses:
              '200': {description: ok}
        /with-theme:
          get:
            operationId: withTheme
            security:
              - cookieKey: []
            parameters:
              - {name: theme, in: cookie, schema: {type: string}}
            responses:
              '200': {description: ok}
        /bare:
          post:
            operationId: bare
            security:
              - cookieKey: []
            requestBody:
              required: true
              content:
                application/json:
                  schema: {type: object}
            responses:
              '200': {description: ok}
      """;

  static final String ALTERNATIVES_SPEC =
      """
      openapi: 3.0.3
      info: {title: Alternatives, version: 1.0.0}
      components:
        securitySchemes:
          tokenAuth: {type: http, scheme: bearer}
          keyAuth: {type: apiKey, in: header, name: X-Key}
          queryAuth: {type: apiKey, in: query, name: api_key}
          unusedAuth: {type: http, scheme: basic}
      paths:
        /alternatives:
          get:
            operationId: alternatives
            security:
              - tokenAuth: []
              - keyAuth: []
            responses:
              '200': {description: ok}
        /pair:
          get:
            operationId: pair
            security:
              - keyAuth: []
                tokenAuth: []
                queryAuth: []
            responses:
              '200': {description: ok}
        /optional:
          get:
            operationId: optional
            security:
              - {}
              - tokenAuth: []
            responses:
              '200': {description: ok}
        /empty-only:
          get:
            operationId: emptyOnly
            security:
              - {}
            responses:
              '200': {description: ok}
      """;

  private static final String HTTP_SCHEMES_SPEC =
      """
      openapi: 3.0.3
      info: {title: Http Schemes, version: 1.0.0}
      components:
        securitySchemes:
          upper: {type: http, scheme: Bearer}
          digestAuth: {type: http, scheme: digest}
          oidc: {type: openIdConnect, openIdConnectUrl: 'https://example.com/.well-known/openid-configuration'}
      paths:
        /upper:
          get:
            operationId: upperBearer
            security:
              - upper: []
            responses:
              '200': {description: ok}
        /digest:
          get:
            operationId: digest
            security:
              - digestAuth: []
            responses:
              '200': {description: ok}
        /oidc:
          get:
            operationId: oidc
            security:
              - oidc: []
            responses:
              '200': {description: ok}
      """;

  private static final String UNUSABLE_KEY_SPEC =
      """
      openapi: 3.0.3
      info: {title: Unusable, version: 1.0.0}
      components:
        securitySchemes:
          pathKey: {type: apiKey, in: header, name: X-Key}
      paths:
        /things:
          get:
            operationId: pathKey
            security:
              - pathKey: []
            responses:
              '200': {description: ok}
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

  /** The auth type of a request, such as {@code apikey} or {@code noauth}. */
  private static String authType(JsonNode request) {
    return request.get("auth").get("type").asString();
  }

  /** The value of the named attribute in the request's attribute-array auth block. */
  private static String authAttribute(JsonNode request, String name) {
    JsonNode auth = request.get("auth");
    for (JsonNode attribute : auth.get(auth.get("type").asString())) {
      if (attribute.get("key").asString().equals(name)) {
        return attribute.get("value").asString();
      }
    }
    throw new AssertionError("no auth attribute " + name);
  }

  private static JsonNode envEntry(JsonNode environment, String key) {
    for (JsonNode value : environment.get("values")) {
      if (value.get("key").asString().equals(key)) {
        return value;
      }
    }
    throw new AssertionError("no environment key " + key);
  }

  private static List<String> envKeys(JsonNode environment) {
    List<String> keys = new ArrayList<>();
    environment.get("values").forEach(value -> keys.add(value.get("key").asString()));
    return keys;
  }

  private static List<String> headerKeys(JsonNode request) {
    List<String> keys = new ArrayList<>();
    request.get("header").forEach(node -> keys.add(node.get("key").asString()));
    return keys;
  }

  private static String headerValue(JsonNode request, String key) {
    return header(request, key).get("value").asString();
  }

  private static JsonNode header(JsonNode request, String key) {
    for (JsonNode node : request.get("header")) {
      if (node.get("key").asString().equals(key)) {
        return node;
      }
    }
    throw new AssertionError("no header " + key);
  }

  private static ApiModel withServer(String url) {
    return parse(
        "openapi: 3.0.3\n"
            + "info: {title: Base, version: 1.0.0}\n"
            + "servers:\n  - url: '"
            + url
            + "'\n"
            + "paths:\n  /ping:\n    get: {operationId: ping, responses: {'200': {description: ok}}}\n");
  }
}
