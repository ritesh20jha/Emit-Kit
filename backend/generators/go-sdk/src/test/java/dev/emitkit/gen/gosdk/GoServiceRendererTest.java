package dev.emitkit.gen.gosdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.Info;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Services and operations built from hand-written models, for the cases no fixture covers. */
class GoServiceRendererTest {

  private static final String ROOT = ".emitkit/sdk/go/";
  private static final String MODULE = "github.com/acme/things-sdk";

  private final GoSdkGenerator generator = new GoSdkGenerator();

  @Test
  void reservedParameterNamesGetAnUnderscore() {
    ApiModel model =
        api(
            op(
                "lookup",
                "GET",
                "/items/{type}",
                "things",
                List.of(
                    path("type", string()),
                    query("url", true, string()),
                    query("ctx", true, string()),
                    query("string", true, string()),
                    query("body", false, string())),
                null,
                string(),
                List.of()));
    assertThat(service(model, "things_service.go"))
        .contains(
            "func (s *ThingsService) Lookup(ctx context.Context, type_ string, url_ string, "
                + "ctx_ string, string_ string, opts *LookupOptions) (string, error) {",
            "url.PathEscape(type_)",
            "q.Set(\"url\", url_)",
            "q.Set(\"ctx\", ctx_)",
            "q.Set(\"body\", *opts.Body)");
  }

  @Test
  void builtinsThatMethodBodiesCallAreNotParameterNames() {
    // len guards the optional array, and append adds the required cookie
    ApiModel model =
        api(
            op(
                "probe",
                "GET",
                "/len/{len}",
                "things",
                List.of(
                    path("len", string()),
                    cookie("append", true, string()),
                    query("tags", false, arrayOf(string()))),
                null,
                null,
                List.of()));
    assertThat(service(model, "things_service.go"))
        .contains(
            "func (s *ThingsService) Probe(ctx context.Context, len_ string, append_ string, "
                + "opts *ProbeOptions) error {",
            "url.PathEscape(len_)",
            "c = append(c, &http.Cookie{Name: \"append\", Value: append_})",
            "if len(opts.Tags) > 0 {");
  }

  @Test
  void clashingParameterAndMethodNamesGetANumber() {
    // "getItem" sorts before "get_item" ('I' precedes '_'), so it takes the plain name
    ApiModel model =
        api(
            op(
                "getItem",
                "GET",
                "/a",
                "things",
                List.of(query("a-b", true, string()), query("a_b", true, string())),
                null,
                null,
                List.of()),
            op("get_item", "GET", "/b", "things", List.of(), null, null, List.of()));
    assertThat(service(model, "things_service.go"))
        .contains(
            "func (s *ThingsService) GetItem(ctx context.Context, aB string, aB_2 string) error {",
            "func (s *ThingsService) GetItem_2(ctx context.Context) error {");
  }

  @Test
  void schemaNamedLikeAServiceOrOptionsTypeGetsAModelSuffixOnce() {
    ApiModel model =
        new ApiModel(
            new Info("Things", "1.0.0", null, null),
            List.of(),
            Map.of(),
            List.of(),
            List.of(
                op(
                    "list",
                    "GET",
                    "/pets",
                    "pets",
                    List.of(query("limit", false, integer())),
                    null,
                    null,
                    List.of())),
            ordered(
                "PetsService", object(ordered("id", string())),
                "ListOptions", object(ordered("id", string()))));
    String service = service(model, "pets_service.go");
    assertThat(service)
        .contains(
            "type PetsServiceService struct {",
            "type ListOptionsOptions struct {",
            "func (s *PetsServiceService) List(ctx context.Context, opts *ListOptionsOptions) error {");
    assertThat(content(model, ROOT + "models.go"))
        .contains("type PetsService struct {", "type ListOptions struct {");
  }

  @Test
  void importsFollowTheMethodsOfTheFile() {
    ApiModel model =
        api(
            op("ping", "GET", "/ping", "health", List.of(), null, null, List.of()),
            op(
                "listItems",
                "GET",
                "/items",
                "items",
                List.of(query("limit", false, integer())),
                null,
                null,
                List.of()));
    assertThat(service(model, "health_service.go"))
        .contains("\t\"context\"\n")
        .doesNotContain("\"fmt\"", "\"net/url\"", "\"net/http\"", "\"encoding/json\"");
    assertThat(service(model, "items_service.go"))
        .contains("\t\"fmt\"\n", "\t\"net/url\"\n")
        .doesNotContain("\"net/http\"");
  }

