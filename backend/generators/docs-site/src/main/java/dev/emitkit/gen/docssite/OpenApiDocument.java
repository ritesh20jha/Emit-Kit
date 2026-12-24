package dev.emitkit.gen.docssite;

import dev.emitkit.gen.core.ExampleSynthesizer;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.JsonSchemaRenderer;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import dev.emitkit.spec.model.SecurityScheme;
import dev.emitkit.spec.model.Server;
import dev.emitkit.spec.model.Tag;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Builds the OpenAPI 3.1 value tree for a model. A reference to a named schema stays a {@code $ref}
 * wherever it appears, nested or top-level. Maps keep insertion order, so the JSON written from the
 * tree is byte-stable. Null values are left out rather than written as {@code null}.
 */
final class OpenApiDocument {

  private final ApiModel model;
  private final ExampleSynthesizer examples;
  private final JsonSchemaRenderer renderer;

  private OpenApiDocument(ApiModel model) {
    this.model = model;
    this.examples = new ExampleSynthesizer(model.schemas());
    this.renderer = JsonSchemaRenderer.referencing(model.schemas(), "#/components/schemas/");
  }

  static Map<String, Object> of(ApiModel model, GeneratorContext ctx) {
    return new OpenApiDocument(model).document(ctx.version());
  }

  private Map<String, Object> document(String version) {
    var doc = new LinkedHashMap<String, Object>();
    doc.put("openapi", "3.1.0");
    var info = new LinkedHashMap<String, Object>();
    info.put("title", model.info().title());
    info.put("version", version);
    put(info, "description", model.info().description());
    if (model.info().contactEmail() != null) {
      var contact = new LinkedHashMap<String, Object>();
      contact.put("email", model.info().contactEmail());
      info.put("contact", contact);
    }
    doc.put("info", info);
    doc.put("servers", servers());
    if (!model.tags().isEmpty()) {
      doc.put("tags", tags());
    }
    doc.put("paths", paths());
    doc.put("components", components());
    return doc;
  }

  private List<Object> servers() {
    var out = new ArrayList<Object>();
    for (Server server : model.servers()) {
      var entry = new LinkedHashMap<String, Object>();
      entry.put("url", server.url());
      put(entry, "description", server.description());
      out.add(entry);
    }
    return out;
  }

  /** One entry per model tag, in model order. */
  private List<Object> tags() {
    var out = new ArrayList<Object>();
    for (Tag tag : model.tags()) {
      var entry = new LinkedHashMap<String, Object>();
      entry.put("name", tag.name());
      put(entry, "description", tag.description());
      out.add(entry);
    }
    return out;
  }

  /** One entry per path in model order, each holding its operations by lower-case method. */
  private Map<String, Object> paths() {
    Map<String, Map<String, Object>> byPath = new LinkedHashMap<>();
    for (Operation op : model.operations()) {
      byPath
          .computeIfAbsent(op.path(), path -> new LinkedHashMap<>())
          .put(op.method().toLowerCase(Locale.ROOT), operation(op));
    }
    return new LinkedHashMap<>(byPath);
  }

  private Map<String, Object> operation(Operation op) {
    var out = new LinkedHashMap<String, Object>();
    out.put("operationId", op.operationId());
    out.put("tags", List.of(op.tag()));
    put(out, "summary", op.summary());
    put(out, "description", op.description());
    if (op.deprecated()) {
      out.put("deprecated", true);
    }
    out.put("parameters", parameters(op));
    @Nullable RequestBody body = op.requestBody();
    if (body != null) {
      out.put("requestBody", requestBody(op, body));
    }
    out.put("responses", responses(op));
    if (!op.securityRequirements().isEmpty()) {
      out.put("security", security(op));
    }
    return out;
  }

  private List<Object> parameters(Operation op) {
    var out = new ArrayList<Object>();
    for (Parameter p : op.parameters()) {
      var param = new LinkedHashMap<String, Object>();
      param.put("name", p.name());
      param.put("in", p.in().name().toLowerCase(Locale.ROOT));
      param.put("required", p.required());
      put(param, "description", p.description());
      param.put("schema", renderer.render(p.schema(), null));
      put(param, "example", p.example() != null ? p.example() : examples.synthesize(p.schema()));
      out.add(param);
    }
    return out;
  }

  private Map<String, Object> requestBody(Operation op, RequestBody body) {
    var media = new LinkedHashMap<String, Object>();
    media.put("schema", renderer.render(body.schema(), null));
    put(media, "example", examples.requestExample(op).orElse(null));
    var content = new LinkedHashMap<String, Object>();
    content.put(body.contentType(), media);
    var out = new LinkedHashMap<String, Object>();
    out.put("required", body.required());
    out.put("content", content);
    return out;
  }

  private Map<String, Object> responses(Operation op) {
    var out = new LinkedHashMap<String, Object>();
    op.responses().forEach((status, response) -> out.put(status, response(op, status, response)));
    return out;
  }

  private Map<String, Object> response(Operation op, String status, Response response) {
    var out = new LinkedHashMap<String, Object>();
    out.put("description", response.description() == null ? "" : response.description());
    @Nullable Schema schema = response.schema();
    if (schema != null) {
      var media = new LinkedHashMap<String, Object>();
      media.put("schema", renderer.render(schema, null));
      put(media, "example", examples.responseExample(op, status).orElse(null));
      var content = new LinkedHashMap<String, Object>();
      content.put("application/json", media);
      out.put("content", content);
    }
    return out;
  }

  /** One object per alternative; an empty alternative is {@code {}}. */
  private List<Object> security(Operation op) {
    var out = new ArrayList<Object>();
    for (List<String> alternative : op.securityRequirements()) {
      var requirement = new LinkedHashMap<String, Object>();
      for (String scheme : alternative) {
        requirement.put(scheme, List.of());
      }
      out.add(requirement);
    }
    return out;
  }

  private Map<String, Object> components() {
    var schemas = new LinkedHashMap<String, Object>();
    model.schemas().forEach((name, schema) -> schemas.put(name, renderer.render(schema, null)));
    var securitySchemes = new LinkedHashMap<String, Object>();
    model
        .securitySchemes()
        .forEach((name, scheme) -> securitySchemes.put(name, securityScheme(scheme)));
    var out = new LinkedHashMap<String, Object>();
    out.put("schemas", schemas);
    out.put("securitySchemes", securitySchemes);
    return out;
  }

  /**
   * The OpenAPI form of a scheme. The model keeps no OAuth2 flows or OpenID Connect discovery URL,
   * so both are written as a bearer token, since a valid {@code oauth2} object cannot be built.
   */
  private static Map<String, Object> securityScheme(SecurityScheme scheme) {
    var out = new LinkedHashMap<String, Object>();
    switch (scheme.kind()) {
      case API_KEY -> {
        out.put("type", "apiKey");
        put(out, "in", scheme.in());
        put(out, "name", scheme.paramName());
      }
      case HTTP -> {
        out.put("type", "http");
        put(out, "scheme", scheme.scheme());
      }
      case OAUTH2, OPENID_CONNECT -> {
        out.put("type", "http");
        out.put("scheme", "bearer");
      }
    }
    return out;
  }

  /** Puts {@code value} under {@code key} unless it is null. */
  private static void put(Map<String, Object> out, String key, @Nullable Object value) {
    if (value != null) {
      out.put(key, value);
    }
  }
}
