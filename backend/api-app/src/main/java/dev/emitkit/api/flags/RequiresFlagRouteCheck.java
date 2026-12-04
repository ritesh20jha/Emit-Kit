package dev.emitkit.api.flags;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Fails startup when a {@link RequiresFlag} route is outside {@code /api/v1/**}, where the flag
 * interceptor does not run, or has no organization to check: no {@code {orgId}} and not exactly one
 * variable that {@link FlagOrgResolver} knows. A forgotten resolver entry then breaks the ticket's
 * own tests, not production.
 */
@Component
class RequiresFlagRouteCheck implements SmartInitializingSingleton {

  private static final Pattern VARIABLE = Pattern.compile("\\{\\*?(\\w+)[^}]*\\}");
  private static final String API_PREFIX = "/api/v1/";

  private final ApplicationContext context;

  RequiresFlagRouteCheck(ApplicationContext context) {
    this.context = context;
  }

  @Override
  public void afterSingletonsInstantiated() {
    List<String> problems = new ArrayList<>();
    for (RequestMappingHandlerMapping mapping :
        context.getBeansOfType(RequestMappingHandlerMapping.class).values()) {
      for (Map.Entry<RequestMappingInfo, HandlerMethod> route :
          mapping.getHandlerMethods().entrySet()) {
        RequiresFlag flag = RequiresFlagInterceptor.effectiveFlag(route.getValue());
        if (flag != null) {
          problems.addAll(problems(flag, route.getKey().getPatternValues()));
        }
      }
    }
    if (!problems.isEmpty()) {
      throw new IllegalStateException(String.join("\n", problems));
    }
  }

  /**
   * One problem per pattern the flag cannot be enforced on: outside {@code /api/v1/**} whatever
   * {@code global} says, and, for {@code global = false}, a pattern with no organization to check.
   */
  static List<String> problems(RequiresFlag flag, Set<String> patterns) {
    return patterns.stream().sorted().flatMap(pattern -> problem(flag, pattern).stream()).toList();
  }

  private static Optional<String> problem(RequiresFlag flag, String pattern) {
    if (!pattern.startsWith(API_PREFIX)) {
      return Optional.of(
          "@RequiresFlag route "
              + pattern
              + " is outside /api/v1/** where the flag interceptor runs");
    }
    if (flag.global() || hasOrg(pattern)) {
      return Optional.empty();
    }
    return Optional.of(
        "@RequiresFlag route "
            + pattern
            + " has no org: add {orgId}, add its variable to FlagOrgResolver.ORG_QUERIES, or"
            + " set global = true");
  }

  private static boolean hasOrg(String pattern) {
    Set<String> variables = variables(pattern);
    return variables.contains("orgId")
        || variables.stream().filter(FlagOrgResolver::knows).count() == 1;
  }

  private static Set<String> variables(String pattern) {
    Set<String> names = new HashSet<>();
    Matcher matcher = VARIABLE.matcher(pattern);
    while (matcher.find()) {
      names.add(matcher.group(1));
    }
    return names;
  }
}
