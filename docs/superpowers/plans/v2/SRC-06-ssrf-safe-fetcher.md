# SRC-06 · SSRF-safe HTTP fetcher

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A GET-only HTTP fetcher for spec URLs that resolves DNS once, refuses every private, loopback, link-local, metadata and other non-public address, and connects only to the addresses it validated.

**Lane:** CORE · **Depends on:** — · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/src-06`

**Spec:** v2 §3 (Spec from URL), §11 (SSRF tests) · **Flag:** none (library code with no caller until [SRC-07](SRC-07-spec-from-url-pipeline.md), which ships behind `SPEC_URL`)

**Global constraints & review focus:** see [README](README.md). They apply to every task below. This ticket owns review-focus item 2: `dnsRebinding_connectsToFirstResolvedAddress` and `redirectToPrivateRange_blocked` are pinned here.

---

## Files

- Create: `backend/common/src/main/java/dev/emitkit/common/http/SafeHttpFetcher.java`, `BlockedAddresses.java`, `HostResolver.java`, `AuthHeader.java`
- Modify: `backend/common/src/main/java/dev/emitkit/common/error/ErrorCode.java` (add two codes), `backend/common/build.gradle.kts` (add `implementation(libs.okhttp)`, `testImplementation(libs.wiremock.standalone)`)
- Test: `backend/common/src/test/java/dev/emitkit/common/http/BlockedAddressesTest.java`, `backend/common/src/test/java/dev/emitkit/common/http/SafeHttpFetcherTest.java`

Note: `ErrorCode.SPEC_TOO_LARGE(413)` already exists (v1). Reuse it. Do not add it again.

## Interfaces

- **Consumes:** `AppException`, `ErrorCode` (common); OkHttp 4.12.0 (`libs.okhttp`, already in the version catalog and used by `vcs`).
- **Produces:**

```java
package dev.emitkit.common.http;

/** Resolves a host name to its addresses. Production uses the JDK resolver. Tests inject a fake. */
public interface HostResolver {
  List<InetAddress> resolve(String host) throws UnknownHostException;
}

/** The blocked-range table. Pure function of the address bytes. */
public final class BlockedAddresses {
  public static boolean isBlocked(InetAddress address);
}

/** One header to send, for example name "Authorization" and value "Bearer x". toString hides the value. */
public record AuthHeader(String name, String value) {}

public final class SafeHttpFetcher {
  public static final int MAX_BYTES = 2 * 1024 * 1024;   // 2 MiB, body bytes
  public static final Duration CALL_TIMEOUT = Duration.ofSeconds(10);
  public static final int MAX_REDIRECTS = 3;

  /** Production: system DNS, BlockedAddresses::isBlocked, the constants above. */
  public static SafeHttpFetcher create(boolean allowHttp);

