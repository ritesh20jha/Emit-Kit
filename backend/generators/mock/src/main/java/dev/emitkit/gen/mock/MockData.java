package dev.emitkit.gen.mock;

import dev.emitkit.gen.core.ExampleSynthesizer;
import dev.emitkit.gen.core.JsonSchemaRenderer;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.RequestBody;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The two data files the server reads. {@code examples.json} holds the status and body each
 * operation answers with. {@code schemas.json} holds the request schema of each operation with a
 * JSON body. Both are value trees in model order, written as JSON; they are data, not templates.
 */
final class MockData {

  /** A response key that is a success status: three digits starting with 2, or {@code 2XX}. */
  private static final Pattern SUCCESS = Pattern.compile("2\\d\\d|2XX");

  /** The status an operation answers with when it has no success response. */
  private static final int DEFAULT_STATUS = 200;

  private MockData() {}

  /**
   * {@code {"<operationId>": {"status": <int>, "body": <example or null>}}}. The status and body
   * come from the first success response in declaration order; a body is the spec's example, else a
   * sample of its schema, else null.
   */
  static String examplesJson(ApiModel model) {
    var synthesizer = new ExampleSynthesizer(model.schemas());
    Map<String, Object> examples = new LinkedHashMap<>();
    for (Operation op : model.operations()) {
      Optional<String> key = successKey(op);
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("status", key.map(MockData::statusOf).orElse(DEFAULT_STATUS));
      entry.put("body", key.flatMap(k -> synthesizer.responseExample(op, k)).orElse(null));
      examples.put(op.operationId(), entry);
    }
    return ExampleSynthesizer.toJson(examples);
  }

  /**
   * {@code {"<operationId>": {"required": <bool>, "schema": <JSON Schema>}}}, for each operation
   * whose request body is JSON.
   */
  static String schemasJson(ApiModel model) {
    var renderer = new JsonSchemaRenderer(model.schemas());
    Map<String, Object> schemas = new LinkedHashMap<>();
    for (Operation op : model.operations()) {
      RequestBody body = op.requestBody();
      if (body != null && isJson(body.contentType())) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("required", body.required());
        entry.put("schema", renderer.render(body.schema(), null));
        schemas.put(op.operationId(), entry);
      }
    }
    return ExampleSynthesizer.toJson(schemas);
  }

  /** The first response key, in declaration order, that is a success status. */
  private static Optional<String> successKey(Operation op) {
    return op.responses().keySet().stream().filter(k -> SUCCESS.matcher(k).matches()).findFirst();
  }

  private static int statusOf(String key) {
    return key.equals("2XX") ? DEFAULT_STATUS : Integer.parseInt(key);
  }

  /**
   * Whether a content type is JSON: {@code application/json} or a {@code +json} subtype. Parameters
   * such as {@code charset} are ignored, and case is not significant.
   */
  private static boolean isJson(String contentType) {
    String media = contentType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    return media.equals("application/json") || media.endsWith("+json");
  }
}
