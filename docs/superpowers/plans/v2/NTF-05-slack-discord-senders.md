# NTF-05 · Slack and Discord senders

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a Slack sender (incoming webhook, Block Kit) and a Discord sender (webhook, embed coloured by tone) behind NTF-04's `NotificationSender` SPI, with failures classified as transient or permanent.

**Lane:** WRK · **Depends on:** [NTF-04](NTF-04-notification-dispatcher-email.md) · **Size budget:** ~450 changed lines (hard limit 1000) · **Branch:** `ticket/ntf-05`

**Spec:** v2 §7 (Senders, retries) · **Flag:** `NOTIFICATIONS` (no endpoint of its own; NTF-04's dispatcher and deliverer check the flag before any sender runs, and channels exist only when NTF-03 creates them behind the flag)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/notify/SlackSender.java`, `DiscordSender.java`, `WebhookPost.java` (package-private helper: JSON POST, status to exception mapping)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/notify/NotificationMessage.java` (add `tone` and `fields`, keep the 5-argument constructor), `NotificationContent.java` (fill `tone` and `fields` per event)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/notify/SlackSenderTest.java`, `DiscordSenderTest.java`, `NotificationContentTest.java` (plain JUnit + WireMock; `libs.wiremock.standalone` is already a test dependency of worker-app; no Spring context, so the names end in `Test`, like `vcs/.../GitHubVcsProviderTest`)
- NTF-04's `NotificationDeliverer` builds its `Map<NotificationChannelKind, NotificationSender>` from every `NotificationSender` bean, so the two new `@Component`s need no wiring.

## Interfaces
- **Consumes (from NTF-04, package `dev.emitkit.worker.notify`):**
  - `interface NotificationSender { NotificationChannelKind kind(); void send(NotificationMessage message, String target, List<String> recipients); }`. `target` is the decrypted `target_enc` (the webhook URL); the deliverer decrypts it. `recipients` is an empty list for Slack and Discord and is ignored.
  - `TransientSendException` (retried on `notifications.retry.*`) and `PermanentSendException` (no retry; the deliverer records `last_error`). Both are unchecked and take `(String message)`.
  - `record NotificationMessage(String title, String body, String link, String orgId, String projectId)` and `NotificationContent.of(DomainEvent event, String webBaseUrl)`. The base is `emitkit.web.base-url` (env `EMITKIT_WEB_BASE_URL`), which NTF-04 adds to the worker; `link` is an absolute `{webBaseUrl}/runs/{id}` or `{webBaseUrl}/projects/{id}/versions` URL, or `null`. This ticket does not touch `application.yml`.
  - `NotificationChannelKind {EMAIL, SLACK, DISCORD}` in `dev.emitkit.domain` (NTF-03).
  - Event records from NTF-01 (`dev.emitkit.common.events`).
- **Produces:**
  - `NotificationMessage` gains two components at the end, with nested types:
    ```java
    public record NotificationMessage(String title, String body, String link, String orgId, String projectId,
                                      Tone tone, List<Field> fields) {
      public enum Tone { SUCCESS, FAILURE, ATTENTION, INFO }
      public record Field(String name, String value) {}
      public NotificationMessage { fields = fields == null ? List.of() : List.copyOf(fields); tone = tone == null ? Tone.INFO : tone; }
      /** NTF-04 / INV-02 callers keep compiling. */
      public NotificationMessage(String title, String body, String link, String orgId, String projectId) {
        this(title, body, link, orgId, projectId, Tone.INFO, List.of());
      }
    }
    ```
  - `NotificationContent.of` sets tone and fields:

    | Event | Tone | Fields (name → value) |
    |---|---|---|
    | `RunFinished` `SUCCESS` | `SUCCESS` | `Repository` → `repoFullName`; `Version` → `version` (only when non-null); `Trigger` → `trigger` |
    | `RunFinished` `FAILED` | `FAILURE` | `Repository`; `Trigger`; `Failure` → `failureCode` (only when non-null) |
    | `ApprovalRequested` | `ATTENTION` | `Repository`; `Breaking changes` → `breakingChangeCount` |
    | `PrOpened` | `INFO` | `Repository`; `Pull request` → `#` + `prNumber` |
    | `ReleaseTagged` | `SUCCESS` | `Repository`; `Tag` → `tag` |
    | `PublishFinished` | `SUCCEEDED` → `SUCCESS`, `FAILED` → `FAILURE` | `Registry` → `registry`; `Status` → `status` |
    | `TestNotification` | `INFO` | none |

  - `@Component SlackSender implements NotificationSender`, `kind()` = `SLACK`. Request: `POST {target}`, `Content-Type: application/json`, body:
    ```json
    {"text":"<title>",
     "blocks":[
       {"type":"header","text":{"type":"plain_text","text":"<title, cut to 150 chars>"}},
       {"type":"section","text":{"type":"mrkdwn","text":"<body, cut to 3000 chars>"},
        "fields":[{"type":"mrkdwn","text":"*<name>*\n<value>"}]},
       {"type":"actions","elements":[{"type":"button","text":{"type":"plain_text","text":"Open in EmitKit"},"url":"<link>"}]}
     ]}
    ```
    The `fields` key is omitted when there are no fields; at most 10 fields are sent (Slack's limit), the rest are dropped; each field text is cut to 2000 chars. The `actions` block is omitted when `link` is null or blank. Success is any 2xx.
  - `@Component DiscordSender implements NotificationSender`, `kind()` = `DISCORD`. Request: `POST {target}`, `Content-Type: application/json`, body:
    ```json
    {"embeds":[{"title":"<title>","description":"<body>","url":"<link>","color":<int>,
               "fields":[{"name":"<name>","value":"<value>","inline":true}]}]}
    ```
    `url` is omitted when `link` is null or blank; `fields` is omitted when empty. `color` by tone: `SUCCESS` 3066993 (`#2ECC71`), `FAILURE` 15158332 (`#E74C3C`), `ATTENTION` 15105570 (`#E67E22`), `INFO` 3447003 (`#3498DB`). Limits applied before sending: title 256 chars, description 4096, field name 256, field value 1024, at most 25 fields. Success is any 2xx (Discord returns 204).
  - Failure classification (both senders, in `WebhookPost`):

    | Outcome | Exception |
    |---|---|
    | HTTP 429 | `TransientSendException` |
    | HTTP 5xx | `TransientSendException` |
    | `IOException`, `HttpTimeoutException`, `HttpConnectTimeoutException` | `TransientSendException` |
    | HTTP 3xx and any other 4xx | `PermanentSendException` |

  - `WebhookPost` uses one shared JDK `java.net.http.HttpClient` (no new dependency): connect timeout 5 s, request timeout 10 s, `followRedirects(HttpClient.Redirect.NEVER)`. A saved Slack/Discord URL was checked against `hooks.slack.com` / `discord.com/api/webhooks` by NTF-03; not following redirects keeps the request on that host. The sender does not re-check the host, so the tests can point at WireMock on `localhost`.
  - Exception messages are exactly `"<kind> returned <status>"` (for example `"slack returned 404"`) or `"<kind> unreachable"`. They never contain the webhook URL, and the original `IOException` is **not** attached as the cause (its message can contain the host). Senders log nothing themselves; the deliverer logs the channel id only.

## Tasks

### Task 1: Tone and fields on NotificationMessage

- [ ] **Step 1: Write the failing test**

```java
// NotificationContentTest.java
@Test void runSucceeded_toneSuccess_fieldsRepositoryVersionTrigger() {
  var e = new RunFinished(ID, ORG, NOW, "run1", "prj1", "acme/petstore", null, "SUCCESS", "WEBHOOK", "1.2.0", 4200L, null);
  var m = NotificationContent.of(e, "https://emitkit.example");
  assertThat(m.tone()).isEqualTo(Tone.SUCCESS);
  assertThat(m.fields()).containsExactly(new Field("Repository", "acme/petstore"), new Field("Version", "1.2.0"), new Field("Trigger", "WEBHOOK"));
}
@Test void runFailed_toneFailure_includesFailureCode() { }
@Test void approvalRequested_toneAttention_breakingChangesField() { }   // "Breaking changes" -> "3"
@Test void publishFailed_toneFailure() { }
@Test void testNotification_toneInfo_noFields() { }
@Test void fiveArgConstructor_defaultsToInfoAndNoFields() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run (from `backend/`): `./gradlew :worker-app:test --tests 'NotificationContentTest'`

- [ ] **Step 3: Implement**
  - `NotificationMessage`: the record in **Produces**. Keep the 5-argument constructor so NTF-04's `EmailSender` and INV-02 compile unchanged.
  - `NotificationContent.of`: build the tone and fields per the table, in the order listed. Keep the existing title, body and link logic.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests 'NotificationContentTest' --tests 'NTF04DispatcherIT'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): tone and fields on notification messages"`

### Task 2: WebhookPost and Slack sender

- [ ] **Step 1: Write the failing test**

```java
// SlackSenderTest.java (WireMockExtension on a dynamic port; target = wm.baseUrl() + "/services/T000/B000/XXXX")
// message: title "Run failed: acme/petstore", body "FetchSpec failed", link "https://emitkit.example/runs/r1",
//          tone FAILURE, fields [("Repository","acme/petstore"), ("Trigger","WEBHOOK")]
@Test void slackSend_postsBlockKitWithHeaderFieldsAndButton() {
  // Content-Type application/json; $.text == title; $.blocks[0].type == "header";
  // $.blocks[0].text.text == title; $.blocks[1].fields[0].text == "*Repository*\nacme/petstore";
  // $.blocks[2].elements[0].url == "https://emitkit.example/runs/r1"
}
@Test void slackSend_nullLink_omitsActionsBlock() { }            // blocks.length == 2
@Test void slackSend_noFields_omitsFieldsKey() { }
@Test void slackSend_twelveFields_sendsFirstTen() { }
@Test void slackSend_longTitle_headerCutTo150() { }
@Test void slack429_isTransient() { }
@Test void slack503_isTransient() { }
@Test void slackSlowResponse_isTransient() { }                   // WireMock fixed delay 11 000 ms
@Test void slackConnectionRefused_isTransient() { }              // target on a closed port
@Test void slack404_isPermanent() { }
@Test void slack302_notFollowed_isPermanent() { }                // redirect target receives no request
@Test void failureMessage_neverContainsWebhookUrl() {
  // for 404, 503 and connection refused: message equals "slack returned 404" / "slack returned 503" /
  // "slack unreachable"; getCause() is null; message does not contain "localhost" or "/services/"
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests 'SlackSenderTest'`

- [ ] **Step 3: Implement**
  - `WebhookPost` (package-private, `final`): `static void post(String kind, String target, Object body)`. Serialise with a static `tools.jackson.databind.json.JsonMapper` (Jackson 3, as `BreakingGateStep` does). Build the request with `HttpRequest.newBuilder(URI.create(target)).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json").POST(...)`. Map outcomes with the table in **Produces**.
  - `SlackSender`: build the body with `LinkedHashMap`/`List` (no Block Kit library), applying the limits in **Produces**, then call `WebhookPost.post("slack", target, body)`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests 'SlackSenderTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): slack notification sender"`

### Task 3: Discord sender

- [ ] **Step 1: Write the failing test**

```java
// DiscordSenderTest.java (WireMock; target = wm.baseUrl() + "/api/webhooks/123/abc"; stub returns 204)
@Test void discordSend_postsEmbedWithTitleDescriptionUrlAndFields() {
  // $.embeds[0].title == title; .description == body; .url == link;
  // .fields[0] == {"name":"Repository","value":"acme/petstore","inline":true}
}
@Test void discordSend_successTone_color3066993() { }
@Test void discordSend_failureTone_color15158332() { }
@Test void discordSend_attentionTone_color15105570() { }
@Test void discordSend_infoTone_color3447003() { }
@Test void discordSend_nullLink_omitsUrl() { }
@Test void discordSend_longTitle_cutTo256() { }                  // 300-char title arrives as exactly 256 chars
@Test void discordSend_longFieldValue_cutTo1024() { }
@Test void discordSend_thirtyFields_sendsFirst25() { }
@Test void discord204_isSuccess() { }
@Test void discord429_isTransient() { }
@Test void discord500_isTransient() { }
@Test void discord400_isPermanent() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `./gradlew :worker-app:test --tests 'DiscordSenderTest'`

- [ ] **Step 3: Implement**
  - `DiscordSender`: build the embed as in **Produces**, apply the limits, map `Tone` to colour, call `WebhookPost.post("discord", target, body)`.
  - Keep the limits as `static final int` constants named after the Discord limit they hold (`TITLE_MAX = 256`, `DESCRIPTION_MAX = 4096`, `FIELD_NAME_MAX = 256`, `FIELD_VALUE_MAX = 1024`, `FIELDS_MAX = 25`).

- [ ] **Step 4: Run it — expect PASS**

  Run: `./gradlew :worker-app:test --tests 'DiscordSenderTest' --tests 'SlackSenderTest' --tests 'NotificationContentTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): discord notification sender"`

---

## Done when

- [ ] All tasks above are committed on `ticket/ntf-05`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] Nothing is sent unless `NOTIFICATIONS` is on for the org: NTF-04's dispatcher and deliverer gate covers both senders.
- [ ] No exception message, log line or `last_error` holds a webhook URL (`failureMessage_neverContainsWebhookUrl`).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
