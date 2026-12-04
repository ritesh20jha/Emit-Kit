package dev.emitkit.gen.core;

import dev.emitkit.spec.lint.LintIssue;
import dev.emitkit.spec.lint.Severity;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * User template overrides read from {@code .emitkit/templates/{generator}/{template}.mustache} in
 * the repository.
 *
 * <p>A template name may contain {@code /} segments (the docs generator renders {@code
 * examples/curl}). Every segment starts with a letter or digit, so {@code ..}, {@code .} and empty
 * segments are rejected.
 *
 * <p>An override may declare the contract version it was written for on a line of the form {@code
 * {{! emitkit-contract: N }}}. Mustache renders that comment as nothing.
 *
 * @param entries the overrides, sorted by path
 */
public record TemplateOverrides(List<TemplateOverride> entries) {

  /** No overrides. */
  public static final TemplateOverrides NONE = new TemplateOverrides(List.of());

  /** Directory prefix of every override path. */
  public static final String ROOT = ".emitkit/templates/";

  /** Rule id of the finding raised for an override whose contract is outdated. */
  public static final String OUTDATED_RULE = "template-contract-outdated";

  /** Longer paths are never override paths; it also keeps the regex from overflowing the stack. */
  static final int MAX_PATH_LENGTH = 512;

  private static final Pattern OVERRIDE_PATH =
      Pattern.compile(
          "^\\.emitkit/templates/([a-z0-9][a-z0-9-]*)/"
              + "((?:[A-Za-z0-9][A-Za-z0-9._-]*/)*[A-Za-z0-9][A-Za-z0-9._-]*)"
              + "\\.mustache$");

  private static final Pattern CONTRACT_MARKER =
      Pattern.compile("\\{\\{!\\s*emitkit-contract:\\s*(\\d+)\\s*\\}\\}");

  public TemplateOverrides {
    entries =
        List.copyOf(
            Objects.requireNonNull(entries, "entries").stream()
                .sorted(Comparator.comparing(TemplateOverride::path))
                .toList());
  }

  /**
   * Builds the overrides from repository files.
   *
   * @param contentByRepoPath file content keyed by repository path
   * @throws IllegalArgumentException if a key is not an override path (see {@link #isOverridePath})
   */
  public static TemplateOverrides fromRepoFiles(Map<String, String> contentByRepoPath) {
    Objects.requireNonNull(contentByRepoPath, "contentByRepoPath");
    var entries = new ArrayList<TemplateOverride>();
    for (Map.Entry<String, String> file : contentByRepoPath.entrySet()) {
      String path = file.getKey();
      Matcher m = path.length() > MAX_PATH_LENGTH ? null : OVERRIDE_PATH.matcher(path);
      if (m == null || !m.matches()) {
        String shown = m == null ? path.substring(0, 100) + "…" : path;
        throw new IllegalArgumentException("unsupported template override path: \"" + shown + "\"");
      }
      String source = Objects.requireNonNull(file.getValue(), "content of " + path);
      Integer contractVersion = null;
      Integer contractLine = null;
      String[] lines = source.split("\r?\n", -1);
      for (int i = 0; i < lines.length && contractLine == null; i++) {
        Matcher marker = CONTRACT_MARKER.matcher(lines[i]);
        if (marker.find()) {
          contractVersion = parseContractVersion(marker.group(1));
          contractLine = i + 1;
        }
      }
      entries.add(
          new TemplateOverride(
              m.group(1), m.group(2), path, source, contractVersion, contractLine));
    }
    return new TemplateOverrides(entries);
  }

  /**
   * Returns true when {@link #fromRepoFiles} accepts {@code repoPath} as an override path.
   *
   * @param repoPath a repository-relative path
   */
  public static boolean isOverridePath(String repoPath) {
    Objects.requireNonNull(repoPath, "repoPath");
    return repoPath.length() <= MAX_PATH_LENGTH && OVERRIDE_PATH.matcher(repoPath).matches();
  }

  /** The source of the override for {@code generator} and {@code template}, if there is one. */
  public Optional<String> sourceOf(String generator, String template) {
    return entries.stream()
        .filter(e -> e.generator().equals(generator) && e.template().equals(template))
        .map(TemplateOverride::source)
        .findFirst();
  }

  /**
   * One warning for each override of {@code generator} whose declared contract is missing, invalid
   * or lower than {@code currentContractVersion}.
   */
  public List<LintIssue> contractFindings(String generator, int currentContractVersion) {
    return entries.stream()
        .filter(e -> e.generator().equals(generator))
        .filter(e -> e.contractVersion() == null || e.contractVersion() < currentContractVersion)
        .map(e -> outdatedFinding(e, currentContractVersion))
        .toList();
  }

  /** The number, or null when it does not fit an int. */
  private static @Nullable Integer parseContractVersion(String digits) {
    try {
      return Integer.parseInt(digits);
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static LintIssue outdatedFinding(TemplateOverride e, int currentContractVersion) {
    String message =
        e.contractVersion() == null
            ? "template declares "
                + (e.contractLine() == null ? "no" : "an invalid")
                + " emitkit-contract version; generator "
                + e.generator()
                + " is at contract "
                + currentContractVersion
            : "template declares contract "
                + e.contractVersion()
                + " but generator "
                + e.generator()
                + " is at contract "
                + currentContractVersion;
    return new LintIssue(OUTDATED_RULE, Severity.WARNING, e.path(), e.contractLine(), message);
  }

  /**
   * One override file.
   *
   * @param generator the generator folder, e.g. {@code typescript-sdk}
   * @param template the path below the generator folder without {@code .mustache}, e.g. {@code
   *     client.ts} or {@code examples/curl}
   * @param path the repository path, e.g. {@code
   *     .emitkit/templates/typescript-sdk/client.ts.mustache}
   * @param source the full file content
   * @param contractVersion N from {@code {{! emitkit-contract: N }}}, or null if absent or too
   *     large for an int
   * @param contractLine the 1-based line of that comment, or null if absent (set even when N is
   *     unparseable)
   */
  public record TemplateOverride(
      String generator,
      String template,
      String path,
      String source,
      @Nullable Integer contractVersion,
      @Nullable Integer contractLine) {

    public TemplateOverride {
      Objects.requireNonNull(generator, "generator");
      Objects.requireNonNull(template, "template");
      Objects.requireNonNull(path, "path");
      Objects.requireNonNull(source, "source");
    }
  }
}
