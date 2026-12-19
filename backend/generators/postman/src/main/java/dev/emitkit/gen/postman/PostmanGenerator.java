package dev.emitkit.gen.postman;

import dev.emitkit.gen.core.ExampleSynthesizer;
import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.spec.model.ApiModel;
import java.util.List;
import java.util.Map;

/**
 * Emits a Postman v2.1 collection and a Postman environment under {@code {outputDir}postman/}.
 * Output is byte-stable.
 */
public final class PostmanGenerator implements Generator {

  @Override
  public GeneratorId id() {
    return GeneratorId.POSTMAN;
  }

  @Override
  public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
    String root = postmanRoot(ctx.outputDir());
    var postman =
        new PostmanCollection(new ExampleSynthesizer(model.schemas()), new PostmanAuth(model));
    return List.of(
        generated(root + "collection.json", postman.collection(model)),
        generated(root + "environment.json", postman.environment(model)));
  }

  /** {@code outputDir} with trailing slashes normalised to exactly one, then {@code postman/}. */
  static String postmanRoot(String outputDir) {
    String base = outputDir.replaceAll("/+$", "");
    return (base.isEmpty() ? "" : base + "/") + "postman/";
  }

  private static GeneratedFile generated(String path, Map<String, Object> tree) {
    return new GeneratedFile(path, ExampleSynthesizer.toJson(tree), FileKind.GENERATED);
  }
}
