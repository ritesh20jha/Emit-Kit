package dev.emitkit.gen.mock;

import dev.emitkit.gen.core.Json;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The routes the server registers, in registration order. Hono matches routes in the order they are
 * registered, so a route with a literal segment must come before a route with a parameter at the
 * same position: {@code /pets/search} is registered before {@code /pets/{petId}} whatever the
 * model's order.
 *
 * <p>Each path has a kind vector with one entry per non-empty segment: 0 for a literal segment, 1
 * for a segment holding a {@code {name}} placeholder. Routes are sorted by their vectors, compared
 * element by element, with a shorter vector first when one is a prefix of the other. Operations
 * with equal vectors keep model order. The sort is stable, so the output is byte-stable.
 */
final class MockRoutes {

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]+)}");

  /**
   * One route: the HTTP method, the path with {@code :name} parameters, and the operation it
   * answers.
   */
  record Route(String method, String path, String operationId) {

    String methodLiteral() {
      return Json.quote(method);
    }

    String pathLiteral() {
      return Json.quote(path);
    }

    String idLiteral() {
      return Json.quote(operationId);
    }
  }

  private MockRoutes() {}

  /** One route per operation, in registration order. */
  static List<Route> of(ApiModel model) {
    List<Operation> operations = new ArrayList<>(model.operations());
    operations.sort(
        Comparator.comparing((Operation op) -> segmentKinds(op.path()), MockRoutes::compareKinds));
    return operations.stream()
        .map(op -> new Route(op.method(), rewrite(op.path()), op.operationId()))
        .toList();
  }

  /** {@code {name}} becomes {@code :name}, the parameter syntax Hono uses. */
  private static String rewrite(String path) {
    return PLACEHOLDER.matcher(path).replaceAll(":$1");
  }

  private static List<Integer> segmentKinds(String path) {
    List<Integer> kinds = new ArrayList<>();
    for (String segment : path.split("/")) {
      if (!segment.isEmpty()) {
        kinds.add(PLACEHOLDER.matcher(segment).find() ? 1 : 0);
      }
    }
    return kinds;
  }

  private static int compareKinds(List<Integer> a, List<Integer> b) {
    int common = Math.min(a.size(), b.size());
    for (int i = 0; i < common; i++) {
      int order = Integer.compare(a.get(i), b.get(i));
      if (order != 0) {
        return order;
      }
    }
    return Integer.compare(a.size(), b.size());
  }
}
