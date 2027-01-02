package dev.emitkit.gen.core;

import com.samskivert.mustache.DefaultCollector;
import com.samskivert.mustache.Mustache;
import com.samskivert.mustache.MustacheException;
import com.samskivert.mustache.Template;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Mustache templates for one generator. A template comes from the repository override {@code
 * .emitkit/templates/{generator}/{template}.mustache} when there is one, and otherwise from the
 * classpath at {@code templates/{generator}/{template}.mustache}.
 *
 * <p>HTML escaping is off because the output is source code, not HTML. Missing sections and
 * variables fail loudly rather than rendering as empty text. Every render runs on its own virtual
 * thread under a time limit and an output size limit. The renders from overrides of one instance
 * also share a total output limit, so a generator that renders one override many times (the docs
 * generator renders each example once per operation) cannot exhaust the heap. Built-in renders do
 * not count towards that total.
 *
 * <p>Built-in templates are compiled once per JVM and shared by every instance, keyed by generator
 * and template. Override compilations are kept by the instance alone, so one repository's override
 * never reaches a later render of another run.
 *
 * <p>A {@link MustacheException} from compiling or rendering a template, override or built-in, is
 * rethrown with a message that names the template, {@code template {generator}/{template}: ...},
 * and the original exception as its cause. The original message is cut to 500 characters and an
 * ellipsis when it is longer, so that a huge tag name cannot make the message huge.
 */
public final class Templates {

  /** The time a single template render may take. */
  static final Duration RENDER_TIMEOUT = Duration.ofSeconds(5);

  /** The UTF-8 size a single template render may produce. */
  static final int MAX_OUTPUT_BYTES = 10 * 1024 * 1024;

  /** The UTF-8 size all renders from overrides of one instance may produce together. */
  static final int MAX_OVERRIDE_TOTAL_BYTES = 20 * 1024 * 1024;

  /** The longest original message kept when a template error is rethrown. */
  private static final int MAX_MESSAGE_CHARS = 500;

  private static final String ROOT = "templates/";
  private static final String SUFFIX = ".mustache";
  private static final int MEBI = 1024 * 1024;

  private static final Mustache.Compiler COMPILER =
      Mustache.compiler()
          .escapeHTML(false)
          .strictSections(true)
          .withCollector(new InterruptibleCollector())
          .withLoader(name -> {
            throw new MustacheException("partials are not supported: " + name);
          });

  /** Compiled built-in templates, shared by every instance. Overrides never enter it. */
  private static final Map<BuiltIn, Template> BUILT_IN = new ConcurrentHashMap<>();

  private record BuiltIn(String generator, String template) {}

  private final String generator;
  private final TemplateOverrides overrides;
  private final Duration timeout;
  private final int maxOutputBytes;
  private final int maxOverrideTotalBytes;
  private final Map<String, Template> overrideCache = new ConcurrentHashMap<>();
  private final AtomicLong overrideBytes = new AtomicLong();

  private Templates(
      String generator,
      TemplateOverrides overrides,
      Duration timeout,
      int maxOutputBytes,
      int maxOverrideTotalBytes) {
    this.generator = generator;
    this.overrides = overrides;
    this.timeout = timeout;
    this.maxOutputBytes = maxOutputBytes;
    this.maxOverrideTotalBytes = maxOverrideTotalBytes;
  }

  /**
   * Returns the built-in templates for {@code name}, read from {@code templates/{name}/} on the
   * classpath. Equivalent to {@code forGenerator(name, TemplateOverrides.NONE)}.
   */
  public static Templates forGenerator(String name) {
    return forGenerator(name, TemplateOverrides.NONE);
  }

  /**
   * Returns the templates for {@code name}. An override for a template wins over the built-in
   * template of the same name.
   *
   * @param overrides the repository overrides; must not be null
   */
  public static Templates forGenerator(String name, TemplateOverrides overrides) {
    return limited(
        Objects.requireNonNull(name, "name"),
        Objects.requireNonNull(overrides, "overrides"),
        RENDER_TIMEOUT,
        MAX_OUTPUT_BYTES);
  }

  /** As {@link #forGenerator(String, TemplateOverrides)} with the given render limits. */
  static Templates limited(
      String name, TemplateOverrides overrides, Duration timeout, int maxOutputBytes) {
    return limited(name, overrides, timeout, maxOutputBytes, MAX_OVERRIDE_TOTAL_BYTES);
  }

  /** As {@link #limited(String, TemplateOverrides, Duration, int)} with the given total limit. */
  static Templates limited(
      String name,
      TemplateOverrides overrides,
      Duration timeout,
      int maxOutputBytes,
      int maxOverrideTotalBytes) {
    return new Templates(
        Objects.requireNonNull(name, "name"),
        Objects.requireNonNull(overrides, "overrides"),
        Objects.requireNonNull(timeout, "timeout"),
        maxOutputBytes,
        maxOverrideTotalBytes);
  }

