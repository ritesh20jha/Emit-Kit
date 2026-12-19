package dev.emitkit.gen.mock;

import dev.emitkit.gen.core.Json;
import dev.emitkit.spec.model.ApiModel;
import dev.emitkit.spec.model.Operation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The routes the server registers, in registration order. Hono matches routes in the order they are
 * registered, so a route with a literal segment must come before a route with a parameter at the
 * same position: {@code /pets/search} is registered before {@code /pets/{petId}} whatever the
 * model's order.
 *
 * <p>Each path has a kind vector with one entry per non-empty segment: 0 for a literal segment, 1
 * for a segment that mixes literal text and placeholders (such as {@code {id}.json}), and 2 for a
 * segment that is exactly one placeholder. Routes are sorted by their vectors, compared element by
 * element, with a shorter vector first when one is a prefix of the other. Operations with equal
 * vectors keep model order. The sort is stable, so the output is byte-stable.
 *
 * <p>A segment is rewritten per segment. A pure literal is unchanged. A segment that is exactly one
 * placeholder becomes {@code :name}. Any other segment with placeholders becomes one Hono parameter
 * whose regex covers the whole segment, so {@code {name}.json} matches only names ending in {@code
 * .json}, and the literal parts are regex-escaped.
 */
final class MockRoutes {

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]+)}");

  /** The regex characters that must be escaped when they appear as literal text. */
  private static final String REGEX_SPECIAL = "\\^$.|?*+()[]{}";

  private static final int LITERAL = 0;
  private static final int MIXED = 1;
  private static final int BARE_PARAM = 2;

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

    /** The method as a README table cell. */
    String methodCell() {
      return cell(method);
    }

    /** The path as a README table cell, in a code span unless it holds a backtick. */
    String pathCell() {
      return code(path);
    }

    /** The operation id as a README table cell, in a code span unless it holds a backtick. */
    String operationIdCell() {
      return code(operationId);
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

  /** Rewrites each segment of {@code path} to Hono syntax; see the class comment. */
  private static String rewrite(String path) {
    List<String> segments = new ArrayList<>();
    for (String segment : path.split("/", -1)) {
      segments.add(rewriteSegment(segment));
    }
    return String.join("/", segments);
  }

  private static String rewriteSegment(String segment) {
    if (!PLACEHOLDER.matcher(segment).find()) {
      return segment;
    }
    if (PLACEHOLDER.matcher(segment).matches()) {
      return ":" + firstParamName(segment);
    }
    Matcher m = PLACEHOLDER.matcher(segment);
    StringBuilder regex = new StringBuilder();
    int last = 0;
    while (m.find()) {
      regex.append(escapeRegex(segment.substring(last, m.start()))).append("[^/]+");
      last = m.end();
    }
    regex.append(escapeRegex(segment.substring(last)));
    return ":" + firstParamName(segment) + "{" + regex + "}";
  }

  private static String firstParamName(String segment) {
    Matcher m = PLACEHOLDER.matcher(segment);
    m.find();
    return m.group(1);
  }

  private static String escapeRegex(String literal) {
    StringBuilder out = new StringBuilder();
    for (char c : literal.toCharArray()) {
      if (REGEX_SPECIAL.indexOf(c) >= 0) {
        out.append('\\');
      }
      out.append(c);
    }
    return out.toString();
  }

  /**
   * Text for a Markdown table cell: one line, with pipes escaped. Same rule as {@code
   * DocsView.cell} in the docs generator.
   */
  private static String cell(String text) {
    return text.replaceAll("\\s+", " ").strip().replace("|", "\\|");
  }

  /**
   * A table cell holding {@code text} in a code span. A backtick would end the span, so a value
   * that has one is escaped as plain text instead.
   */
  private static String code(String text) {
    String cell = cell(text);
    return cell.contains("`") ? cell.replace("`", "\\`") : "`" + cell + "`";
  }

  private static List<Integer> segmentKinds(String path) {
    List<Integer> kinds = new ArrayList<>();
    for (String segment : path.split("/")) {
      if (!segment.isEmpty()) {
        kinds.add(kindOf(segment));
      }
    }
    return kinds;
  }

  private static int kindOf(String segment) {
    if (!PLACEHOLDER.matcher(segment).find()) {
      return LITERAL;
    }
    return PLACEHOLDER.matcher(segment).matches() ? BARE_PARAM : MIXED;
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