  /** Returns the body as UTF-8 text. Throws AppException, never another exception type. */
  public String fetch(URI uri, @Nullable AuthHeader auth);
}
```

`ErrorCode` additions (the only new codes in this ticket):

```java
SPEC_FETCH_BLOCKED(422),  // URL refused by policy: scheme, blocked address, redirect to a blocked address
SPEC_FETCH_FAILED(502),   // DNS failure, timeout, I/O error, non-2xx status, too many redirects
```

Error mapping used by `fetch`:

| Condition | Code | Detail (never contains the auth value or the query string) |
|---|---|---|
| scheme not `https`, and not `http` with `allowHttp=true` | `SPEC_FETCH_BLOCKED` | `only https URLs are allowed` |
| URI has no host | `SPEC_FETCH_BLOCKED` | `URL has no host` |
| any resolved address is blocked | `SPEC_FETCH_BLOCKED` | `host resolves to a blocked address` |
| redirect target fails the same checks | `SPEC_FETCH_BLOCKED` | `redirect target is not allowed` |
| resolver returns no addresses, or throws `UnknownHostException` | `SPEC_FETCH_FAILED` | `host not found` |
| more than 3 redirects | `SPEC_FETCH_FAILED` | `too many redirects` |
| non-2xx final status | `SPEC_FETCH_FAILED` | `spec URL returned HTTP {status}`, extra `{"status": n}` |
| call timeout, I/O error | `SPEC_FETCH_FAILED` | `spec URL could not be fetched` |
| body above `MAX_BYTES` | `SPEC_TOO_LARGE` | `spec is larger than 2 MB` |

### Blocked ranges (exact)

`BlockedAddresses.isBlocked` returns true when an address falls in any row. Rows marked *added* go beyond the brief; they are the planning decision for this ticket.

IPv4:

| CIDR | Meaning | Note |
|---|---|---|
| `0.0.0.0/8` | this network, includes `0.0.0.0` | added |
| `10.0.0.0/8` | private | |
| `100.64.0.0/10` | carrier-grade NAT | |
| `127.0.0.0/8` | loopback | |
| `169.254.0.0/16` | link-local, includes `169.254.169.254` (cloud metadata) | |
| `172.16.0.0/12` | private | `172.15.255.255` and `172.32.0.0` are allowed |
| `192.0.0.0/24` | IETF protocol assignments | added |
| `192.168.0.0/16` | private | |
| `198.18.0.0/15` | benchmarking | added |
| `224.0.0.0/4` | multicast | |
| `240.0.0.0/4` | reserved, includes `255.255.255.255` | added |

IPv6:

| CIDR | Meaning | Note |
|---|---|---|
| `::/128` | unspecified | |
| `::1/128` | loopback | |
| `::ffff:0:0/96` | IPv4-mapped | unwrap to the 4-byte address and check the IPv4 table |
| `64:ff9b::/96` | NAT64, can embed a private IPv4 | added, whole prefix blocked |
| `2002::/16` | 6to4, can embed a private IPv4 | added, whole prefix blocked |
| `fc00::/7` | unique local | |
| `fd00:ec2::254/128` | AWS IPv6 metadata | inside `fc00::/7`; listed for the record |
| `fe80::/10` | link-local | |
| `ff00::/8` | multicast | |

Policy rules that go with the table:
- Check every address the resolver returns. One blocked address rejects the whole host. Do not filter the list down to the public ones.
- An empty resolver answer is `SPEC_FETCH_FAILED`, not allowed.

## Tasks

### Task 1: Blocked address table

- [ ] **Step 1: Write the failing test**

```java
// BlockedAddressesTest
@Test void unspecifiedV4_blocked() { assertBlocked("0.0.0.0"); assertBlocked("0.1.2.3"); }
@Test void private10_blocked() { assertBlocked("10.0.0.1"); assertBlocked("10.255.255.255"); }
@Test void cgnat_blocked() { assertBlocked("100.64.0.1"); assertBlocked("100.127.255.255"); }
@Test void loopbackV4_blocked() { assertBlocked("127.0.0.1"); }
@Test void linkLocalV4_blocked() { assertBlocked("169.254.1.1"); }
@Test void metadataV4_blocked() { assertBlocked("169.254.169.254"); }
@Test void private172_16To31_blocked() { assertBlocked("172.16.0.1"); assertBlocked("172.31.255.255"); }
@Test void private172_outsideRange_allowed() { assertAllowed("172.15.255.255"); assertAllowed("172.32.0.0"); }
@Test void ietfProtocol_blocked() { assertBlocked("192.0.0.8"); }
@Test void private192_168_blocked() { assertBlocked("192.168.0.1"); }
@Test void benchmark_blocked() { assertBlocked("198.18.0.1"); }
@Test void multicastV4_blocked() { assertBlocked("224.0.0.1"); }
@Test void reservedAndBroadcast_blocked() { assertBlocked("240.0.0.1"); assertBlocked("255.255.255.255"); }
@Test void unspecifiedV6_blocked() { assertBlocked("::"); }
@Test void loopbackV6_blocked() { assertBlocked("::1"); }
@Test void mappedPrivate_blocked() { assertBlocked("::ffff:10.0.0.1"); assertBlocked("::ffff:169.254.169.254"); }
@Test void nat64_blocked() { assertBlocked("64:ff9b::808:808"); }
@Test void sixToFour_blocked() { assertBlocked("2002:0a00:0001::"); }
@Test void uniqueLocalV6_blocked() { assertBlocked("fc00::1"); assertBlocked("fd12:3456::1"); }
@Test void awsIpv6Metadata_blocked() { assertBlocked("fd00:ec2::254"); }
@Test void linkLocalV6_blocked() { assertBlocked("fe80::1"); }
@Test void multicastV6_blocked() { assertBlocked("ff02::1"); }
@Test void publicAddresses_allowed() {
  assertAllowed("8.8.8.8");
  assertAllowed("100.63.255.255");   // just below CGNAT
  assertAllowed("2606:4700::1111");
  assertAllowed("::ffff:8.8.8.8");   // mapped public
}
```

Addresses come from `InetAddress.getByName(literal)`. Use literals only, so no DNS runs in the test.

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :common:test --tests '*BlockedAddressesTest*'`

