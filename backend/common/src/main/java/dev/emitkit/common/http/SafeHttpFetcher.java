package dev.emitkit.common.http;

import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import javax.net.SocketFactory;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okio.Buffer;
import okio.BufferedSource;
import org.jspecify.annotations.Nullable;

/**
 * Fetches a spec URL with GET while refusing internal addresses. Each host is resolved once and
 * every address is checked. The connection goes to the validated address only, so DNS cannot rebind
 * between the check and the connect. The fetch never uses a proxy. Throws {@link AppException}
 * only.
 */
public final class SafeHttpFetcher {

  public static final int MAX_BYTES = 2 * 1024 * 1024;
  public static final Duration CALL_TIMEOUT = Duration.ofSeconds(10);
  public static final int MAX_REDIRECTS = 3;

  private static final String UNREACHABLE = "spec URL could not be fetched";

  /**
   * OkHttp calls only the no-argument form for a direct connection. The JDK's {@code new Socket()}
   * consults the default ProxySelector even when OkHttp has no proxy, so this factory opens sockets
   * with {@link Proxy#NO_PROXY} instead.
   */
  private static final SocketFactory NO_PROXY_SOCKETS =
      new SocketFactory() {
        @Override
        public Socket createSocket() {
          return new Socket(Proxy.NO_PROXY);
        }

        @Override
        public Socket createSocket(String host, int port) {
          throw new UnsupportedOperationException("OkHttp uses createSocket() only");
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) {
          throw new UnsupportedOperationException("OkHttp uses createSocket() only");
        }

        @Override
        public Socket createSocket(InetAddress host, int port) {
          throw new UnsupportedOperationException("OkHttp uses createSocket() only");
        }

        @Override
        public Socket createSocket(
            InetAddress host, int port, InetAddress localHost, int localPort) {
          throw new UnsupportedOperationException("OkHttp uses createSocket() only");
        }
      };

  private final HostResolver resolver;
  private final Predicate<InetAddress> blocked;
  private final boolean allowHttp;
  private final Duration callTimeout;
  private final Consumer<OkHttpClient.Builder> clientCustomizer;

  /** Package-private so tests can inject a resolver and policy. Production uses {@link #create}. */
  SafeHttpFetcher(
      HostResolver resolver,
      Predicate<InetAddress> blocked,
      boolean allowHttp,
      Duration callTimeout,
      Consumer<OkHttpClient.Builder> clientCustomizer) {
    this.resolver = resolver;
    this.blocked = blocked;
    this.allowHttp = allowHttp;
    this.callTimeout = callTimeout;
    this.clientCustomizer = clientCustomizer;
  }

  /** Production: system DNS, {@link BlockedAddresses#isBlocked}, and the constants above. */
  public static SafeHttpFetcher create(boolean allowHttp) {
    return new SafeHttpFetcher(
        host -> List.of(InetAddress.getAllByName(host)),
        BlockedAddresses::isBlocked,
        allowHttp,
        CALL_TIMEOUT,
        builder -> {});
  }

  /** Returns the body as UTF-8 text. Throws {@link AppException} for every failure. */
  public String fetch(URI uri, @Nullable AuthHeader auth) {
    long deadline = System.nanoTime() + callTimeout.toNanos();
    try {
      return get(checkUrl(uri), auth, deadline);
    } catch (AppException e) {
      throw e;
    } catch (IOException e) {
      throw fetchFailed(UNREACHABLE, true, e);
    } catch (RuntimeException e) {
      // No cause: an unexpected exception could carry the URL or a header value.
      throw fetchFailed(UNREACHABLE, false, null);
    }
  }