  @Test
  void optionalBodyIsAPointerAndANilableOneIsAValue() {
    ApiModel model =
        api(
            List.of(
                op(
                    "create",
                    "POST",
                    "/a",
                    "things",
                    List.of(),
                    new RequestBody(false, "application/json", ref("Pet")),
                    null,
                    List.of()),
                op(
                    "bulk",
                    "POST",
                    "/b",
                    "things",
                    List.of(),
                    new RequestBody(
                        false, "application/json", new ArraySchema(ref("Pet"), false, null)),
                    null,
                    List.of())),
            ordered("Pet", object(ordered("id", string()))));
    assertThat(service(model, "things_service.go"))
        .contains(
            "func (s *ThingsService) Create(ctx context.Context, body *Pet) error {",
            "func (s *ThingsService) Bulk(ctx context.Context, body []Pet) error {",
            "if body != nil {\n\t\tr.body = body\n\t}",
            "return s.client.do(ctx, r, nil)")
        .doesNotContain("body: body");
  }

  @Test
  void inlineEnumParameterAndInlineRequestAndResponseAreDeclaredInTheFile() {
    ApiModel model =
        api(
            op(
                "createThing",
                "POST",
                "/things",
                "things",
                List.of(
                    query(
                        "color",
                        false,
                        new EnumSchema(PrimitiveType.STRING, List.of("red", "blue"), false, null))),
                new RequestBody(
                    true, "application/json", object(ordered("name", string()), "name")),
                object(ordered("id", integer())),
                List.of()));
    assertThat(service(model, "things_service.go"))
        .contains(
            "type CreateThingColor string",
            "CreateThingColorRed  CreateThingColor = \"red\"",
            "Color *CreateThingColor",
            "type CreateThingRequest struct {",
            "type CreateThingResponse struct {",
            "func (s *ThingsService) CreateThing(ctx context.Context, body CreateThingRequest, "
                + "opts *CreateThingOptions) (CreateThingResponse, error) {");
  }

  @Test
  void ignoredAndRepeatedHeadersAreNotSentTwice() {
    ApiModel model =
        api(
            op(
                "get",
                "GET",
                "/h",
                "headers",
                List.of(
                    header("Accept", false, string()),
                    header("authorization", false, string()),
                    header("X-Trace", false, string()),
                    header("X-Trace", false, integer())),
                null,
                null,
                List.of()));
    assertThat(service(model, "headers_service.go"))
        .containsOnlyOnce("XTrace *string")
        .contains("h.Set(\"X-Trace\", *opts.XTrace)")
        .doesNotContain("\"Accept\"", "\"authorization\"", "Authorization");
  }

  @Test
  void requiredAndOptionalHeaderAndCookieParameters() {
    ApiModel model =
        api(
            op(
                "fetch",
                "GET",
                "/f",
                "f",
                List.of(
                    header("X-Id", true, string()),
                    cookie("token", true, string()),
                    cookie("session", false, string())),
                null,
                null,
                List.of()));
    assertThat(service(model, "f_service.go"))
        .contains(
            "func (s *FService) Fetch(ctx context.Context, xId string, token string, "
                + "opts *FetchOptions) error {",
            "h := http.Header{}",
            "var c []*http.Cookie",
            "h.Set(\"X-Id\", xId)",
            "c = append(c, &http.Cookie{Name: \"token\", Value: token})",
            "c = append(c, &http.Cookie{Name: \"session\", Value: *opts.Session})",
            "\n\t\tcookies: c,\n")
        .containsPattern("\\n\\tSession\\s+\\*string\\n");
  }

  @Test
  void arrayParametersInEveryLocation() {
    ApiModel model =
        api(
            op(
                "arrays",
                "GET",
                "/ids/{ids}",
                "arr",
                List.of(
                    path("ids", arrayOf(integer())),
                    query("tags", true, arrayOf(string())),
                    header("X-Codes", false, arrayOf(integer())),
                    cookie("flags", false, arrayOf(string()))),
                null,
                null,
                List.of()));
    assertThat(service(model, "arr_service.go"))
        .contains(
            "func (s *ArrService) Arrays(ctx context.Context, ids []int64, tags []string, "
                + "opts *ArraysOptions) error {",
            "url.PathEscape(joinValues(ids))",
            "for _, item := range tags {",
            "q.Add(\"tags\", item)",
            "if len(opts.XCodes) > 0 {",
            "for _, item := range opts.XCodes {",
            "h.Add(\"X-Codes\", fmt.Sprint(item))",
            "c = append(c, &http.Cookie{Name: \"flags\", Value: joinValues(opts.Flags)})")
        .containsPattern("\\n\\tXCodes\\s+\\[\\]int64\\n")
        .containsPattern("\\n\\tFlags\\s+\\[\\]string\\n");
  }

  @Test
  void literalPathTextIsPercentEncoded() {
    ApiModel model =
        api(
            op(
                "legacy",
                "GET",
                "/legacy/{ref}/café items",
                "legacy",
                List.of(path("ref", string())),
                null,
                null,
                List.of()));
    assertThat(service(model, "legacy_service.go"))
        .contains("\"/legacy/\" + url.PathEscape(ref) + \"/caf%C3%A9%20items\"");
  }