- [ ] **Step 3: Implement**

`BlockedAddresses` holds the two tables above as `record Cidr(byte[] network, int prefixBits)` built once in a static initializer from strings. `isBlocked`:
1. If the address is an `Inet6Address` whose bytes start with `::ffff:` (ten zero bytes, then `0xff 0xff`), replace it with its last four bytes as an `Inet4Address` first.
2. Compare the first `prefixBits` bits of the address bytes with each `Cidr` of the same family (4 bytes vs 16 bytes). Any match returns true.
3. Any other address returns false.

Add the `libs.okhttp` dependency to `common/build.gradle.kts` now, so later tasks compile. Also add `testImplementation(libs.wiremock.standalone)`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :common:test --tests '*BlockedAddressesTest*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(common): blocked address ranges for spec URL fetch"`

### Task 2: SafeHttpFetcher: scheme, resolve once, body limit, timeout

- [ ] **Step 1: Write the failing test**

```java
// SafeHttpFetcherTest. Uses WireMock on 127.0.0.1. The test fetcher is built with a package-private
// constructor that takes a policy allowing 127.0.0.1 and a fake resolver. Production never uses it.
@Test void httpRejectedUnlessAllowHttp() { /* fetch("http://x.test/s") with allowHttp=false -> SPEC_FETCH_BLOCKED */ }
@Test void httpAllowedWhenAllowHttp() { /* allowHttp=true -> 200 body returned */ }
@Test void fileAndFtpSchemes_blocked() { /* file:///etc/passwd, ftp://x -> SPEC_FETCH_BLOCKED */ }
@Test void hostResolvesToBlockedAddress_blocked() { /* resolver -> [8.8.8.8, 10.0.0.5] -> SPEC_FETCH_BLOCKED, no connection made */ }
@Test void emptyResolution_failsSpecFetchFailed() { /* resolver -> [] -> SPEC_FETCH_FAILED */ }
@Test void dnsRebinding_connectsToFirstResolvedAddress() {
  // resolver.resolve("rebind.test") returns [127.0.0.1] on the first call and [10.0.0.5] on any later call.
  // WireMock serves 200 with body "openapi: 3.0.3" on 127.0.0.1.
  // fetch(URI.create("http://rebind.test:" + port + "/spec.yaml"), null) returns "openapi: 3.0.3".
  // Assert: resolver.callsFor("rebind.test") == 1, and no request reached 10.0.0.5.
}
@Test void bodyExactly2MiB_accepted() { /* body of MAX_BYTES bytes -> returned */ }
@Test void bodyOver2MiB_failsSpecTooLarge() { /* MAX_BYTES + 1 bytes -> SPEC_TOO_LARGE */ }
@Test void non2xx_failsSpecFetchFailed_withStatus() { /* 404 -> SPEC_FETCH_FAILED, extra status = 404 */ }
@Test void callTimeout_failsSpecFetchFailed() { /* package-private callTimeout 200 ms; WireMock fixedDelay 1000 -> SPEC_FETCH_FAILED */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :common:test --tests '*SafeHttpFetcherTest*'`

- [ ] **Step 3: Implement**

`SafeHttpFetcher` fields: `HostResolver resolver`, `Predicate<InetAddress> blocked`, `boolean allowHttp`, `Duration callTimeout`. The public constructor and `create` use `InetAddress::getAllByName` (wrapped as `HostResolver`) and `BlockedAddresses::isBlocked`.

