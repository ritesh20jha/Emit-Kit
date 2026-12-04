package dev.emitkit.gen.core;

import dev.emitkit.spec.model.ApiModel;
import java.util.List;
import java.util.Locale;

/** A pure function from an API model and context to the files it emits. Performs no I/O. */
public interface Generator {

  GeneratorId id();

  List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx);

  /**
   * The folder name under templates/ and under .emitkit/templates/. Default: the id in lower case
   * with '_' replaced by '-' (CSHARP_SDK → "csharp-sdk"). TS_SDK and PY_SDK override it.
   */
  default String templateName() {
    return id().name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  /** The contract version the built-in templates implement. Default 1. */
  default int templateContractVersion() {
    return 1;
  }
}
