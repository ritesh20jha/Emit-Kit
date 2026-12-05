package dev.emitkit.common.http;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;
import static dev.emitkit.common.error.ErrorCode.SPEC_FETCH_BLOCKED;
import static dev.emitkit.common.error.ErrorCode.SPEC_FETCH_FAILED;
import static dev.emitkit.common.error.ErrorCode.SPEC_TOO_LARGE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.emitkit.common.error.AppException;
import dev.emitkit.common.error.ErrorCode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.zip.GZIPOutputStream;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class SafeHttpFetcherTest {

  /**
   * WireMock listens on 127.0.0.1, so loopback is allowed here. Everything else uses the real
   * table.
   */
  private static final Predicate<InetAddress> TEST_BLOCKED =
      a -> !a.isLoopbackAddress() && BlockedAddresses.isBlocked(a);

  private static WireMockServer server;
  private final FakeResolver resolver = new FakeResolver();

  @BeforeAll
  static void startServer() {
    server = new WireMockServer(options().dynamicPort().gzipDisabled(true));
    server.start();
  }

  @AfterAll
  static void stopServer() {
    server.stop();
  }

  @AfterEach
  void resetServer() {
    server.resetAll();
  }

  @Test
  void httpRejectedUnlessAllowHttp() {
    assertFails(
        SPEC_FETCH_BLOCKED,
        "only https URLs are allowed",
        () -> fetcher(false).fetch(URI.create("http://x.test/s"), null));
  }

  @Test
  void httpAllowedWhenAllowHttp() {
    server.stubFor(get(urlPathEqualTo("/s")).willReturn(ok("body")));
    resolver.add("x.test", "127.0.0.1");

    String body =
        fetcher(true).fetch(http("x.test", "/s"), new AuthHeader("Authorization", "Bearer t"));

    assertThat(body).isEqualTo("body");
    server.verify(
        getRequestedFor(urlEqualTo("/s")).withHeader("Authorization", equalTo("Bearer t")));
  }

  @Test
  void fileAndFtpSchemes_blocked() {
    assertFails(
        SPEC_FETCH_BLOCKED,
        "only https URLs are allowed",
        () -> fetcher(true).fetch(URI.create("file:///etc/passwd"), null));
    assertFails(
        SPEC_FETCH_BLOCKED,
        "only https URLs are allowed",
        () -> fetcher(true).fetch(URI.create("ftp://x.test/s"), null));
  }

  @Test
  void hostResolvesToBlockedAddress_blocked() {
    resolver.add("mixed.test", "8.8.8.8", "10.0.0.5");

    assertFails(
        SPEC_FETCH_BLOCKED,
        "host resolves to a blocked address",
        () -> fetcher(true).fetch(URI.create("http://mixed.test/s"), null));
  }

  @Test
  void emptyResolution_failsSpecFetchFailed() {
    resolver.add("empty.test");

    assertFails(
        SPEC_FETCH_FAILED,
        "host not found",
        () -> fetcher(true).fetch(URI.create("http://empty.test/s"), null));
  }

  @Test
  void ipLiteralHosts_blockedBeforeAnyConnection() {
    SafeHttpFetcher production = SafeHttpFetcher.create(false);
    // 2130706433 is the JDK's form of 127.0.0.1. 0x7f.1 is not a literal the JDK parses, so it
    // fails to resolve.
    Map<String, ErrorCode> expected =
        Map.ofEntries(
            Map.entry("https://10.0.0.5/s", SPEC_FETCH_BLOCKED),
            Map.entry("https://[::1]/s", SPEC_FETCH_BLOCKED),
            Map.entry("https://[::ffff:10.0.0.1]/s", SPEC_FETCH_BLOCKED),
            Map.entry("https://[fd00:ec2::254]/s", SPEC_FETCH_BLOCKED),
            Map.entry("https://169.254.169.254/latest/meta-data", SPEC_FETCH_BLOCKED),
            Map.entry("https://2130706433/s", SPEC_FETCH_BLOCKED),
            Map.entry("https://0x7f.1/s", SPEC_FETCH_FAILED));
    expected.forEach((url, code) ->
        assertThatThrownBy(() -> production.fetch(URI.create(url), null))
            .as(url)
            .isInstanceOfSatisfying(AppException.class, e -> assertThat(e.code()).isEqualTo(code)));
  }

  @Test
  void parserDifferential_urlsAreCheckedAsOkHttpParsesThem() {
    SafeHttpFetcher production = SafeHttpFetcher.create(true);
    assertFails(
        SPEC_FETCH_BLOCKED,
        "host resolves to a blocked address",
        () -> production.fetch(URI.create("http://127.0.0.1#@example.com/s"), null));
    // java.net.URI rejects a raw backslash, so the escaped form is the one that can reach fetch.
    assertFails(
        SPEC_FETCH_BLOCKED,
        "URL is not allowed",
        () -> production.fetch(new URI("http", "example.com\\@127.0.0.1", "/s", null, null), null));
  }

  @Test
  void userInfoInUrl_blocked() {
    assertFails(
        SPEC_FETCH_BLOCKED,
        "URL is not allowed",
        () -> fetcher(false).fetch(URI.create("https://user:pw@example.com/s"), null));
  }

  @Test
  void systemProxy_isNeverUsed() {
    server.stubFor(get(urlPathEqualTo("/s")).willReturn(ok("body")));
    resolver.add("x.test", "127.0.0.1");
    ProxySelector previous = ProxySelector.getDefault();
    AtomicBoolean consulted = new AtomicBoolean();
    ProxySelector.setDefault(
        new ProxySelector() {
          @Override
          public List<Proxy> select(URI uri) {
            consulted.set(true);
            return List.of(Proxy.NO_PROXY);
          }

          @Override
          public void connectFailed(URI uri, SocketAddress address, IOException failure) {}
        });
    try {
      assertThat(fetcher(true).fetch(http("x.test", "/s"), null)).isEqualTo("body");
      assertThat(consulted).isFalse();
    } finally {
      ProxySelector.setDefault(previous);
    }
  }

  @Test
  void authHeaderWithNewline_failsWithoutSending() {
    resolver.add("x.test", "127.0.0.1");

    assertFails(
        SPEC_FETCH_FAILED,
        "auth header is invalid",
        () ->
            fetcher(true)
                .fetch(http("x.test", "/s"), new AuthHeader("Authorization", "x\r\nHost: evil")));
    server.verify(0, anyRequestedFor(anyUrl()));
  }

  @Test
  void invalidAuthHeaderValue_neverAppearsInTheExceptionChain() {
    // OkHttp redacts Authorization and Cookie in its messages but not other names, so use a custom
    // one.
    resolver.add("x.test", "127.0.0.1");

    AppException e =
        assertFails(
            SPEC_FETCH_FAILED,
            "auth header is invalid",
            () ->
                fetcher(true)
                    .fetch(
                        http("x.test", "/s"), new AuthHeader("X-Api-Key", "s3cr3t\r\nX-Evil: 1")));
    StringWriter trace = new StringWriter();
    e.printStackTrace(new PrintWriter(trace));
    assertThat(e.getCause()).isNull();
    assertThat(trace.toString()).doesNotContain("s3cr3t");
  }

  @Test
  void dnsRebinding_connectsToFirstResolvedAddress() {
    server.stubFor(get(urlPathEqualTo("/spec.yaml")).willReturn(ok("openapi: 3.0.3")));
    resolver.rebind("rebind.test", "127.0.0.1", "10.0.0.5");

    String body = fetcher(true).fetch(http("rebind.test", "/spec.yaml"), null);

    assertThat(body).isEqualTo("openapi: 3.0.3");
    assertThat(resolver.callsFor("rebind.test")).isEqualTo(1);
  }

  @Test
  void bodyExactly2MiB_accepted() {
    server.stubFor(get(urlPathEqualTo("/s")).willReturn(ok("a".repeat(SafeHttpFetcher.MAX_BYTES))));
    resolver.add("x.test", "127.0.0.1");

    assertThat(fetcher(true).fetch(http("x.test", "/s"), null)).hasSize(SafeHttpFetcher.MAX_BYTES);
  }

  @Test
  void bodyOver2MiB_failsSpecTooLarge() {
    server.stubFor(
        get(urlPathEqualTo("/s")).willReturn(ok("a".repeat(SafeHttpFetcher.MAX_BYTES + 1))));
    resolver.add("x.test", "127.0.0.1");

    assertFails(
        SPEC_TOO_LARGE,
        "spec is larger than 2 MB",
        () -> fetcher(true).fetch(http("x.test", "/s"), null));
  }

  @Test
  void non2xx_failsSpecFetchFailed_withStatus() {
    server.stubFor(get(urlPathEqualTo("/s")).willReturn(aResponse().withStatus(404)));
    resolver.add("x.test", "127.0.0.1");

    AppException e =
        assertFails(
            SPEC_FETCH_FAILED,
            "spec URL returned HTTP 404",
            () -> fetcher(true).fetch(http("x.test", "/s"), null));
    assertThat(e.extra()).containsEntry("status", 404).containsEntry("retryable", false);
  }

  @Test
  void callTimeout_failsSpecFetchFailed() {
    server.stubFor(get(urlPathEqualTo("/s")).willReturn(ok("body").withFixedDelay(1000)));
    resolver.add("x.test", "127.0.0.1");

    AppException e =
        assertFails(
            SPEC_FETCH_FAILED,
            "spec URL could not be fetched",
            () -> fetcher(true, Duration.ofMillis(200)).fetch(http("x.test", "/s"), null));
    assertThat(e.extra()).containsEntry("retryable", true).doesNotContainKey("status");
  }

  @Test
  void slowBody_countsAgainstTheCallTimeout() {
    server.stubFor(
        get(urlPathEqualTo("/s"))
            .willReturn(ok("x".repeat(1000)).withChunkedDribbleDelay(10, 1000)));
    resolver.add("x.test", "127.0.0.1");

    assertFails(
        SPEC_FETCH_FAILED,
        "spec URL could not be fetched",
        () -> fetcher(true, Duration.ofMillis(300)).fetch(http("x.test", "/s"), null));
  }

  @Test
  void gzipBomb_stoppedAtTheLimit() throws IOException {
    // Deflate expands at most about 1000:1, so 1 KB cannot inflate past 2 MiB; 3 MiB of zeros gzips
    // to a few KB.
    byte[] bomb = gzip(new byte[3 * 1024 * 1024]);
    server.stubFor(
        get(urlPathEqualTo("/s"))
            .willReturn(aResponse().withHeader("Content-Encoding", "gzip").withBody(bomb)));
    resolver.add("x.test", "127.0.0.1");

    assertFails(
        SPEC_TOO_LARGE,
        "spec is larger than 2 MB",
        () -> fetcher(true).fetch(http("x.test", "/s"), null));
  }

  @Test
  void retryableFlag_trueFor503AndTimeout_falseFor404AndUnknownHost() {
    server.stubFor(get(urlPathEqualTo("/503")).willReturn(aResponse().withStatus(503)));
    server.stubFor(get(urlPathEqualTo("/404")).willReturn(aResponse().withStatus(404)));
    resolver.add("x.test", "127.0.0.1");

    AppException unavailable =
        assertFails(
            SPEC_FETCH_FAILED,
            "spec URL returned HTTP 503",
            () -> fetcher(true).fetch(http("x.test", "/503"), null));
    assertThat(unavailable.extra()).containsEntry("status", 503).containsEntry("retryable", true);

    AppException notFound =
        assertFails(
            SPEC_FETCH_FAILED,
            "spec URL returned HTTP 404",
            () -> fetcher(true).fetch(http("x.test", "/404"), null));
    assertThat(notFound.extra()).containsEntry("retryable", false);

    AppException unknown =
        assertFails(
            SPEC_FETCH_FAILED,
            "host not found",
            () -> fetcher(true).fetch(URI.create("http://nope.test/s"), null));
    assertThat(unknown.extra()).containsEntry("retryable", false);
  }

  private SafeHttpFetcher fetcher(boolean allowHttp) {
    return fetcher(allowHttp, SafeHttpFetcher.CALL_TIMEOUT);
  }

  private SafeHttpFetcher fetcher(boolean allowHttp, Duration callTimeout) {
    return new SafeHttpFetcher(resolver, TEST_BLOCKED, allowHttp, callTimeout, builder -> {});
  }

  private static URI http(String host, String path) {
    return URI.create("http://" + host + ":" + server.port() + path);
  }

  /** Asserts the call throws an AppException with this code and detail, and returns it. */
  private static AppException assertFails(ErrorCode code, String detail, ThrowingCallable call) {
    Throwable thrown = catchThrowable(call);
    assertThat(thrown).isInstanceOf(AppException.class);
    AppException e = (AppException) thrown;
    assertThat(e.code()).isEqualTo(code);
    assertThat(e.getMessage()).isEqualTo(detail);
    return e;
  }

  private static byte[] gzip(byte[] raw) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (GZIPOutputStream gz = new GZIPOutputStream(out)) {
      gz.write(raw);
    }
    return out.toByteArray();
  }

  /**
   * Answers from a fixed table. A host with two answers gives the first, then the second on later
   * calls.
   */
  private static final class FakeResolver implements HostResolver {

    private final Map<String, Deque<List<String>>> answers = new HashMap<>();
    private final Map<String, Integer> calls = new HashMap<>();

    FakeResolver add(String host, String... addresses) {
      answers.put(host, new ArrayDeque<>(List.of(List.of(addresses))));
      return this;
    }

    FakeResolver rebind(String host, String first, String later) {
      answers.put(host, new ArrayDeque<>(List.of(List.of(first), List.of(later))));
      return this;
    }

    int callsFor(String host) {
      return calls.getOrDefault(host, 0);
    }

    @Override
    public List<InetAddress> resolve(String host) throws UnknownHostException {
      calls.merge(host, 1, Integer::sum);
      Deque<List<String>> answer = answers.get(host);
      if (answer == null) {
        throw new UnknownHostException(host);
      }
      List<String> addresses = answer.size() > 1 ? answer.poll() : answer.peek();
      List<InetAddress> result = new ArrayList<>();
      for (String address : addresses) {
        result.add(InetAddress.getByName(address));
      }
      return result;
    }
  }
}
