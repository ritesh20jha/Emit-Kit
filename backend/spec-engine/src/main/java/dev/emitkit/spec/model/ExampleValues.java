package dev.emitkit.spec.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Deep, unmodifiable copies of example value trees, so a record's example cannot change later. */
public final class ExampleValues {

  private ExampleValues() {}

  /**
   * {@code value} with every map and list copied into an unmodifiable one. Map keys become strings;
   * order and nulls are kept. Other values are returned as they are.
   */
  public static @Nullable Object freeze(@Nullable Object value) {
    return switch (value) {
      case null -> null;
      case Map<?, ?> map -> {
        var out = new LinkedHashMap<String, Object>();
        map.forEach((k, v) -> out.put(String.valueOf(k), freeze(v)));
        yield Collections.unmodifiableMap(out);
      }
      case List<?> list -> {
        var out = new ArrayList<@Nullable Object>(list.size());
        list.forEach(item -> out.add(freeze(item)));
        yield Collections.unmodifiableList(out);
      }
      default -> value;
    };
  }
}
