package dev.emitkit.worker.steps;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.domain.OutputKind;
import dev.emitkit.gen.core.GeneratorId;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class GeneratorSelection {

  private static final Map<String, GeneratorId> SDK_LANGUAGES =
      Map.of(
          "typescript", GeneratorId.TS_SDK,
          "python", GeneratorId.PY_SDK,
          "java", GeneratorId.JAVA_SDK,
          "go", GeneratorId.GO_SDK,
          "csharp", GeneratorId.CSHARP_SDK,
          "kotlin", GeneratorId.KOTLIN_SDK);

  private GeneratorSelection() {}

  static List<GeneratorId> select(List<OutputKind> outputs, List<String> sdkLanguages) {
    Set<GeneratorId> selected = EnumSet.noneOf(GeneratorId.class);
    for (OutputKind output : outputs) {
      // A switch expression, not a statement: javac rejects it when an OutputKind has no case.
      selected.addAll(
          switch (output) {
            case SDK -> {
              Set<GeneratorId> sdk = sdkGenerators(sdkLanguages);
              sdk.add(GeneratorId.WORKFLOWS);
              yield sdk;
            }
            case CLI -> Set.of(GeneratorId.CLI);
            case MCP -> Set.of(GeneratorId.MCP);
            case DOCS -> Set.of(GeneratorId.DOCS);
            case POSTMAN -> Set.of(GeneratorId.POSTMAN);
            case MOCK -> Set.of(GeneratorId.MOCK);
            case REACT_QUERY -> Set.of(GeneratorId.REACT_QUERY);
            case DOCS_SITE -> Set.of(GeneratorId.DOCS_SITE);
          });
    }
    return List.copyOf(selected);
  }

  private static Set<GeneratorId> sdkGenerators(List<String> languages) {
    Set<GeneratorId> result = EnumSet.noneOf(GeneratorId.class);
    for (String language : languages) {
      GeneratorId id =
          language == null ? null : SDK_LANGUAGES.get(language.toLowerCase(Locale.ROOT));
      if (id == null) {
        throw new AppException(ErrorCode.GENERATOR_ERROR, "unknown SDK language: " + language);
      }
      result.add(id);
    }
    return result;
  }
}