  /** Parses once with OkHttp. Every later step reads the host from this result only. */
  private HttpUrl checkUrl(URI uri) {
    String scheme = uri.getScheme();
    boolean allowed =
        "https".equalsIgnoreCase(scheme) || (allowHttp && "http".equalsIgnoreCase(scheme));
    if (!allowed) {
      throw blockedError("only https URLs are allowed");
    }
    HttpUrl url = HttpUrl.parse(uri.toString());
    if (url == null || !url.encodedUsername().isEmpty() || !url.encodedPassword().isEmpty()) {
      throw blockedError("URL is not allowed");
    }
    return url;
  }

  private String get(HttpUrl url, @Nullable AuthHeader auth, long deadline) throws IOException {
    Request.Builder request = new Request.Builder().url(url).header("Accept", "*/*");
    if (auth != null) {
      try {
        request.header(auth.name(), auth.value());
      } catch (IllegalArgumentException e) {
        // No cause: OkHttp's message can quote the header value (for names it does not redact).
        throw fetchFailed("auth header is invalid", false, null);
      }
    }
    List<InetAddress> addresses = resolve(url.host());
    long remainingNanos = deadline - System.nanoTime();
    if (remainingNanos <= 0) {
      throw fetchFailed(UNREACHABLE, true, null);
    }
    Map<String, List<InetAddress>> validated = Map.of(url.host(), addresses);
    OkHttpClient.Builder builder = new OkHttpClient.Builder();
    clientCustomizer.accept(builder);
    // The safety settings come after the customizer so it cannot override them.
    OkHttpClient client =
        builder
            .proxy(Proxy.NO_PROXY)
            .socketFactory(NO_PROXY_SOCKETS)
            .dns(hostname -> lookup(validated, hostname))
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(remainingNanos, TimeUnit.NANOSECONDS)
            .build();
    try {
      return send(client, request.build());
    } finally {
      client.connectionPool().evictAll();
      client.dispatcher().executorService().shutdown();
    }
  }

  private static String send(OkHttpClient client, Request request) throws IOException {
    try (Response response = client.newCall(request).execute()) {
      int status = response.code();
      if (status < 200 || status > 299) {
        boolean retryable = status == 408 || status == 429 || status >= 500;
        throw new AppException(
            ErrorCode.SPEC_FETCH_FAILED,
            "spec URL returned HTTP " + status,
            Map.of("status", status, "retryable", retryable),
            null);
      }
      return readCapped(response.body().source());
    }
  }

  /**
   * Reads decoded bytes and stops one byte past the limit, so an over-limit body is never buffered.
   */
  private static String readCapped(BufferedSource source) throws IOException {
    Buffer buffer = new Buffer();
    while (buffer.size() <= MAX_BYTES) {
      if (source.read(buffer, MAX_BYTES + 1L - buffer.size()) == -1L) {
        return buffer.readUtf8();
      }
    }
    throw new AppException(ErrorCode.SPEC_TOO_LARGE, "spec is larger than 2 MB");
  }

  private List<InetAddress> resolve(String host) {
    List<InetAddress> addresses;
    try {
      addresses = resolver.resolve(host);
    } catch (UnknownHostException e) {
      throw fetchFailed("host not found", false, e);
    }
    if (addresses.isEmpty()) {
      throw fetchFailed("host not found", false, null);
    }
    for (InetAddress address : addresses) {
      if (blocked.test(address)) {
        throw blockedError("host resolves to a blocked address");
      }
    }
    return addresses;
  }

  private static List<InetAddress> lookup(Map<String, List<InetAddress>> validated, String hostname)
      throws UnknownHostException {
    List<InetAddress> addresses = validated.get(hostname);
    if (addresses == null) {
      throw new UnknownHostException(hostname);
    }
    return addresses;
  }

  private static AppException blockedError(String detail) {
    return new AppException(ErrorCode.SPEC_FETCH_BLOCKED, detail);
  }

  private static AppException fetchFailed(String detail, boolean retryable, Throwable cause) {
    return new AppException(
        ErrorCode.SPEC_FETCH_FAILED, detail, Map.of("retryable", retryable), cause);
  }
}
