package dev.emitkit.gen.mock;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.Json;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.spec.model.ApiModel;
import java.util.List;

/**
 * Emits a Node (Hono) mock server under {@code {outputDir}mock/}: one route per operation that
 * answers with the operation's example, and a JSON Schema check on each JSON request body. The
 * project has its package metadata, a TypeScript build, a Dockerfile and a README.
 *
 * <p>Output is byte-stable: routes follow the fixed order in {@link MockRoutes}, and no timestamps
 * are written.
 */
public final class MockServerGenerator implements Generator {

  /** The port the server listens on unless {@code PORT} is set. */
  private static final int PORT = 3000;

  /** The Node image both Dockerfile stages run on. */
  private static final String NODE_IMAGE = "node:20.20.2-bookworm-slim";

  @Override
  public GeneratorId id() {
    return GeneratorId.MOCK;
  }

  @Override
  public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
    Templates templates = Templates.forGenerator(templateName(), ctx.templateOverrides());
    View view = View.of(model, ctx);
    String root = mockRoot(ctx.outputDir());
    return List.of(
        rendered(templates, root + "package.json", "package.json", view),
        rendered(templates, root + "tsconfig.json", "tsconfig.json", view),
        rendered(templates, root + "Dockerfile", "Dockerfile", view),
        rendered(templates, root + "README.md", "README.md", view),
        rendered(templates, root + "src/server.ts", "server.ts", view),
        rendered(templates, root + "src/routes.ts", "routes.ts", view),
        rendered(templates, root + "src/validate.ts", "validate.ts", view),
        generated(root + "src/examples.json", MockData.examplesJson(model)),
        generated(root + "src/schemas.json", MockData.schemasJson(model)));
  }

  /** {@code outputDir} with trailing slashes normalised to exactly one, then {@code mock/}. */
  private static String mockRoot(String outputDir) {
    String base = outputDir.replaceAll("/+$", "");
    return (base.isEmpty() ? "" : base + "/") + "mock/";
  }

  private static GeneratedFile rendered(
      Templates templates, String path, String template, View view) {
    return generated(path, templates.render(template, view));
  }

  private static GeneratedFile generated(String path, String content) {
    return new GeneratedFile(path, content, FileKind.GENERATED);
  }

  /**
   * Values rendered by the mock templates. Fields named {@code *Literal} are JSON string literals,
   * which are also valid TypeScript.
   *
   * @param nameLiteral npm package name, {@code <base>-mock} with the scope when there is one
   * @param versionLiteral package version as a string literal
   * @param port the port the server listens on by default
   * @param nodeImage the Node image for the Dockerfile
   * @param title single-line API title for the README heading
   * @param routes the routes in registration order
   */
  record View(
      String nameLiteral,
      String versionLiteral,
      int port,
      String nodeImage,
      String title,
      List<MockRoutes.Route> routes) {

    static View of(ApiModel model, GeneratorContext ctx) {
      PackageNames names = ctx.names();
      String scope = names.npmScope();
      String prefix = scope == null || scope.isEmpty() ? "" : "@" + scope + "/";
      return new View(
          Json.quote(prefix + names.npmName() + "-mock"),
          Json.quote(ctx.version()),
          PORT,
          NODE_IMAGE,
          model.info().title().replaceAll("\\s+", " ").strip(),
          MockRoutes.of(model));
    }
  }
}
