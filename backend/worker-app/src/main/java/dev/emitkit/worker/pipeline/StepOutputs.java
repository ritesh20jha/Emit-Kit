package dev.emitkit.worker.pipeline;

import dev.emitkit.domain.StepName;
import java.util.Optional;
import org.springframework.lang.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The step outputs of a run: a JSON object from step name to the output that step saved. */
public final class StepOutputs {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String TEMPLATE_OVERRIDES = "templateOverrides";

  private StepOutputs() {}

  /**
   * Returns {@code json} with {@code output} saved under {@code step}, replacing any earlier one.
   */
  public static String with(String json, StepName step, @Nullable Object output) {
    ObjectNode root = parse(json);
    if (output == null) {
      root.putNull(step.name());
    } else {
      root.set(step.name(), JSON.valueToTree(output));
    }
    return JSON.writeValueAsString(root);
  }

  static String without(String json, StepName... steps) {
    ObjectNode root = parse(json);
    for (StepName step : steps) {
      root.remove(step.name());
    }
    return JSON.writeValueAsString(root);
  }

  /**
   * Returns {@code json} with the template overrides of the FETCH_SPEC output emptied, and the
   * commit and everything else kept. Returns {@code json} itself when FETCH_SPEC is absent, null,
   * not an object, or has no or an empty {@code templateOverrides}, so other outputs stay
   * byte-identical.
   */
  public static String withoutTemplateOverrides(String json) {
    ObjectNode root = parse(json);
    if (!(root.get(StepName.FETCH_SPEC.name()) instanceof ObjectNode fetch)) {
      return json;
    }
    JsonNode overrides = fetch.get(TEMPLATE_OVERRIDES);
    if (overrides == null || !overrides.isObject() || overrides.isEmpty()) {
      return json;
    }
    fetch.putObject(TEMPLATE_OVERRIDES);
    return JSON.writeValueAsString(root);
  }

  /** Whether {@code step} saved an output, even a null one. */
  static boolean has(String json, StepName step) {
    return parse(json).has(step.name());
  }

  /** The output saved under {@code step}, deserialized as {@code type}. Empty if none was saved. */
  public static <T> Optional<T> read(String json, StepName step, Class<T> type) {
    JsonNode node = parse(json).get(step.name());
    return node == null ? Optional.empty() : Optional.ofNullable(JSON.treeToValue(node, type));
  }

  private static ObjectNode parse(String json) {
    return (ObjectNode) JSON.readTree(json);
  }
}
