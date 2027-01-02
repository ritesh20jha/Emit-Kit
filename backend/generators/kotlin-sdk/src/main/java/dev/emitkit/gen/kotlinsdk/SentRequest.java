package dev.emitkit.gen.kotlinsdk;

import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.RequestBody;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The parts of a request that the SDK sends, decided once. The resource functions send exactly
 * these, and the walk that decides which unions are sealed reads exactly these, so the two cannot
 * disagree: a body that is not JSON, a header that OpenAPI says clients ignore, a repeated
 * parameter and a path parameter that the path does not use are not sent, and are not walked.
 */
final class SentRequest {

  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]+)}");

  /** Header names that OpenAPI says clients ignore. A header parameter with one is not sent. */
  private static final Set<String> IGNORED_HEADERS =
      Set.of("accept", "content-type", "authorization");

  private SentRequest() {}

  /**
   * The parameters that are sent. Header parameters that OpenAPI says clients ignore are dropped, a
   * repeated name in one location keeps its first declaration, and a path parameter that the path
   * does not use is dropped.
   */
  static List<Parameter> parameters(Operation op) {
    Set<String> placeholders = placeholders(op.path());
    Set<String> seen = new HashSet<>();
    List<Parameter> out = new ArrayList<>();
    for (Parameter p : op.parameters()) {
      boolean ignored =
          p.in() == ParamLocation.HEADER
              && IGNORED_HEADERS.contains(p.name().toLowerCase(Locale.ROOT));
      boolean unusedPath = p.in() == ParamLocation.PATH && !placeholders.contains(p.name());
      if (!ignored && !unusedPath && seen.add(p.in() + " " + p.name())) {
        out.add(p);
      }
    }
    return out;
  }

  /** The body that is sent typed: the request body when its media type is JSON, else null. */
  static RequestBody jsonBody(Operation op) {
    RequestBody body = op.requestBody();
    if (body == null || !isJson(mediaType(body.contentType()))) {
      return null;
    }
    return body;
  }

  /** The names between the braces of a path template. */
  static Set<String> placeholders(String path) {
    Matcher matcher = PLACEHOLDER.matcher(path);
    Set<String> names = new HashSet<>();
    while (matcher.find()) {
      names.add(matcher.group(1));
    }
    return names;
  }

  /** The media type of a content type: its part before any parameter, trimmed. */
  static String mediaType(String contentType) {
    return contentType.split(";", 2)[0].strip();
  }

  /**
   * Whether a media type is JSON: {@code application/json} or a {@code +json} type, in any case.
   */
  static boolean isJson(String mediaType) {
    String lower = mediaType.toLowerCase(Locale.ROOT);
    return lower.equals("application/json") || lower.endsWith("+json");
  }
}