Per hop, `fetch` does this:
1. Check the scheme and host, as in the error table.
2. Call `resolver.resolve(host)` **once**. Check every address with `blocked`. Store the validated list in a local `Map<String, List<InetAddress>> validated` for this hop.
3. Build one OkHttp client per `fetch` call: `new OkHttpClient.Builder().dns(hostname -> lookup(validated, hostname)).followRedirects(false).followSslRedirects(false).callTimeout(callTimeout).build()`. The `Dns` hook returns only the list validated for this hop. If the hostname is not in the map, it throws `UnknownHostException`. It never calls the resolver itself. This is what keeps the connection on the first resolved address.
4. Send `GET` with `Accept: */*`. Add the auth header only when the request origin (scheme, host, port) equals the first request's origin.
5. Read the body with `body.source()`. Stop at `MAX_BYTES + 1` bytes. More than `MAX_BYTES` is `SPEC_TOO_LARGE`. Read the body only on a 2xx response.

Shut the client down in `finally`: `client.connectionPool().evictAll()` and `client.dispatcher().executorService().shutdown()`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :common:test --tests '*SafeHttpFetcherTest*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(common): SafeHttpFetcher resolves once and connects to the validated address"`

### Task 3: Redirects, auth scope, error text

- [ ] **Step 1: Write the failing test**

```java
@Test void redirectToPrivateRange_blocked() {
  // resolver: "public.test" -> [127.0.0.1] (allowed by the test policy), "internal.test" -> [10.0.0.5].
  // WireMock on 127.0.0.1: GET /a returns 302 Location: http://internal.test:<port>/secret.
  // fetch(URI "http://public.test:<port>/a", null) -> SPEC_FETCH_BLOCKED.
  // Assert: resolver was asked for "internal.test" and the request count to WireMock is 1 (the /secret path is never requested).
}
@Test void redirectToPublicHost_followed() { /* 302 to another validated host -> body of target returned */ }
@Test void redirectLimit_failsAfterThreeRedirects() { /* 4 chained 302s -> SPEC_FETCH_FAILED "too many redirects" */ }
@Test void threeRedirects_allowed() { /* 3 chained 302s then 200 -> body returned */ }
@Test void redirectWithRelativeLocation_resolvedAgainstCurrentUrl() { /* Location: /v2/spec.yaml */ }
@Test void redirectStatus303_and_307_and_308_followed() { /* each returns the body */ }
@Test void authHeaderSentOnlyToFirstOrigin() {
  // AuthHeader("Authorization", "Bearer s3cret"). First hop 302 to a different host (different port counts as different origin).
  // Assert: first request carried Authorization; the redirected request did not.
}
@Test void errorMessage_neverContainsAuthValueOrQuery() {
  // fetch(URI "https://x.test/s?token=q1", AuthHeader("Authorization","Bearer s3cret")) against a 500.
  // Assert: exception message and extra map contain neither "s3cret" nor "q1".
}
@Test void authHeaderToString_redactsValue() { /* new AuthHeader("Authorization","Bearer s3cret").toString() does not contain "s3cret" */ }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :common:test --tests '*SafeHttpFetcherTest*'`

- [ ] **Step 3: Implement**

Redirect loop, at most `MAX_REDIRECTS + 1` requests. On 301, 302, 303, 307 or 308 with a `Location` header:
- Resolve `Location` against the current URI with `current.resolve(location)`.
- Run the full per-hop check again (scheme, one resolve, validation, the new validated map). A failure is `SPEC_FETCH_BLOCKED`.
- Count the redirect. After `MAX_REDIRECTS` followed hops, a further redirect is `SPEC_FETCH_FAILED("too many redirects")`.

Messages and `extra` maps come from a helper that takes the URI and drops its query and user-info. The auth value must never reach a message, a log line or the `extra` map.

Add `AuthHeader.toString()` returning `AuthHeader[name=<name>, value=***]`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :common:test --tests '*SafeHttpFetcherTest*'` and then `./gradlew :common:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(common): re-validate redirects and scope the auth header to one origin"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-06`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: `SafeHttpFetcher.create(boolean)`, `fetch(URI, AuthHeader)`, `AuthHeader`, `HostResolver`, `BlockedAddresses.isBlocked`, and the `SPEC_FETCH_BLOCKED` / `SPEC_FETCH_FAILED` codes.
- [ ] PR description notes the planning decisions: the *added* rows of the blocked table, the one-resolve-per-hop rule, and that the auth header is dropped on cross-origin redirects.
