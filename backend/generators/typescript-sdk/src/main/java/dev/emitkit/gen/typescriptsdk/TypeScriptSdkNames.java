package dev.emitkit.gen.typescriptsdk;

import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import java.util.ArrayList;
import java.util.List;

/**
 * Public facade exposing the exact class, package, resource and method names that {@link
 * TypeScriptSdkGenerator} emits, for dependent generators such as React Query hooks.
 */
public final class TypeScriptSdkNames {

  private TypeScriptSdkNames() {}

  /** One resource exposed on the generated client, with its methods in model order. */
  public record SdkResource(
      String file, String member, List<String> tags, List<SdkMethod> methods) {
    public SdkResource {
      tags = List.copyOf(tags);
      methods = List.copyOf(methods);
    }
  }

  /** One operation method as declared on its resource class. */
  public record SdkMethod(Operation operation, String name) {}

  /** The client class name exported from {@code src/client.ts}. */
  public static String clientClass(ApiModel model) {
    return TsClientView.className(model);
  }

  /** The npm package name, scoped when {@code names.npmScope()} is non-empty. */
  public static String sdkPackageName(PackageNames names) {
    String scope = names.npmScope();
    return scope == null || scope.isEmpty() ? names.npmName() : "@" + scope + "/" + names.npmName();
  }

  /** The SDK resources in tag model order, each paired with its exact method names. */
  public static List<SdkResource> resources(ApiModel model) {
    List<TsResources.Group> groups = TsResources.groups(model);
    List<SdkResource> out = new ArrayList<>(groups.size());
    for (TsResources.Group group : groups) {
      List<String> methodNames = TsResources.methodNames(group);
      List<SdkMethod> methods = new ArrayList<>(methodNames.size());
      for (int i = 0; i < methodNames.size(); i++) {
        methods.add(new SdkMethod(group.operations().get(i), methodNames.get(i)));
      }
      out.add(new SdkResource(group.file(), group.member(), group.tagList(), methods));
    }
    return List.copyOf(out);
  }

  /** Renders {@code value} as a double-quoted TypeScript/JSON string literal. */
  public static String literal(String value) {
    return TsClientView.quote(value);
  }
}
