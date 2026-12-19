package dev.emitkit.gen.reactquery;

import dev.emitkit.gen.core.FileKind;
import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.Generator;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.GeneratorId;
import dev.emitkit.gen.core.Templates;
import dev.emitkit.gen.typescriptsdk.TypeScriptSdkNames;
import dev.emitkit.gen.typescriptsdk.TypeScriptSdkNames.SdkMethod;
import dev.emitkit.gen.typescriptsdk.TypeScriptSdkNames.SdkResource;
import dev.emitkit.spec.model.ApiModel;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Emits a {@code @tanstack/react-query} package under {@code
 * {outputDir}sdk/typescript-react-query/} on top of the generated TypeScript SDK, reusing the exact
 * client, resource and method names from {@link TypeScriptSdkNames}.
 *
 * <p>Output is byte-stable: collections keep model order and no timestamps are written.
 */
public final class ReactQueryGenerator implements Generator {

  static final String REACT_QUERY_VERSION = "5.62.7";

  @Override
  public GeneratorId id() {
    return GeneratorId.REACT_QUERY;
  }

  @Override
  public List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx) {
    Templates templates = Templates.forGenerator(templateName(), ctx.templateOverrides());
    String root = packageRoot(ctx.outputDir());
    String clientClass = TypeScriptSdkNames.clientClass(model);
    String sdkPackage = TypeScriptSdkNames.sdkPackageName(ctx.names());
    String sdkPackageLiteral = TypeScriptSdkNames.literal(sdkPackage);
    String packageName = sdkPackage + "-react-query";
    String nameLiteral = TypeScriptSdkNames.literal(packageName);
    String versionLiteral = TypeScriptSdkNames.literal(ctx.version());
    String reactQueryVersionLiteral = TypeScriptSdkNames.literal(REACT_QUERY_VERSION);

    List<ResourceView> resources = buildResources(TypeScriptSdkNames.resources(model));

    List<GeneratedFile> files = new ArrayList<>();
    files.add(
        generated(
            root + "package.json",
            templates.render(
                "package.json",
                Map.of(
                    "nameLiteral", nameLiteral,
                    "versionLiteral", versionLiteral,
                    "sdkPackageLiteral", sdkPackageLiteral,
                    "reactQueryVersionLiteral", reactQueryVersionLiteral))));
    files.add(generated(root + "tsconfig.json", templates.render("tsconfig.json", Map.of())));
    files.add(
        generated(
            root + "README.md",
            templates.render(
                "README.md", Map.of("packageName", packageName, "sdkPackage", sdkPackage))));
    files.add(
        generated(
            root + "src/keys.ts",
            templates.render(
                "keys.ts",
                new KeysView(clientClass, sdkPackageLiteral, !resources.isEmpty(), resources))));
    for (ResourceView resource : resources) {
      files.add(
          generated(
              root + "src/hooks/" + resource.file() + ".ts",
              templates.render(
                  "hooks.ts",
                  new HooksView(
                      clientClass,
                      sdkPackageLiteral,
                      resource.member(),
                      resource.memberLiteral(),
                      resource.memberPascal(),
                      resource.tagLiteral(),
                      resource.methods(),
                      resource.hasQueries(),
                      resource.hasMutations(),
                      clientClass.equals("QueryClient")))));
    }
    files.add(
        generated(
            root + "src/index.ts",
            templates.render(
                "index.ts", Map.of("files", resources.stream().map(ResourceView::file).toList()))));
    return List.copyOf(files);
  }

  private static List<ResourceView> buildResources(List<SdkResource> sdkResources) {
    Set<String> usedHookNames = new HashSet<>();
    List<ResourceView> out = new ArrayList<>(sdkResources.size());
    for (SdkResource resource : sdkResources) {
      boolean hasQueries = false;
      boolean hasMutations = false;
      Set<String> takenKeys = new HashSet<>(Set.of("all"));
      resource.methods().forEach(method -> takenKeys.add(method.name()));
      List<MethodView> methods = new ArrayList<>(resource.methods().size());
      for (SdkMethod method : resource.methods()) {
        boolean isQuery = "GET".equalsIgnoreCase(method.operation().method());
        if (isQuery) {
          hasQueries = true;
        } else {
          hasMutations = true;
        }
        String hookName = uniqueHookName(method.name(), isQuery, usedHookNames);
        methods.add(
            new MethodView(
                method.name(),
                TypeScriptSdkNames.literal(method.name()),
                keyName(method.name(), takenKeys),
                hookName,
                isQuery));
      }
      String firstTag = resource.tags().get(0);
      out.add(
          new ResourceView(
              resource.file(),
              resource.member(),
              TypeScriptSdkNames.literal(resource.member()),
              upperFirst(resource.member()),
              TypeScriptSdkNames.literal(firstTag),
              List.copyOf(methods),
              hasQueries,
              hasMutations));
    }
    return List.copyOf(out);
  }

  private static String uniqueHookName(String methodName, boolean isQuery, Set<String> used) {
    String suffix = isQuery ? "Query" : "Mutation";
    String op = upperFirst(methodName);
    String candidate = "use" + op + suffix;
    for (int n = 2; !used.add(candidate); n++) {
      candidate = "use" + op + n + suffix;
    }
    return candidate;
  }

  /**
   * The method's entry in the key factory: its own name, except that a method named {@code all}
   * cannot replace the factory's {@code all} key and takes the next free {@code all2}, {@code
   * all3}, ...
   */
  private static String keyName(String methodName, Set<String> taken) {
    if (!methodName.equals("all")) {
      return methodName;
    }
    String candidate = "all2";
    for (int n = 3; !taken.add(candidate); n++) {
      candidate = "all" + n;
    }
    return candidate;
  }

  private static String upperFirst(String value) {
    return value.isEmpty() ? value : Character.toUpperCase(value.charAt(0)) + value.substring(1);
  }

  private static GeneratedFile generated(String path, String content) {
    return new GeneratedFile(path, content, FileKind.GENERATED);
  }

  /**
   * {@code outputDir} with any trailing slashes normalised to exactly one, then {@code
   * sdk/typescript-react-query/}.
   */
  private static String packageRoot(String outputDir) {
    String base = outputDir.replaceAll("/+$", "");
    return (base.isEmpty() ? "" : base + "/") + "sdk/typescript-react-query/";
  }

  private record KeysView(
      String clientClass,
      String sdkPackageLiteral,
      boolean hasResources,
      List<ResourceView> resources) {}

  private record HooksView(
      String clientClass,
      String sdkPackageLiteral,
      String member,
      String memberLiteral,
      String memberPascal,
      String tagLiteral,
      List<MethodView> methods,
      boolean hasQueries,
      boolean hasMutations,
      boolean aliasQueryClient) {}

  private record ResourceView(
      String file,
      String member,
      String memberLiteral,
      String memberPascal,
      String tagLiteral,
      List<MethodView> methods,
      boolean hasQueries,
      boolean hasMutations) {}

  private record MethodView(
      String name, String nameLiteral, String keyName, String hookName, boolean isQuery) {}
}