  /**
   * Renders {@code template} with {@code context}. The override for the template is used if there
   * is one, otherwise the built-in template. Line endings in the template are normalised to {@code
   * "\n"} when it is first loaded.
   *
   * @throws IllegalArgumentException if the template is neither overridden nor on the classpath
   * @throws com.samskivert.mustache.MustacheException if the template does not compile or a
   *     variable or section is missing; the message starts with {@code template
   *     {generator}/{template}: }
   * @throws AppException with {@link ErrorCode#TEMPLATE_LIMIT} if the render takes too long,
   *     produces too much output, or the override renders of this instance pass their total limit
   *     of 20 MB, in which case the render is not kept
   */
  public String render(String template, Object context) {
    Objects.requireNonNull(template, "template");
    FutureTask<String> render =
        new FutureTask<>((Callable<String>) () -> execute(template, context));
    Thread.ofVirtual().start(render);
    try {
      try {
        return render.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
      } catch (TimeoutException e) {
        if (!render.cancel(true)) {
          // It finished just as the time ran out; use its result.
          return render.get();
        }
        throw new AppException(
            ErrorCode.TEMPLATE_LIMIT,
            "template "
                + generator
                + "/"
                + template
                + " did not finish within "
                + formatDuration(timeout));
      }
    } catch (InterruptedException e) {
      render.cancel(true);
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "interrupted while rendering template " + generator + "/" + template, e);
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof Error error) {
        throw error;
      }
      if (cause instanceof RuntimeException runtime) {
        throw runtime;
      }
      throw new IllegalStateException("template render failed", cause);
    }
  }

  private String execute(String template, Object context) {
    try {
      boolean fromOverride = overrides.sourceOf(generator, template).isPresent();
      Template compiled = compiled(template);
      var out = new BoundedWriter(maxOutputBytes, generator + "/" + template);
      compiled.execute(context, out);
      if (fromOverride) {
        countOverrideBytes(out.bytes());
      }
      return out.result();
    } catch (MustacheException e) {
      throw new MustacheException(
          "template " + generator + "/" + template + ": " + cut(e.getMessage()), e);
    }
  }

  /**
   * Adds the bytes of an override render to the instance total and fails once it passes the limit.
   */
  private void countOverrideBytes(long bytes) {
    if (overrideBytes.addAndGet(bytes) > maxOverrideTotalBytes) {
      throw new AppException(
          ErrorCode.TEMPLATE_LIMIT,
          "template overrides of "
              + generator
              + " rendered more than "
              + formatBytes(maxOverrideTotalBytes)
              + " in total");
    }
  }

  private Template compiled(String template) {
    Optional<String> override = overrides.sourceOf(generator, template);
    if (override.isPresent()) {
      return overrideCache.computeIfAbsent(template, t -> compile(override.get()));
    }
    return BUILT_IN.computeIfAbsent(new BuiltIn(generator, template), Templates::load);
  }

  private static Template load(BuiltIn key) {
    String path = ROOT + key.generator() + "/" + key.template() + SUFFIX;
    InputStream in = Templates.class.getClassLoader().getResourceAsStream(path);
    if (in == null) {
      throw new IllegalArgumentException("Template not found on classpath: " + path);
    }
    try (in) {
      return compile(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException("Failed to read template " + path, e);
    }
  }

  private static Template compile(String source) {
    return COMPILER.compile(source.replace("\r\n", "\n"));
  }

  /**
   * At most {@link #MAX_MESSAGE_CHARS} characters of a message, then an ellipsis when it is cut.
   */
  private static String cut(String message) {
    String text = String.valueOf(message);
    return text.length() > MAX_MESSAGE_CHARS ? text.substring(0, MAX_MESSAGE_CHARS) + "…" : text;
  }

  private static String formatDuration(Duration d) {
    return d.getNano() == 0 ? d.getSeconds() + " s" : d.toMillis() + " ms";
  }

  private static String formatBytes(int bytes) {
    return bytes > 0 && bytes % MEBI == 0 ? bytes / MEBI + " MB" : bytes + " bytes";
  }

  /**
   * Checks the interrupt flag on every step of a section loop. A render that loops without ever
   * writing would otherwise ignore the cancel of a timed-out render and pin its carrier thread.
   */
  private static final class InterruptibleCollector extends DefaultCollector {

    @Override
    public Iterator<?> toIterator(Object value) {
      Iterator<?> it = super.toIterator(value);
      return it == null
          ? null
          : new Iterator<Object>() {
            @Override
            public boolean hasNext() {
              checkInterrupt();
              return it.hasNext();
            }

            @Override
            public Object next() {
              checkInterrupt();
              return it.next();
            }
          };
    }
  }

  private static void checkInterrupt() {
    if (Thread.currentThread().isInterrupted()) {
      throw new CancellationException("template render cancelled");
    }
  }

  /** Counts the UTF-8 bytes written through it and fails once the count passes the limit. */
  private static final class BoundedWriter extends Writer {

    private final StringBuilder text = new StringBuilder();
    private final int maxBytes;
    private final String name;
    private long bytes;

    BoundedWriter(int maxBytes, String name) {
      this.maxBytes = maxBytes;
      this.name = name;
    }

    @Override
    public void write(char[] cbuf, int off, int len) {
      checkInterrupt();
      for (int i = off; i < off + len; i++) {
        char c = cbuf[i];
        bytes += utf8Bytes(c);
        if (bytes > maxBytes) {
          throw new AppException(
              ErrorCode.TEMPLATE_LIMIT,
              "template " + name + " output exceeds " + formatBytes(maxBytes));
        }
        text.append(c);
      }
    }

    @Override
    public void flush() {}

    @Override
    public void close() {}

    long bytes() {
      return bytes;
    }

    String result() {
      return text.toString();
    }

    private static int utf8Bytes(char c) {
      if (c < 0x80) {
        return 1;
      }
      if (c < 0x800) {
        return 2;
      }
      // A surrogate is half of a four-byte pair, so each half counts two.
      if (Character.isSurrogate(c)) {
        return 2;
      }
      return 3;
    }
  }
}