  @Test
  void undeclaredPathPlaceholderFails() {
    ApiModel model =
        api(op("missing", "GET", "/x/{missing}", "x", List.of(), null, null, List.of()));
    assertThatThrownBy(() -> generator.generate(model, ctx()))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("missing");
  }

  @Test
  void securityAlternativesAreLiteral() {
    ApiModel model =
        api(
            op(
                "either",
                "GET",
                "/e",
                "sec",
                List.of(),
                null,
                null,
                List.of(List.of("bearerAuth"), List.of("basicAuth", "keyAuth"))));
    assertThat(service(model, "sec_service.go"))
        .contains("security: [][]string{{\"bearerAuth\"}, {\"basicAuth\", \"keyAuth\"}},");
  }

  @Test
  void anEmptySecurityAlternativeIsAnEmptyList() {
    ApiModel model =
        api(op("optional", "GET", "/o", "sec", List.of(), null, null, List.of(List.of())));
    assertThat(service(model, "sec_service.go")).contains("security: [][]string{{}},");
  }

  @Test
  void anOperationWithoutSecurityHasNoSecurityField() {
    ApiModel model = api(op("open", "GET", "/p", "sec", List.of(), null, null, List.of()));
    assertThat(service(model, "sec_service.go")).doesNotContain("security:");
  }

  @Test
  void anApiWithNoOperationsHasNoServiceFiles() {
    ApiModel model = api();
    assertThat(generator.generate(model, ctx()))
        .extracting(GeneratedFile::path)
        .noneMatch(path -> path.endsWith("_service.go"));
    assertThat(content(model, ROOT + "client.go")).doesNotContain("Service");
  }

  @Test
  void servicesAndMethodsFollowTheirFirstAppearanceAndOperationIdOrder() {
    ApiModel model =
        api(
            op("zeta", "GET", "/z", "store", List.of(), null, null, List.of()),
            op("beta", "GET", "/b", "pets", List.of(), null, null, List.of()),
            op("alpha", "GET", "/a", "pets", List.of(), null, null, List.of()));
    List<String> paths =
        generator.generate(model, ctx()).stream().map(GeneratedFile::path).toList();
    assertThat(paths.indexOf(ROOT + "models.go"))
        .isLessThan(paths.indexOf(ROOT + "store_service.go"));
    assertThat(paths.indexOf(ROOT + "store_service.go"))
        .isLessThan(paths.indexOf(ROOT + "pets_service.go"));
    String pets = service(model, "pets_service.go");
    assertThat(pets.indexOf("func (s *PetsService) Alpha("))
        .isLessThan(pets.indexOf("func (s *PetsService) Beta("));
  }

  @Test
  void methodWithoutSummaryHasAFallbackDoc() {
    ApiModel model =
        api(
            op(
                "lookup",
                "GET",
                "/items/{type}",
                "things",
                List.of(path("type", string())),
                null,
                null,
                List.of()));
    assertThat(service(model, "things_service.go"))
        .contains("// Lookup sends GET /items/{type}.\n");
  }

  @Test
  void numberParametersAreFormattedWithoutAnExponentInEveryLocation() {
    ApiModel model =
        api(
            op(
                "scale",
                "GET",
                "/scale/{ratio}",
                "things",
                List.of(
                    path("ratio", number()),
                    query("limit", true, number()),
                    header("X-Ratio", true, number()),
                    cookie("weight", true, number()),
                    query("factor", false, number()),
                    cookie("offset", false, number())),
                null,
                null,
                List.of()));
    assertThat(service(model, "things_service.go"))
        .contains(
            "url.PathEscape(formatValue(ratio))",
            "q.Set(\"limit\", formatValue(limit))",
            "h.Set(\"X-Ratio\", formatValue(xRatio))",
            "c = append(c, &http.Cookie{Name: \"weight\", Value: formatValue(weight)})",
            "q.Set(\"factor\", formatValue(*opts.Factor))",
            "c = append(c, &http.Cookie{Name: \"offset\", Value: formatValue(*opts.Offset)})")
        .doesNotContain("fmt.Sprint(");
  }

