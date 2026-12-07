package dev.emitkit.gen.core.templates;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads a generator's {@code templates/{generator}/README.md} and the tags of its mustache sources,
 * so that a generator test can check the README against the templates.
 */
public record TemplateReadme(int contractVersion, Set<String> documentedVariables) {

  private static final Pattern CONTRACT_LINE =
      Pattern.compile("(?m)^Template contract version: (\\d+)$");
  private static final String CONTEXT_HEADING = "## Context variables";
  private static final String TEMPLATES_HEADING = "## Templates";
  private static final String TEMPLATES_RESOURCE_ROOT = "templates/";
  private static final String MUSTACHE_SUFFIX = ".mustache";
  private static final String DEFAULT_OPEN = "{{";
  private static final String DEFAULT_CLOSE = "}}";

  /** Parses the contract line and the first cell of each row in the context variables table. */
  public static TemplateReadme parse(String markdown) {
    String text = markdown.replace("\r\n", "\n");
    Matcher contract = CONTRACT_LINE.matcher(text);
    if (!contract.find()) {
      throw new IllegalArgumentException("README has no 'Template contract version: N' line");
    }
    int version = Integer.parseInt(contract.group(1));

    Set<String> variables = new LinkedHashSet<>();
    boolean afterHeading = false;
    boolean inTable = false;
    for (String line : text.split("\n", -1)) {
      String trimmed = line.strip();
      if (!afterHeading) {
        afterHeading = trimmed.equals(CONTEXT_HEADING);
        continue;
      }
      if (trimmed.startsWith("|")) {
        inTable = true;
        String firstCell = trimmed.split("\\|", -1)[1].strip();
        if (firstCell.length() > 2 && firstCell.startsWith("`") && firstCell.endsWith("`")) {
          variables.add(firstCell.substring(1, firstCell.length() - 1));
        }
      } else if (trimmed.isEmpty() && !inTable) {
        continue;
      } else {
        break;
      }
    }
    if (!afterHeading) {
      throw new IllegalArgumentException("README has no '" + CONTEXT_HEADING + "' heading");
    }
    return new TemplateReadme(version, variables);
  }

  /**
   * The names used by the tags of a mustache source, as written. Skips comments, partials, closers
   * and {@code .}. A set-delimiter tag switches the delimiters for the rest of the source.
   */
  public static Set<String> tagNames(String mustacheSource) {
    Set<String> names = new LinkedHashSet<>();
    String open = DEFAULT_OPEN;
    String close = DEFAULT_CLOSE;
    int pos = 0;
    while (true) {
      int start = mustacheSource.indexOf(open, pos);
      if (start < 0) {
        break;
      }
      int bodyStart = start + open.length();
      String tagClose = close;
      boolean triple = open.equals(DEFAULT_OPEN) && mustacheSource.startsWith("{", bodyStart);
      if (triple) {
        bodyStart++;
        tagClose = "}}}";
      }
      int end = mustacheSource.indexOf(tagClose, bodyStart);
      if (end < 0) {
        break;
      }
      String body = mustacheSource.substring(bodyStart, end).strip();
      pos = end + tagClose.length();

      if (body.length() >= 2 && body.startsWith("=") && body.endsWith("=")) {
        String[] delimiters = body.substring(1, body.length() - 1).strip().split("\\s+");
        if (delimiters.length != 2) {
          break;
        }
        open = delimiters[0];
        close = delimiters[1];
        continue;
      }
      if (triple || body.isEmpty()) {
        addName(names, body);
        continue;
      }
      switch (body.charAt(0)) {
        case '!', '>', '/', '.' -> {
          // comment, partial, closer or the current item: not a variable name
        }
        case '#', '^', '&' -> addName(names, body.substring(1));
        default -> addName(names, body);
      }
    }
    return names;
  }

  /**
   * The template names under {@code templates/{generator}/} on the classpath: the {@code
   * *.mustache} files, recursively, sorted, relative to that folder, without the suffix, with
   * {@code /} between folders.
   */
  public static List<String> templateNames(String generator) {
    String resource = "templates/" + generator;
    URL url = Thread.currentThread().getContextClassLoader().getResource(resource);
    if (url == null || !"file".equals(url.getProtocol())) {
      throw new IllegalArgumentException("no template folder on the classpath: " + resource);
    }
    Path root;
    try {
      root = Path.of(url.toURI());
    } catch (URISyntaxException e) {
      throw new IllegalArgumentException("bad template folder URL: " + url, e);
    }
    if (!Files.isDirectory(root)) {
      throw new IllegalArgumentException("template folder is not a directory: " + resource);
    }
    String separator = root.getFileSystem().getSeparator();
    try (Stream<Path> walk = Files.walk(root)) {
      return walk.filter(Files::isRegularFile)
          .map(file -> root.relativize(file).toString())
          .map(relative -> relative.replace(separator, "/"))
          .filter(relative -> relative.endsWith(MUSTACHE_SUFFIX))
          .map(relative -> relative.substring(0, relative.length() - MUSTACHE_SUFFIX.length()))
          .sorted()
          .toList();
    } catch (IOException e) {
      throw new UncheckedIOException("cannot list template folder " + resource, e);
    }
  }

  /**
   * The text of a classpath resource under {@code templates/}, read as UTF-8. {@code path} is
   * relative to that folder, for example {@code "typescript-sdk/README.md"}. Throws {@link
   * IllegalStateException} naming the full resource path when it is absent.
   */
  public static String resource(String path) {
    String resource = TEMPLATES_RESOURCE_ROOT + path;
    try (InputStream in =
        Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
      if (in == null) {
        throw new IllegalStateException("classpath resource not found: " + resource);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("cannot read " + resource, e);
    }
  }

  /**
   * The first cell of each row under the {@code ## Templates} heading, up to the next {@code ## }
   * heading, in file order. Only cells in backticks count, and the backticks are removed, so the
   * header row and the separator row are dropped. Throws {@link IllegalArgumentException} when
   * there is no {@code ## Templates} heading.
   */
  public static List<String> listedTemplates(String markdown) {
    String text = markdown.replace("\r\n", "\n");
    List<String> names = new ArrayList<>();
    boolean inSection = false;
    for (String line : text.split("\n", -1)) {
      String trimmed = line.strip();
      if (!inSection) {
        inSection = trimmed.equals(TEMPLATES_HEADING);
        continue;
      }
      if (trimmed.startsWith("## ")) {
        break;
      }
      if (trimmed.startsWith("|")) {
        String firstCell = trimmed.split("\\|", -1)[1].strip();
        if (firstCell.length() > 2 && firstCell.startsWith("`") && firstCell.endsWith("`")) {
          names.add(firstCell.substring(1, firstCell.length() - 1));
        }
      }
    }
    if (!inSection) {
      throw new IllegalArgumentException("README has no '" + TEMPLATES_HEADING + "' heading");
    }
    return List.copyOf(names);
  }

  private static void addName(Set<String> names, String raw) {
    String name = raw.strip();
    if (!name.isEmpty() && !name.equals(".")) {
      names.add(name);
    }
  }
}
