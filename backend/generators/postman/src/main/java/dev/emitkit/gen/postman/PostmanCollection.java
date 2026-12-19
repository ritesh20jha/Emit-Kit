package dev.emitkit.gen.postman;

import dev.emitkit.gen.core.ExampleSynthesizer;
import dev.emitkit.gen.core.Json;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.naming.Language;
import dev.emitkit.spec.naming.NameStrategy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Builds the Postman value trees: the collection, with a folder per tag and one request per
 * operation, and the environment. Maps and lists keep their insertion order, so the JSON written
 * from them is byte-stable.
 */
final class PostmanCollection {

  static final String SCHEMA_V21 =
      "https://schema.getpostman.com/json/collection/v2.1.0/collection.json";

  private static final String BASE_URL_VARIABLE = "{{baseUrl}}";
  private static final String DEFAULT_BASE_URL = "http://localhost";
  private static final String FORM_URLENCODED = "application/x-www-form-urlencoded";
  private static final String MULTIPART_FORM_DATA = "multipart/form-data";

  /** Header names OpenAPI 3 says are ignored as parameters: they are set by the request itself. */
  private static final Set<String> IGNORED_HEADERS =
      Set.of("accept", "content-type", "authorization");

  /** Environment ids use the kebab-case title. */
  private static final NameStrategy SLUGS = NameStrategy.forLanguage(Language.TYPESCRIPT);

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]+)\\}");

  private final ExampleSynthesizer synth;
  private final PostmanAuth auth;

  PostmanCollection(ExampleSynthesizer synth, PostmanAuth auth) {
    this.synth = synth;
    this.auth = auth;
  }

  /** The collection: its info, then a folder for each tag that has operations. */
  Map<String, Object> collection(ApiModel model) {
    var info = new LinkedHashMap<String, Object>();
    info.put("name", model.info().title());
    @Nullable String description = model.info().description();
    if (description != null && !description.isBlank()) {
      info.put("description", description);
    }
    info.put("schema", SCHEMA_V21);

    var folders = new ArrayList<Object>();
    tagGroups(model)
        .forEach((tag, ops) -> {
          if (!ops.isEmpty()) {
            folders.add(folder(tag, ops));
          }
        });
    return object("info", info, "item", folders);
  }

  /**
   * The environment: its id and name, then the base URL, then one secret per scheme variable. The
   * id is {@code emitkit-} and the kebab-case title. A title with no letters or digits gives {@code
   * emitkit-value}, the word the slug strategy falls back to, so the slug is never empty.
   */
  Map<String, Object> environment(ApiModel model) {
    String id = "emitkit-" + SLUGS.file(model.info().title());
    var values = new ArrayList<Object>();
    values.add(
        object("key", "baseUrl", "value", baseUrl(model), "type", "default", "enabled", true));
    values.addAll(auth.environmentValues());
    return object(
        "id",
        id,
        "name",
        model.info().title() + " (EmitKit)",
        "values",
        values,
        "_postman_variable_scope",
        "environment");
  }

  /**
   * The first server's URL without trailing slashes. A URL containing {@code ://} is kept as it is,
   * templated hosts included. A relative URL such as {@code /api/v3} is taken against {@code
   * http://localhost}. With no server, or a first one that is only {@code /}, it is {@code
   * http://localhost}.
   */
  static String baseUrl(ApiModel model) {
    if (model.servers().isEmpty()) {
      return DEFAULT_BASE_URL;
    }
    String url = model.servers().getFirst().url().replaceAll("/+$", "");
    if (url.contains("://")) {
      return url;
    }
    String path = url.isEmpty() || url.startsWith("/") ? url : "/" + url;
    return DEFAULT_BASE_URL + path;
  }

  /** Operations by tag: declared tags first, then undeclared tags in first-seen order. */
  private static Map<String, List<Operation>> tagGroups(ApiModel model) {
    Map<String, List<Operation>> byTag = new LinkedHashMap<>();
    model.tags().forEach(tag -> byTag.putIfAbsent(tag.name(), new ArrayList<>()));
    for (Operation op : model.operations()) {
      byTag.computeIfAbsent(op.tag(), name -> new ArrayList<>()).add(op);
    }
    return byTag;
  }

  private Map<String, Object> folder(String tag, List<Operation> ops) {
    var items = new ArrayList<Object>();
    for (Operation op : ops) {
      items.add(object("name", requestName(op), "request", request(op)));
    }
    return object("name", tag, "item", items);
  }

  /** The summary when it is not blank, else the operation id. */
  private static String requestName(Operation op) {
    @Nullable String summary = op.summary();
    return summary != null && !summary.isBlank() ? summary : op.operationId();
  }

  private Map<String, Object> request(Operation op) {
    @Nullable RequestBody requestBody = op.requestBody();
    var request = new LinkedHashMap<String, Object>();
    request.put("method", op.method().toUpperCase(Locale.ROOT));
    request.put("header", headers(op, requestBody));
    if (requestBody != null) {
      request.put("body", body(op, requestBody));
    }
    request.put("url", url(op));
    request.put("auth", auth.requestAuth(op));
    return request;
  }

  /**
   * Header parameters in order, then the further api keys sent in headers, then one Cookie header
   * holding the required cookie parameters and the api keys sent in cookies, then the Content-Type
   * of the body. Optional header parameters are disabled. Accept, Content-Type and Authorization
   * parameters are ignored, and so is any parameter an api key the request sends stands in for.
   */
  private List<Object> headers(Operation op, @Nullable RequestBody body) {
    var headers = new ArrayList<Object>();
    for (Parameter param : params(op, ParamLocation.HEADER)) {
      if (IGNORED_HEADERS.contains(param.name().toLowerCase(Locale.ROOT))
          || auth.sendsApiKey(op, ParamLocation.HEADER, param.name())) {
        continue;
      }
      headers.add(entry(param.name(), sampleValue(param), param.required()));
    }
    for (PostmanAuth.ApiKey key : auth.extraApiKeys(op, ParamLocation.HEADER)) {
      headers.add(entry(key.name(), key.value(), true));
    }
    var cookies = new ArrayList<String>();
    for (Parameter param : params(op, ParamLocation.COOKIE)) {
      if (param.required() && !auth.sendsApiKey(op, ParamLocation.COOKIE, param.name())) {
        cookies.add(param.name() + "=" + sampleValue(param));
      }
    }
    cookies.addAll(auth.cookieEntries(op));
    if (!cookies.isEmpty()) {
      headers.add(object("key", "Cookie", "value", String.join("; ", cookies)));
    }
    if (body != null) {
      headers.add(object("key", "Content-Type", "value", body.contentType()));
    }
    return headers;
  }

  /** The URL: the path with {@code :name} variables, and the query parameters. */
  private Map<String, Object> url(Operation op) {
    List<String> segments = segments(op.path());
    String path = segments.isEmpty() ? "/" : "/" + String.join("/", segments);

    var query = new ArrayList<Object>();
    var enabledQuery = new ArrayList<String>();
    for (Parameter param : params(op, ParamLocation.QUERY)) {
      if (auth.sendsApiKey(op, ParamLocation.QUERY, param.name())) {
        continue;
      }
      String value = sampleValue(param);
      query.add(entry(param.name(), value, param.required()));
      if (param.required()) {
        enabledQuery.add(param.name() + "=" + value);
      }
    }
    for (PostmanAuth.ApiKey key : auth.extraApiKeys(op, ParamLocation.QUERY)) {
      query.add(entry(key.name(), key.value(), true));
      enabledQuery.add(key.name() + "=" + key.value());
    }
    String raw = BASE_URL_VARIABLE + path;
    if (!enabledQuery.isEmpty()) {
      raw += "?" + String.join("&", enabledQuery);
    }

    var url = object("raw", raw, "host", List.of(BASE_URL_VARIABLE), "path", segments);
    var variables = new ArrayList<Object>();
    for (Parameter param : params(op, ParamLocation.PATH)) {
      variables.add(object("key", param.name(), "value", sampleValue(param)));
    }
    if (!variables.isEmpty()) {
      url.put("variable", variables);
    }
    if (!query.isEmpty()) {
      url.put("query", query);
    }
    return url;
  }

  /**
   * The body by content type: JSON as raw text, form types as key/value lists, and anything else as
   * raw text.
   */
  private Map<String, Object> body(Operation op, RequestBody body) {
    Object example = synth.requestExample(op).orElse(null);
    String mediaType = mediaType(body.contentType());
    if (isJson(mediaType)) {
      return object(
          "mode", "raw",
          "raw", ExampleSynthesizer.toJson(example),
          "options", object("raw", object("language", "json")));
    }
    if (mediaType.equals(FORM_URLENCODED)) {
      return object("mode", "urlencoded", "urlencoded", fields(example, false));
    }
    if (mediaType.equals(MULTIPART_FORM_DATA)) {
      return object("mode", "formdata", "formdata", fields(example, true));
    }
    return object("mode", "raw", "raw", rawText(example));
  }

  /** A key/value entry, disabled when it is not enabled. Its keys are key, value, then disabled. */
  private static Map<String, Object> entry(String key, String value, boolean enabled) {
    return enabled
        ? object("key", key, "value", value)
        : object("key", key, "value", value, "disabled", true);
  }

  /** The top-level entries of an object example as key/value pairs; none for other examples. */
  private List<Object> fields(@Nullable Object example, boolean formData) {
    var fields = new ArrayList<Object>();
    if (example instanceof Map<?, ?> map) {
      map.forEach((key, value) -> {
        if (formData) {
          fields.add(object("key", String.valueOf(key), "value", asText(value), "type", "text"));
        } else {
          fields.add(object("key", String.valueOf(key), "value", asText(value)));
        }
      });
    }
    return fields;
  }

  /** A string example as it is; any other example as JSON. */
  private static String rawText(@Nullable Object example) {
    return example instanceof String text ? text : Json.write(example);
  }

  private String sampleValue(Parameter param) {
    @Nullable Object example = param.example();
    return asText(example != null ? example : synth.synthesize(param.schema()));
  }

  /**
   * A value as the text a request carries: a string, number or boolean as written, the first item
   * of an array, and empty for anything else.
   */
  static String asText(@Nullable Object value) {
    return switch (value) {
      case null -> "";
      case String text -> text;
      case Number number -> String.valueOf(number);
      case Boolean flag -> String.valueOf(flag);
      case List<?> list -> list.isEmpty() ? "" : asText(list.getFirst());
      default -> "";
    };
  }

  /**
   * The path without its leading slash, with each {@code {name}} written as {@code :name}. The root
   * path has no segments.
   */
  static List<String> segments(String path) {
    String trimmed = path.startsWith("/") ? path.substring(1) : path;
    var segments = new ArrayList<String>();
    if (!trimmed.isEmpty()) {
      for (String segment : trimmed.split("/", -1)) {
        segments.add(PLACEHOLDER.matcher(segment).replaceAll(":$1"));
      }
    }
    return segments;
  }

  private static List<Parameter> params(Operation op, ParamLocation location) {
    return op.parameters().stream().filter(param -> param.in() == location).toList();
  }

  /** The media type without its parameters, lower-cased: {@code text/plain; charset=utf-8}. */
  private static String mediaType(String contentType) {
    return contentType.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
  }

  private static boolean isJson(String mediaType) {
    return mediaType.equals("application/json") || mediaType.endsWith("+json");
  }

  /** A map of the given keys and values, in the order given. Keys are strings. */
  static LinkedHashMap<String, Object> object(Object... keysAndValues) {
    var out = new LinkedHashMap<String, Object>();
    for (int i = 0; i < keysAndValues.length; i += 2) {
      out.put((String) keysAndValues[i], keysAndValues[i + 1]);
    }
    return out;
  }
}
