package dev.emitkit.spec.model;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

public record RequestBody(
    boolean required, String contentType, Schema schema, @Nullable Object example) {

  public RequestBody {
    Objects.requireNonNull(contentType, "contentType");
    Objects.requireNonNull(schema, "schema");
    example = ExampleValues.freeze(example);
  }

  public RequestBody(boolean required, String contentType, Schema schema) {
    this(required, contentType, schema, null);
  }
}