  @Test
  void numberArrayItemsAreFormattedInEveryLocation() {
    ApiModel model =
        api(
            op(
                "series",
                "GET",
                "/series/{ids}",
                "things",
                List.of(
                    path("ids", arrayOf(number())),
                    query("nums", true, arrayOf(number())),
                    header("X-Nums", true, arrayOf(number())),
                    cookie("cnums", true, arrayOf(number())),
                    query("more", false, arrayOf(number())),
                    header("X-More", false, arrayOf(number())),
                    cookie("coffs", false, arrayOf(number()))),
                null,
                null,
                List.of()));
    assertThat(service(model, "things_service.go"))
        .contains(
            "url.PathEscape(joinValues(ids))",
            "q.Add(\"nums\", formatValue(item))",
            "h.Add(\"X-Nums\", formatValue(item))",
            "c = append(c, &http.Cookie{Name: \"cnums\", Value: joinValues(cnums)})",
            "q.Add(\"more\", formatValue(item))",
            "h.Add(\"X-More\", formatValue(item))",
            "c = append(c, &http.Cookie{Name: \"coffs\", Value: joinValues(opts.Coffs)})");
  }

  @Test
  void numberEnumParametersAreFormattedWithoutAnExponent() {
    Schema ratio = new EnumSchema(PrimitiveType.NUMBER, List.of("0.5", "1000000"), false, null);
    ApiModel model =
        api(
            op(
                "scale",
                "GET",
                "/scale",
                "things",
                List.of(query("ratio", true, ratio), query("step", false, ratio)),
                null,
                null,
                List.of()));
    assertThat(service(model, "things_service.go"))
        .contains(
            "type ScaleRatio float64",
            "ratio ScaleRatio",
            "q.Set(\"ratio\", formatValue(ratio))",
            "q.Set(\"step\", formatValue(*opts.Step))");
  }

  @Test
  void aServiceWhoseOnlyNonStringParametersAreNumbersDoesNotImportFmt() {
    ApiModel model =
        api(
            op(
                "scale",
                "GET",
                "/scale/{ratio}",
                "things",
                List.of(path("ratio", number()), query("limit", true, number())),
                null,
                null,
                List.of()));
    assertThat(service(model, "things_service.go"))
        .doesNotContain("\"fmt\"")
        .contains("\"net/url\"");
  }

  private static ApiModel api(Operation... operations) {
    return api(List.of(operations), Map.of());
  }

  private static ApiModel api(List<Operation> operations, Map<String, Schema> schemas) {
    return new ApiModel(
        new Info("Things", "1.0.0", null, null),
        List.of(),
        Map.of(),
        List.of(),
        operations,
        schemas);
  }

  private static Operation op(
      String id,
      String method,
      String path,
      String tag,
      List<Parameter> params,
      RequestBody body,
      Schema response,
      List<List<String>> security) {
    Map<String, Response> responses =
        response == null
            ? Map.of("204", new Response("204", "none", null))
            : Map.of("200", new Response("200", "ok", response));
    List<String> flat = security.stream().flatMap(List::stream).distinct().toList();
    return new Operation(
        id, false, method, path, tag, null, null, params, body, responses, flat, false, security);
  }

  private static Parameter path(String name, Schema schema) {
    return new Parameter(name, ParamLocation.PATH, true, schema, null);
  }

  private static Parameter query(String name, boolean required, Schema schema) {
    return new Parameter(name, ParamLocation.QUERY, required, schema, null);
  }

  private static Parameter header(String name, boolean required, Schema schema) {
    return new Parameter(name, ParamLocation.HEADER, required, schema, null);
  }

  private static Parameter cookie(String name, boolean required, Schema schema) {
    return new Parameter(name, ParamLocation.COOKIE, required, schema, null);
  }

  /** A map that keeps the order of the given key and schema pairs. */
  private static Map<String, Schema> ordered(Object... pairs) {
    Map<String, Schema> out = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      out.put((String) pairs[i], (Schema) pairs[i + 1]);
    }
    return out;
  }

  private static ObjectSchema object(Map<String, Schema> properties, String... required) {
    return new ObjectSchema(properties, Set.of(required), null, false, null);
  }

  private static PrimitiveSchema string() {
    return new PrimitiveSchema(PrimitiveType.STRING, null, false, null);
  }

  private static PrimitiveSchema number() {
    return new PrimitiveSchema(PrimitiveType.NUMBER, null, false, null);
  }

  private static PrimitiveSchema integer() {
    return new PrimitiveSchema(PrimitiveType.INTEGER, null, false, null);
  }

  private static ArraySchema arrayOf(Schema items) {
    return new ArraySchema(items, false, null);
  }

  private static RefSchema ref(String name) {
    return new RefSchema(name, false, null);
  }

  private String service(ApiModel model, String file) {
    return content(model, ROOT + file);
  }

  private String content(ApiModel model, String path) {
    return generator.generate(model, ctx()).stream()
        .filter(f -> f.path().equals(path))
        .findFirst()
        .orElseThrow()
        .content();
  }

  private static GeneratorContext ctx() {
    return new GeneratorContext(
        ".emitkit/",
        "1.0.0",
        new PackageNames(null, "things", null, null, null, MODULE, null, null, null),
        List.of("go"),
        Optional.empty());
  }
}
