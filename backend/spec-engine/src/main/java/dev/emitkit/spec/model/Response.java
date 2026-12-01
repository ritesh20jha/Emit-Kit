package dev.emitkit.spec.model;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

public record Response(
    String status,
    @Nullable String description,
    @Nullable Schema schema,
    @Nullable Object example) {

  public Response {
    Objects.requireNonNull(status, "status");
    example = ExampleValues.freeze(example);
  }

  public Response(String status, @Nullable String description, @Nullable Schema schema) {
    this(status, description, schema, null);
  }
}
